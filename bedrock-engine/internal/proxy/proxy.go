package proxy

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/df-mc/go-nethernet/discovery"

	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/memtune"
	"minehost/bedrock-engine/internal/netdns"
)

// Config defines the runtime configuration for the MineHost Bedrock Smart Proxy.
type Config struct {
	ListenHost          string `json:"listen_host"`
	ExternalPort        int    `json:"external_port"`
	LobbyAddr           string `json:"lobby_addr"`
	MainAddr            string `json:"main_addr"`
	LobbyWebRTCAddr     string `json:"lobby_webrtc_addr,omitempty"`
	MainWebRTCAddr      string `json:"main_webrtc_addr,omitempty"`
	EnableLANDiscovery  bool   `json:"enable_lan_discovery,omitempty"`
	DiscoveryPort       int    `json:"discovery_port,omitempty"`
	LobbyDiscoveryAddr  string `json:"lobby_discovery_addr,omitempty"`
	MainDiscoveryAddr   string `json:"main_discovery_addr,omitempty"`
	ControlAddr         string `json:"control_addr"`
	OrchestratorWakeURL string `json:"orchestrator_wake_url"`
	IPCToken            string `json:"ipc_token"`
	InitialTarget       string `json:"initial_target"`
	WakeOnPing          bool   `json:"wake_on_ping"`
	EnableTCP           bool   `json:"enable_tcp"`
	AdvertisedProtocol  int    `json:"advertised_protocol,omitempty"`
	AdvertisedVersion   string `json:"advertised_version,omitempty"`
	MaxRamMB            int    `json:"max_ram_mb"`
}

type routeRequest struct {
	Target string `json:"target"`
}

type wakePayload struct {
	ClientAddr string `json:"client_addr"`
	Protocol   string `json:"protocol"`
	Timestamp  int64  `json:"timestamp"`
}

type udpSession struct {
	frontendConn *net.UDPConn
	clientAddr   *net.UDPAddr
	backendConn  *net.UDPConn
	target       string
	ufrag        string
	lastActive   atomic.Int64
}

var rakNetMagic = [16]byte{
	0x00, 0xff, 0xff, 0x00, 0xfe, 0xfe, 0xfe, 0xfe,
	0xfd, 0xfd, 0xfd, 0xfd, 0x12, 0x34, 0x56, 0x78,
}

// Run starts the Bedrock Smart Proxy until SIGINT/SIGTERM or context cancellation.
func Run(ctx context.Context, cfgPath string) error {
	raw, err := os.ReadFile(cfgPath)
	if err != nil {
		return fmt.Errorf("read proxy config: %w", err)
	}
	var cfg Config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return fmt.Errorf("decode proxy config: %w", err)
	}
	if cfg.ListenHost == "" {
		cfg.ListenHost = "0.0.0.0"
	}
	if cfg.ExternalPort <= 0 {
		cfg.ExternalPort = 19132
	}
	if cfg.DiscoveryPort <= 0 {
		cfg.DiscoveryPort = discovery.DefaultPort
	}
	if cfg.InitialTarget != "main" {
		cfg.InitialTarget = "lobby"
	}
	if cfg.MaxRamMB <= 0 {
		cfg.MaxRamMB = 28
	}
	memtune.ApplyFromEnv(cfg.MaxRamMB)

	ctx, stop := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	logger := ipc.NewConsoleLogger()
	p := newProxyServer(cfg, logger)

	memtune.StartMetricsReporter(ctx, "proxy", 3*time.Second, func() (int, int, string) {
		p.mu.RLock()
		count := len(p.sessions)
		p.mu.RUnlock()
		return count, 0, p.currentTarget()
	})

	return p.serve(ctx)
}

type proxyServer struct {
	cfg           Config
	logger        *slog.Logger
	httpClient    *http.Client
	activeTarget  atomic.Value
	lastWakeSent  atomic.Int64
	mu            sync.RWMutex
	sessions      map[string]*udpSession
	frontendConn  *net.UDPConn
	discoveryConn *net.UDPConn
	tcpListener   net.Listener
	controlServer *http.Server
}

