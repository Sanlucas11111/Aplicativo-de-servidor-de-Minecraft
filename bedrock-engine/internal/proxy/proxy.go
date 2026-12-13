package proxy

import (
	"bufio"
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
	backendConn *net.UDPConn
	target      string
	lastActive  atomic.Int64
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
	activeCount   atomic.Int64
	mu            sync.RWMutex
	sessions      map[string]*udpSession
	frontendConn  *net.UDPConn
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

func isBindRetryable(err error) bool {
	if err == nil {
		return false
	}
	m := strings.ToLower(err.Error())
	return strings.Contains(m, "address already in use") ||
		strings.Contains(m, "only one usage of each socket address") ||
		strings.Contains(m, "bind:")
}

func (p *proxyServer) serve(ctx context.Context) error {
	bindAddr := net.JoinHostPort(p.cfg.ListenHost, fmt.Sprintf("%d", p.cfg.ExternalPort))
	udpAddr, err := net.ResolveUDPAddr("udp", bindAddr)
	if err != nil {
		return fmt.Errorf("resolve udp bind addr: %w", err)
	}
	var udpConn *net.UDPConn
	deadline := time.Now().Add(2500 * time.Millisecond)
	for {
		udpConn, err = net.ListenUDP("udp", udpAddr)
		if err == nil {
			break
		}
		if !isBindRetryable(err) || time.Now().After(deadline) {
			return fmt.Errorf("listen udp %s: %w", bindAddr, err)
		}
		time.Sleep(150 * time.Millisecond)
	}
	p.frontendConn = udpConn
	_ = udpConn.SetReadBuffer(2 * 1024 * 1024)
	_ = udpConn.SetWriteBuffer(2 * 1024 * 1024)

	var tcpLn net.Listener
	if p.cfg.EnableTCP {
		tcpDeadline := time.Now().Add(2500 * time.Millisecond)
		for {
			tcpLn, err = net.Listen("tcp", bindAddr)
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

	if err := p.startControlHTTP(); err != nil {
		_ = udpConn.Close()
		if tcpLn != nil {
			_ = tcpLn.Close()
		}
		return fmt.Errorf("start control http: %w", err)
	}

	fmt.Printf("[MINEHOST_PROXY_READY] udp=%s tcp_enabled=%v target=%s\n", bindAddr, p.cfg.EnableTCP, p.currentTarget())

	errCh := make(chan error, 2)
	go p.cleanupLoop(ctx)
	go func() { errCh <- p.udpReadLoop(ctx) }()
	if tcpLn != nil {
		go func() { errCh <- p.tcpAcceptLoop(ctx) }()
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

		// RakNet Unconnected Ping (0x01 / 0x02): always route to active target without locking session
		if packetID == 0x01 || packetID == 0x02 {
			if p.cfg.WakeOnPing && p.currentTarget() == "lobby" {
				p.notifyWake(clientAddr.String(), "raknet_ping")
			}
			go p.forwardStatelessPing(clientAddr, pktCopy)
			continue
		}

		// RakNet Open Connection Request 1 (0x05) starts a new client connection handshake.
		// If a stale session existed from the same source port, reset it to pick up currentTarget().
		key := clientAddr.String()
		if packetID == 0x05 {
			p.dropSession(key)
			if p.currentTarget() == "lobby" {
				p.notifyWake(key, "raknet_connect")
			}
		}

		sess, err := p.getOrCreateSession(key, clientAddr)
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
	portStr := fmt.Sprintf("%d", externalPort)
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

func (p *proxyServer) getOrCreateSession(key string, clientAddr *net.UDPAddr) (*udpSession, error) {
	p.mu.RLock()
	sess, ok := p.sessions[key]
	p.mu.RUnlock()
	if ok {
		return sess, nil
	}

	target := p.currentTarget()
	backendAddrStr := p.targetAddr(target)
	raddr, err := net.ResolveUDPAddr("udp", backendAddrStr)
	if err != nil {
		return nil, err
	}
	bConn, err := net.DialUDP("udp", nil, raddr)
	if err != nil {
		return nil, err
	}

	newSess := &udpSession{
		backendConn: bConn,
		target:      target,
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

	go p.backendToClientLoop(key, clientAddr, newSess)
	return newSess, nil
}

func (p *proxyServer) backendToClientLoop(key string, clientAddr *net.UDPAddr, sess *udpSession) {
	buf := make([]byte, 65535)
	for {
		_ = sess.backendConn.SetReadDeadline(time.Now().Add(35 * time.Second))
		n, err := sess.backendConn.Read(buf)
		if err != nil {
			p.dropSession(key)
			return
		}
		sess.lastActive.Store(time.Now().Unix())
		if _, werr := p.frontendConn.WriteToUDP(buf[:n], clientAddr); werr != nil {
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
	_ = clientConn.SetReadDeadline(time.Now().Add(2 * time.Second))
	hdr, err := br.Peek(1)
	_ = clientConn.SetReadDeadline(time.Time{})
	if err != nil || len(hdr) == 0 || hdr[0] == 0x16 {
		// Reject HTTPS TLS ClientHello immediately so Bedrock falls back cleanly to plain HTTP /v1/join.
		return
	}

	target := p.currentTarget()
	if target == "lobby" {
		p.notifyWake(clientConn.RemoteAddr().String(), "tcp_nethernet")
	}
	backendConn, err := net.DialTimeout("tcp", p.targetAddr(target), 3*time.Second)
	if err != nil {
		return
	}
	defer backendConn.Close()

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		_, _ = io.Copy(backendConn, br)
		if tc, ok := backendConn.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()
	go func() {
		defer wg.Done()
		_, _ = io.Copy(clientConn, backendConn)
		if tc, ok := clientConn.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()
	wg.Wait()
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
