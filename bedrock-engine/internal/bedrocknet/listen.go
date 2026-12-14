// Package bedrocknet creates Bedrock listeners (RakNet and NetherNet) up-front, so that
// failures are reported as real errors instead of being swallowed by dragonfly's conf.New().
package bedrocknet

import (
	"context"
	"crypto/ecdsa"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/df-mc/dragonfly/server/session"
	"github.com/df-mc/go-nethernet"
	"github.com/df-mc/go-nethernet/discovery"
	"github.com/df-mc/go-nethernet/endpoint"
	"github.com/pion/webrtc/v4"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
	"github.com/shawtymarco/go-multiversion/chunkconv"

	"minehost/bedrock-engine/internal/netdns"
)

// Listener adapts a *minecraft.Listener to dragonfly's server.Listener interface,
// transparently translating chunks for older Bedrock client versions when needed.
type Listener struct {
	L       *minecraft.Listener
	closeFn func() error
}

type multiversionConn struct {
	*minecraft.Conn
}

// ClientCacheEnabled forces Dragonfly to send raw LevelChunk/SubChunk payloads so
// chunkconv can translate palettes cleanly for legacy Bedrock client protocols.
func (*multiversionConn) ClientCacheEnabled() bool { return false }

func (c *multiversionConn) WritePacket(pk packet.Packet) error {
	converted, err := chunkconv.Packet(pk, c.Conn.Proto())
	if err != nil {
		_ = c.Close()
		return err
	}
	return c.Conn.WritePacket(converted)
}

func (l *Listener) Accept() (session.Conn, error) {
	c, err := l.L.Accept()
	if err != nil {
		return nil, err
	}
	if mcConn, ok := c.(*minecraft.Conn); ok && mcConn.Proto().ID() != protocol.CurrentProtocol {
		return &multiversionConn{Conn: mcConn}, nil
	}
	return c.(session.Conn), nil
}

func (l *Listener) Disconnect(conn session.Conn, reason string) error {
	if mv, ok := conn.(*multiversionConn); ok {
		return l.L.Disconnect(mv.Conn, reason)
	}
	return l.L.Disconnect(conn.(*minecraft.Conn), reason)
}

func (l *Listener) Close() error {
	err := l.L.Close()
	if l.closeFn != nil {
		if cerr := l.closeFn(); err == nil {
			err = cerr
		}
	}
	return err
}

func isAddrInUse(err error) bool {
	if err == nil {
		return false
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "address already in use") ||
		strings.Contains(msg, "only one usage of each socket address") ||
		strings.Contains(msg, "bind:")
}

// ListenRakNet binds a RakNet UDP listener immediately, retrying briefly on transient
// port-release races so fixed ports stay locked across rapid restarts.
func ListenRakNet(lc minecraft.ListenConfig, addr string) (*Listener, error) {
	deadline := time.Now().Add(2500 * time.Millisecond)
	var l *minecraft.Listener
	var err error
	for {
		l, err = lc.Listen("raknet", addr)
		if err == nil {
			return &Listener{L: l}, nil
		}
		if !isAddrInUse(err) || time.Now().After(deadline) {
			return nil, err
		}
		time.Sleep(150 * time.Millisecond)
	}
}