func newProxyServer(cfg Config, logger *slog.Logger) *proxyServer {
	p := &proxyServer{
		cfg:        cfg,
		logger:     logger,
		httpClient: netdns.NewHTTPClient(),
		sessions:   make(map[string]*udpSession),
	}
	p.activeTarget.Store(cfg.InitialTarget)
	return p
}

func (p *proxyServer) currentTarget() string {
	v, _ := p.activeTarget.Load().(string)
	if v == "main" {
		return "main"
	}
	return "lobby"
}

func (p *proxyServer) targetAddr(target string) string {
	if target == "main" {
		return p.cfg.MainAddr
	}
	return p.cfg.LobbyAddr
}

func (p *proxyServer) webrtcTargetAddr(target string) string {
	if target == "main" {
		if strings.TrimSpace(p.cfg.MainWebRTCAddr) != "" {
			return p.cfg.MainWebRTCAddr
		}
		return offsetPortAddr(p.cfg.MainAddr, 100)
	}
	if strings.TrimSpace(p.cfg.LobbyWebRTCAddr) != "" {
		return p.cfg.LobbyWebRTCAddr
	}
	return offsetPortAddr(p.cfg.LobbyAddr, 100)
}

func (p *proxyServer) discoveryTargetAddr(target string) string {
	if target == "main" {
		return p.cfg.MainDiscoveryAddr
	}
	return p.cfg.LobbyDiscoveryAddr
}

func offsetPortAddr(addr string, delta int) string {
	host, portStr, err := net.SplitHostPort(strings.TrimSpace(addr))
	if err != nil {
		return ""
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port+delta <= 0 || port+delta > 65535 {
		return ""
	}
	return net.JoinHostPort(host, strconv.Itoa(port+delta))
}

func isIPv4Host(host string) bool {
	ip := net.ParseIP(strings.TrimSpace(host))
	return ip != nil && ip.To4() != nil
}

func isBindRetryable(err error) bool {
	if err == nil {
		return false
	}
	m := strings.ToLower(err.Error())
	return strings.Contains(m, "address already in use") ||
		strings.Contains(m, "only one usage of each socket address") ||
		strings.Contains(m, "bind:")
}

func listenUDPWithRetry(network, bindAddr string) (*net.UDPConn, error) {
	udpAddr, err := net.ResolveUDPAddr(network, bindAddr)
	if err != nil {
		return nil, fmt.Errorf("resolve udp bind addr: %w", err)
	}
	deadline := time.Now().Add(2500 * time.Millisecond)
	for {
		udpConn, lerr := net.ListenUDP(network, udpAddr)
		if lerr == nil {
			_ = udpConn.SetReadBuffer(2 * 1024 * 1024)
			_ = udpConn.SetWriteBuffer(2 * 1024 * 1024)
			return udpConn, nil
		}
		if !isBindRetryable(lerr) || time.Now().After(deadline) {
			return nil, fmt.Errorf("listen udp %s: %w", bindAddr, lerr)
		}
		time.Sleep(150 * time.Millisecond)
	}
}

func (p *proxyServer) serve(ctx context.Context) error {
	udpNet := "udp"
	tcpNet := "tcp"
	if isIPv4Host(p.cfg.ListenHost) {
		udpNet = "udp4"
		tcpNet = "tcp4"
	}

	bindAddr := net.JoinHostPort(p.cfg.ListenHost, strconv.Itoa(p.cfg.ExternalPort))
	udpConn, err := listenUDPWithRetry(udpNet, bindAddr)
	if err != nil {
		return err
	}
	p.frontendConn = udpConn

	var tcpLn net.Listener
	if p.cfg.EnableTCP {
		tcpDeadline := time.Now().Add(2500 * time.Millisecond)
		for {
			tcpLn, err = net.Listen(tcpNet, bindAddr)
			if err == nil {
				break
			}
			if !isBindRetryable(err) || time.Now().After(tcpDeadline) {
				_ = udpConn.Close()
				return fmt.Errorf("listen tcp %s: %w", bindAddr, err)
			}
			time.Sleep(150 * time.Millisecond)
		}
		p.tcpListener = tcpLn
	}

	if p.cfg.EnableLANDiscovery && strings.TrimSpace(p.cfg.LobbyDiscoveryAddr) != "" {
		discBind := net.JoinHostPort(p.cfg.ListenHost, strconv.Itoa(p.cfg.DiscoveryPort))
		discConn, derr := listenUDPWithRetry(udpNet, discBind)
		if derr != nil {
			fmt.Printf("[MINEHOST_PROXY_WARN] descoberta LAN %s indisponivel (%v); seguindo na porta %d\n", discBind, derr, p.cfg.ExternalPort)
		} else {
			p.discoveryConn = discConn
		}
	}

	if err := p.startControlHTTP(); err != nil {
		p.shutdown()
		return fmt.Errorf("start control http: %w", err)
	}

	fmt.Printf("[MINEHOST_PROXY_READY] udp=%s tcp_enabled=%v discovery=%v target=%s\n",
		bindAddr, p.cfg.EnableTCP, p.discoveryConn != nil, p.currentTarget())

	errCh := make(chan error, 3)
	go p.cleanupLoop(ctx)
	go func() { errCh <- p.udpReadLoop(ctx) }()
	if tcpLn != nil {
		go func() { errCh <- p.tcpAcceptLoop(ctx) }()
	}
	if p.discoveryConn != nil {
		go func() { errCh <- p.discoveryReadLoop(ctx) }()
	}

	select {
	case <-ctx.Done():
		p.shutdown()
		return nil
	case err := <-errCh:
		p.shutdown()
		if ctx.Err() != nil {
			return nil
		}
		return err
	}
}

func (p *proxyServer) shutdown() {
	if p.frontendConn != nil {
		_ = p.frontendConn.Close()
	}
	if p.discoveryConn != nil {
		_ = p.discoveryConn.Close()
	}
	if p.tcpListener != nil {
		_ = p.tcpListener.Close()
	}
	if p.controlServer != nil {
		shutCtx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = p.controlServer.Shutdown(shutCtx)
		cancel()
	}
	p.mu.Lock()
	for k, s := range p.sessions {
		_ = s.backendConn.Close()
		delete(p.sessions, k)
	}
	p.mu.Unlock()
}

func (p *proxyServer) startControlHTTP() error {
	mux := http.NewServeMux()
	mux.HandleFunc("/route", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !ipc.Authorize(r, p.cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var req routeRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "invalid json", http.StatusBadRequest)
			return
		}
		if req.Target != "lobby" && req.Target != "main" {
			http.Error(w, "target must be lobby or main", http.StatusBadRequest)
			return
		}
		prev := p.currentTarget()
		p.activeTarget.Store(req.Target)
		if prev != req.Target {
			fmt.Printf("[MINEHOST_PROXY_ROUTE] %s -> %s\n", prev, req.Target)
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"target": req.Target,
		})
	})

	mux.HandleFunc("/status", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, p.cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		p.mu.RLock()
		activeSessions := len(p.sessions)
		p.mu.RUnlock()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"ok":              true,
			"target":          p.currentTarget(),
			"active_sessions": activeSessions,
			"lobby_addr":      p.cfg.LobbyAddr,
			"main_addr":       p.cfg.MainAddr,
		})
	})

	ln, err := net.Listen("tcp", p.cfg.ControlAddr)
	if err != nil {
		return err
	}
	p.controlServer = &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 3 * time.Second,
	}
	go func() {
		if err := p.controlServer.Serve(ln); err != nil && !errors.Is(err, http.ErrServerClosed) {
			p.logger.Error("control http error", "err", err)
		}
	}()
	return nil
}