// ListenNetherNet binds a NetherNet (WebRTC) listener whose HTTP signaling endpoint is served on addr (TCP),
// and whose WebRTC ICE/DTLS/SCTP media traffic is multiplexed onto iceUDPPort when > 0.
// It uses an Android-compatible WebRTC network so ICE host candidates exist on Android 11+.
func ListenNetherNet(lc minecraft.ListenConfig, addr string, iceUDPPort uint16, key *ecdsa.PrivateKey, log *slog.Logger) (*Listener, error) {
	var (
		se       webrtc.SettingEngine
		muxClose func() error
		err      error
	)
	muxDeadline := time.Now().Add(2500 * time.Millisecond)
	for {
		se, muxClose, err = netdns.NewNetherNetSettingEngine(iceUDPPort)
		if err == nil {
			break
		}
		if !isAddrInUse(err) || time.Now().After(muxDeadline) {
			return nil, err
		}
		time.Sleep(150 * time.Millisecond)
	}
	nlc := nethernet.ListenConfig{
		API:            webrtc.NewAPI(webrtc.WithSettingEngine(se)),
		Log:            log,
		AllowAnonymous: lc.AuthenticationDisabled,
		IssueServerIdentity: func(ctx context.Context) (*nethernet.Identity, error) {
			return nethernet.ServerIdentity(key, "self")
		},
	}

	var tcp net.Listener
	deadline := time.Now().Add(2500 * time.Millisecond)
	for {
		tcp, err = net.Listen("tcp", addr)
		if err == nil {
			break
		}
		if !isAddrInUse(err) || time.Now().After(deadline) {
			_ = muxClose()
			return nil, fmt.Errorf("abrir porta TCP NetherNet %s: %w", addr, err)
		}
		time.Sleep(150 * time.Millisecond)
	}

	handler := endpoint.HandlerConfig{Logger: log}.New()
	l, err := lc.ListenNetwork(minecraft.NetherNet{Signaling: handler, ListenConfig: nlc}, handler.NetworkID())
	if err != nil {
		_ = tcp.Close()
		_ = muxClose()
		return nil, fmt.Errorf("criar listener NetherNet: %w", err)
	}
	httpSrv := &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		IdleTimeout:       30 * time.Second,
	}
	go func() {
		if err := httpSrv.Serve(tcp); err != nil && !errors.Is(err, http.ErrServerClosed) && !errors.Is(err, net.ErrClosed) {
			log.Error("NetherNet HTTP encerrado: " + err.Error())
		}
	}()
	return &Listener{L: l, closeFn: func() error {
		err := httpSrv.Close()
		_ = muxClose()
		return err
	}}, nil
}

// ListenNetherNetDiscovery binds a NetherNet LAN discovery UDP listener (typically 127.0.0.1:29333/29334
// behind the proxy's UDP 7551 forwarder, or directly on 0.0.0.0:7551) so Bedrock 1.26+ clients on the
// same Wi-Fi/LAN see the server automatically in the Friends/Worlds LAN tab without typing an IP.
func ListenNetherNetDiscovery(lc minecraft.ListenConfig, discoveryAddr string, key *ecdsa.PrivateKey, log *slog.Logger) (*Listener, error) {
	se, muxClose, err := netdns.NewNetherNetSettingEngine(0)
	if err != nil {
		return nil, err
	}
	dCfg := discovery.ListenConfig{Log: log}
	if strings.HasPrefix(strings.TrimSpace(discoveryAddr), "127.") {
		dCfg.BroadcastAddress = &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: discovery.DefaultPort}
	}
	var d *discovery.Listener
	deadline := time.Now().Add(2500 * time.Millisecond)
	for {
		d, err = dCfg.Listen(discoveryAddr)
		if err == nil {
			break
		}
		if !isAddrInUse(err) || time.Now().After(deadline) {
			_ = muxClose()
			return nil, fmt.Errorf("abrir descoberta LAN NetherNet %s: %w", discoveryAddr, err)
		}
		time.Sleep(150 * time.Millisecond)
	}
	nlc := nethernet.ListenConfig{
		API:            webrtc.NewAPI(webrtc.WithSettingEngine(se)),
		Log:            log,
		AllowAnonymous: lc.AuthenticationDisabled,
		IssueServerIdentity: func(ctx context.Context) (*nethernet.Identity, error) {
			return nethernet.ServerIdentity(key, "self")
		},
	}
	l, err := lc.ListenNetwork(minecraft.NetherNet{Signaling: d, ListenConfig: nlc}, d.NetworkID())
	if err != nil {
		_ = d.Close()
		_ = muxClose()
		return nil, fmt.Errorf("criar listener NetherNet Discovery: %w", err)
	}
	return &Listener{L: l, closeFn: func() error {
		err := d.Close()
		_ = muxClose()
		return err
	}}, nil
}