func isRakNetOffline(pkt []byte) bool {
	if len(pkt) == 0 {
		return false
	}
	switch pkt[0] {
	case 0x01, 0x02:
		return len(pkt) >= 25 && bytes.Equal(pkt[9:25], rakNetMagic[:])
	case 0x05, 0x06, 0x07, 0x08:
		return len(pkt) >= 17 && bytes.Equal(pkt[1:17], rakNetMagic[:])
	case 0x19:
		return len(pkt) >= 18 && bytes.Equal(pkt[2:18], rakNetMagic[:])
	case 0x1c:
		return len(pkt) >= 33 && bytes.Equal(pkt[17:33], rakNetMagic[:])
	default:
		return false
	}
}

func isSTUNPacket(pkt []byte) bool {
	return len(pkt) >= 20 &&
		(pkt[0]&0xC0) == 0 &&
		pkt[4] == 0x21 && pkt[5] == 0x12 && pkt[6] == 0xA4 && pkt[7] == 0x42
}

func isDTLSPacket(pkt []byte) bool {
	return len(pkt) >= 13 && pkt[0] >= 20 && pkt[0] <= 63
}

// extractSTUNUsername reads RFC 5389 attr USERNAME (0x0006) from Binding Requests (0x0001).
func extractSTUNUsername(pkt []byte) string {
	if !isSTUNPacket(pkt) || binary.BigEndian.Uint16(pkt[0:2]) != 0x0001 {
		return ""
	}
	msgLen := int(binary.BigEndian.Uint16(pkt[2:4]))
	end := 20 + msgLen
	if end > len(pkt) {
		end = len(pkt)
	}
	for off := 20; off+4 <= end; {
		attrType := binary.BigEndian.Uint16(pkt[off : off+2])
		attrLen := int(binary.BigEndian.Uint16(pkt[off+2 : off+4]))
		valStart := off + 4
		valEnd := valStart + attrLen
		if valEnd > end {
			break
		}
		if attrType == 0x0006 {
			return string(pkt[valStart:valEnd])
		}
		pad := (4 - (attrLen % 4)) % 4
		off = valEnd + pad
	}
	return ""
}

func (p *proxyServer) udpReadLoop(ctx context.Context) error {
	buf := make([]byte, 65535)
	for {
		n, clientAddr, err := p.frontendConn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
				return nil
			}
			return fmt.Errorf("frontend udp read: %w", err)
		}
		if n <= 0 {
			continue
		}
		pktCopy := make([]byte, n)
		copy(pktCopy, buf[:n])
		packetID := pktCopy[0]

		// 1. RakNet Unconnected Ping (0x01 / 0x02): always route to active target without locking session
		if (packetID == 0x01 || packetID == 0x02) && isRakNetOffline(pktCopy) {
			if p.cfg.WakeOnPing && p.currentTarget() == "lobby" {
				p.notifyWake(clientAddr.String(), "raknet_ping")
			}
			go p.forwardStatelessPing(clientAddr, pktCopy)
			continue
		}

		// 2. NetherNet WebRTC ICE/STUN/DTLS packets multiplexed on the same external UDP port
		if p.cfg.EnableTCP && !isRakNetOffline(pktCopy) && (isSTUNPacket(pktCopy) || isDTLSPacket(pktCopy)) {
			ufrag := extractSTUNUsername(pktCopy)
			key := "webrtc:" + clientAddr.String()
			p.mu.RLock()
			existing := p.sessions[key]
			p.mu.RUnlock()
			if existing != nil && ufrag != "" && existing.ufrag != "" && existing.ufrag != ufrag {
				p.dropSession(key)
			}
			target := p.currentTarget()
			backend := p.webrtcTargetAddr(target)
			if backend == "" {
				continue
			}
			sess, err := p.getOrCreateSession(key, p.frontendConn, clientAddr, backend, target, ufrag)
			if err != nil {
				p.logger.Error("webrtc session create failed", "client", key, "err", err)
				continue
			}
			sess.lastActive.Store(time.Now().Unix())
			if _, err := sess.backendConn.Write(pktCopy); err != nil {
				p.dropSession(key)
			}
			continue
		}

		// 3. RakNet Open Connection Request 1 (0x05) or connected RakNet frames
		key := "raknet:" + clientAddr.String()
		if packetID == 0x05 && isRakNetOffline(pktCopy) {
			p.dropSession(key)
			if p.currentTarget() == "lobby" {
				p.notifyWake(clientAddr.String(), "raknet_connect")
			}
		}

		target := p.currentTarget()
		sess, err := p.getOrCreateSession(key, p.frontendConn, clientAddr, p.targetAddr(target), target, "")
		if err != nil {
			p.logger.Error("session create failed", "client", key, "id", packetID, "err", err)
			continue
		}
		sess.lastActive.Store(time.Now().Unix())
		if _, err := sess.backendConn.Write(pktCopy); err != nil {
			p.dropSession(key)
		}
	}
}

func (p *proxyServer) discoveryReadLoop(ctx context.Context) error {
	buf := make([]byte, 65535)
	for {
		n, clientAddr, err := p.discoveryConn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
				return nil
			}
			return fmt.Errorf("discovery udp read: %w", err)
		}
		if n <= 0 {
			continue
		}
		pktCopy := make([]byte, n)
		copy(pktCopy, buf[:n])

		target := p.currentTarget()
		backend := p.discoveryTargetAddr(target)
		if backend == "" {
			continue
		}

		key := "disc:" + clientAddr.String()
		if pk, _, uerr := discovery.Unmarshal(pktCopy); uerr == nil {
			switch m := pk.(type) {
			case *discovery.RequestPacket:
				p.mu.RLock()
				existing := p.sessions[key]
				p.mu.RUnlock()
				if existing != nil && existing.target != target {
					p.dropSession(key)
				}
			case *discovery.MessagePacket:
				if target == "lobby" && m.Data != "" && m.Data != "Ping" {
					p.notifyWake(clientAddr.String(), "nethernet_discovery")
				}
				p.mu.RLock()
				existing := p.sessions[key]
				p.mu.RUnlock()
				if existing != nil && existing.target != target && strings.HasPrefix(m.Data, "CONNECTREQUEST ") {
					p.dropSession(key)
				}
			}
		}

		sess, err := p.getOrCreateSession(key, p.discoveryConn, clientAddr, backend, target, "")
		if err != nil {
			continue
		}
		sess.lastActive.Store(time.Now().Unix())
		if _, err := sess.backendConn.Write(pktCopy); err != nil {
			p.dropSession(key)
		}
	}
}

func (p *proxyServer) forwardStatelessPing(clientAddr *net.UDPAddr, payload []byte) {
	target := p.currentTarget()
	backendAddrStr := p.targetAddr(target)
	raddr, err := net.ResolveUDPAddr("udp", backendAddrStr)
	if err != nil {
		return
	}
	conn, err := net.DialUDP("udp", nil, raddr)
	if err != nil {
		return
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(1500 * time.Millisecond))
	if _, err := conn.Write(payload); err != nil {
		return
	}
	resp := make([]byte, 4096)
	n, err := conn.Read(resp)
	if err != nil || n <= 0 {
		return
	}
	pong := rewriteRakNetPongPort(resp[:n], p.cfg.ExternalPort, p.cfg.AdvertisedProtocol, p.cfg.AdvertisedVersion)
	_, _ = p.frontendConn.WriteToUDP(pong, clientAddr)
}

// rewriteRakNetPongPort replaces the advertised IPv4/IPv6 port fields (and optionally protocol/version)
// in RakNet Unconnected Pong (0x1c) so clients always route through the proxy and see the selected version.
func rewriteRakNetPongPort(pkt []byte, externalPort int, advProto int, advVer string) []byte {
	const headerLen = 1 + 8 + 8 + 16 // 0x1c + time + guid + magic = 33 bytes
	if len(pkt) < headerLen+2 || pkt[0] != 0x1c {
		return pkt
	}
	strLen := int(binary.BigEndian.Uint16(pkt[headerLen : headerLen+2]))
	if headerLen+2+strLen > len(pkt) {
		return pkt
	}
	motd := string(pkt[headerLen+2 : headerLen+2+strLen])
	parts := strings.Split(motd, ";")
	// Format: MCPE;Name;Proto;Ver;Online;Max;UID;Sub;Mode;NintendoLimited;PortV4;PortV6;
	if advProto > 0 && advVer != "" && len(parts) >= 4 {
		parts[2] = strconv.Itoa(advProto)
		parts[3] = advVer
	}
	portStr := strconv.Itoa(externalPort)
	if len(parts) >= 12 {
		parts[10] = portStr
		parts[11] = portStr
	} else if len(parts) >= 11 {
		parts[10] = portStr
	} else {
		return pkt
	}
	updated := strings.Join(parts, ";")
	out := make([]byte, headerLen+2+len(updated))
	copy(out[:headerLen], pkt[:headerLen])
	binary.BigEndian.PutUint16(out[headerLen:headerLen+2], uint16(len(updated)))
	copy(out[headerLen+2:], updated)
	return out
}

func (p *proxyServer) getOrCreateSession(
	key string,
	frontend *net.UDPConn,
	clientAddr *net.UDPAddr,
	backendAddrStr string,
	target string,
	ufrag string,
) (*udpSession, error) {
	p.mu.RLock()
	sess, ok := p.sessions[key]
	p.mu.RUnlock()
	if ok {
		return sess, nil
	}

	raddr, err := net.ResolveUDPAddr("udp", backendAddrStr)
	if err != nil {
		return nil, err
	}
	bConn, err := net.DialUDP("udp", nil, raddr)
	if err != nil {
		return nil, err
	}
	_ = bConn.SetReadBuffer(2 * 1024 * 1024)
	_ = bConn.SetWriteBuffer(2 * 1024 * 1024)

	newSess := &udpSession{
		frontendConn: frontend,
		clientAddr:   clientAddr,
		backendConn:  bConn,
		target:       target,
		ufrag:        ufrag,
	}
	newSess.lastActive.Store(time.Now().Unix())

	p.mu.Lock()
	if existing, exists := p.sessions[key]; exists {
		p.mu.Unlock()
		_ = bConn.Close()
		return existing, nil
	}
	p.sessions[key] = newSess
	p.mu.Unlock()

	go p.backendToClientLoop(key, newSess)
	return newSess, nil
}

func (p *proxyServer) backendToClientLoop(key string, sess *udpSession) {
	buf := make([]byte, 65535)
	for {
		_ = sess.backendConn.SetReadDeadline(time.Now().Add(35 * time.Second))
		n, err := sess.backendConn.Read(buf)
		if err != nil {
			p.dropSession(key)
			return
		}
		sess.lastActive.Store(time.Now().Unix())
		if _, werr := sess.frontendConn.WriteToUDP(buf[:n], sess.clientAddr); werr != nil {
			p.dropSession(key)
			return
		}
	}
}

func (p *proxyServer) dropSession(key string) {
	p.mu.Lock()
	sess, ok := p.sessions[key]
	if ok {
		delete(p.sessions, key)
	}
	p.mu.Unlock()
	if ok {
		_ = sess.backendConn.Close()
	}
}

func (p *proxyServer) cleanupLoop(ctx context.Context) {
	ticker := time.NewTicker(10 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			cutoff := time.Now().Add(-35 * time.Second).Unix()
			var stale []string
			p.mu.RLock()
			for k, s := range p.sessions {
				if s.lastActive.Load() < cutoff {
					stale = append(stale, k)
				}
			}
			p.mu.RUnlock()
			for _, k := range stale {
				p.dropSession(k)
			}
		}
	}
}

func (p *proxyServer) tcpAcceptLoop(ctx context.Context) error {
	for {
		clientConn, err := p.tcpListener.Accept()
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
				return nil
			}
			return fmt.Errorf("tcp accept: %w", err)
		}
		go p.handleTCPConn(clientConn)
	}
}

func (p *proxyServer) handleTCPConn(clientConn net.Conn) {
	defer clientConn.Close()
	br := bufio.NewReader(clientConn)
	_ = clientConn.SetReadDeadline(time.Now().Add(3 * time.Second))
	hdr, err := br.Peek(1)
	_ = clientConn.SetReadDeadline(time.Time{})
	if err != nil || len(hdr) == 0 {
		return
	}
	if hdr[0] == 0x16 {
		// Reject HTTPS TLS ClientHello with TCP RST immediately so Bedrock 1.26+ falls back
		// cleanly to plain HTTP /v1/join without stalling 6 seconds.
		if tc, ok := clientConn.(*net.TCPConn); ok {
			_ = tc.SetLinger(0)
		}
		return
	}

	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(15 * time.Second))
		req, err := http.ReadRequest(br)
		_ = clientConn.SetReadDeadline(time.Time{})
		if err != nil {
			return
		}
		reqBody, _ := io.ReadAll(io.LimitReader(req.Body, 2<<20))
		_ = req.Body.Close()

		target := p.currentTarget()
		backendHostPort := p.targetAddr(target)

		if req.Method == http.MethodGet && strings.HasPrefix(req.URL.Path, "/v1/join") && p.cfg.WakeOnPing && target == "lobby" {
			p.notifyWake(clientConn.RemoteAddr().String(), "nethernet_ping")
		}
		if req.Method == http.MethodPost && strings.HasPrefix(req.URL.Path, "/v1/join/") && target == "lobby" {
			p.notifyWake(clientConn.RemoteAddr().String(), "nethernet_join")
		}

		outURL := "http://" + backendHostPort + req.URL.RequestURI()
		outReq, err := http.NewRequest(req.Method, outURL, bytes.NewReader(reqBody))
		if err != nil {
			return
		}
		outReq.Header = req.Header.Clone()
		outReq.Host = req.Host

		resp, err := p.httpClient.Do(outReq)
		if err != nil {
			_, _ = io.WriteString(clientConn, "HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
			return
		}
		respBody, rerr := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
		_ = resp.Body.Close()
		if rerr != nil {
			return
		}

		if resp.StatusCode == http.StatusOK {
			if req.Method == http.MethodGet && strings.HasPrefix(req.URL.Path, "/v1/join") &&
				p.cfg.AdvertisedProtocol > 0 && p.cfg.AdvertisedVersion != "" {
				respBody = rewriteNetherNetStatusJSON(respBody, p.cfg.AdvertisedProtocol, p.cfg.AdvertisedVersion)
			} else if req.Method == http.MethodPost && strings.HasPrefix(req.URL.Path, "/v1/join/") {
				extIP, extPort := p.resolveExternalHostPort(req.Host, clientConn.LocalAddr())
				if extIP != "" && extPort > 0 {
					respBody = injectProxyICECandidate(respBody, extIP, extPort)
				}
			}
		}

		resp.Body = io.NopCloser(bytes.NewReader(respBody))
		resp.ContentLength = int64(len(respBody))
		resp.Header.Set("Content-Length", strconv.Itoa(len(respBody)))
		if req.Close || resp.Close {
			resp.Header.Set("Connection", "close")
		}
		if err := resp.Write(clientConn); err != nil {
			return
		}
		if req.Close || resp.Close {
			return
		}
	}
}

func rewriteNetherNetStatusJSON(body []byte, advProto int, advVer string) []byte {
	if len(bytes.TrimSpace(body)) == 0 {
		return body
	}
	var m map[string]any
	if err := json.Unmarshal(body, &m); err != nil {
		return body
	}
	m["protocol"] = advProto
	m["version"] = advVer
	out, err := json.Marshal(m)
	if err != nil {
		return body
	}
	return out
}

func (p *proxyServer) resolveExternalHostPort(reqHost string, localAddr net.Addr) (string, int) {
	port := p.cfg.ExternalPort
	host := strings.TrimSpace(reqHost)
	if h, portStr, err := net.SplitHostPort(host); err == nil {
		host = h
		if parsed, perr := strconv.Atoi(portStr); perr == nil && parsed > 0 && parsed <= 65535 {
			port = parsed
		}
	} else {
		host = strings.Trim(host, "[]")
	}

	var ipStr string
	if ip := net.ParseIP(host); ip != nil {
		if v4 := ip.To4(); v4 != nil && !v4.IsUnspecified() {
			ipStr = v4.String()
		}
	} else if host != "" {
		if resolved, err := net.ResolveIPAddr("ip4", host); err == nil && resolved.IP != nil {
			if v4 := resolved.IP.To4(); v4 != nil && !v4.IsUnspecified() {
				ipStr = v4.String()
			}
		}
	}
	if ipStr == "" {
		if ta, ok := localAddr.(*net.TCPAddr); ok && ta.IP != nil {
			if v4 := ta.IP.To4(); v4 != nil && !v4.IsUnspecified() {
				ipStr = v4.String()
			}
		}
	}
	if ipStr == "" {
		ipStr = "127.0.0.1"
	}
	return ipStr, port
}

func injectProxyICECandidate(sdpBytes []byte, hostIP string, port int) []byte {
	text := string(sdpBytes)
	lineSep := "\r\n"
	if !strings.Contains(text, "\r\n") {
		lineSep = "\n"
	}
	ufrag := ""
	lines := strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n")
	for _, ln := range lines {
		if strings.HasPrefix(ln, "a=ice-ufrag:") {
			ufrag = strings.TrimSpace(strings.TrimPrefix(ln, "a=ice-ufrag:"))
			break
		}
	}
	if ufrag == "" {
		return sdpBytes
	}

	candLine := fmt.Sprintf("a=candidate:999999999 1 udp 2130706431 %s %d typ host generation 0 ufrag %s network-id 1 network-cost 0",
		hostIP, port, ufrag)

	out := make([]string, 0, len(lines)+1)
	inserted := false
	for _, ln := range lines {
		if !inserted && (strings.HasPrefix(ln, "a=candidate:") || strings.HasPrefix(ln, "a=ice-ufrag:")) {
			out = append(out, candLine)
			inserted = true
		}
		out = append(out, ln)
	}
	if !inserted {
		out = append(out, candLine)
	}
	return []byte(strings.Join(out, lineSep))
}

func (p *proxyServer) notifyWake(clientAddr string, proto string) {
	if strings.TrimSpace(p.cfg.OrchestratorWakeURL) == "" {
		return
	}
	now := time.Now().UnixMilli()
	prev := p.lastWakeSent.Load()
	if now-prev < 3000 {
		return
	}
	if !p.lastWakeSent.CompareAndSwap(prev, now) {
		return
	}
	fmt.Printf("[MINEHOST_WAKE_TRIGGER] client=%s proto=%s\n", clientAddr, proto)
	go func() {
		resp, err := ipc.PostJSON(p.httpClient, p.cfg.OrchestratorWakeURL, p.cfg.IPCToken, wakePayload{
			ClientAddr: clientAddr,
			Protocol:   proto,
			Timestamp:  now,
		})
		if err != nil {
			fmt.Printf("[MINEHOST_WAKE_ERR] %v\n", err)
		} else if resp != nil {
			_ = resp.Body.Close()
		}
	}()
}
