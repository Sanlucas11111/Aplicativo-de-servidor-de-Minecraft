package netdns

import (
	"fmt"
	"net"
	"os"
	"strings"

	"github.com/pion/ice/v4"
	"github.com/pion/transport/v5"
	"github.com/pion/transport/v5/stdnet"
	"github.com/pion/webrtc/v4"
)

// androidNet wraps stdnet.Net but replaces interface enumeration with addresses passed by the
// Android app (MINEHOST_LOCAL_IPS). On Android 11+ netlink is blocked for apps, so the default
// enumeration returns no interfaces and WebRTC (NetherNet) would gather zero host candidates.
type androidNet struct {
	*stdnet.Net
	ifs []*transport.Interface
}

func (n *androidNet) Interfaces() ([]*transport.Interface, error) { return n.ifs, nil }

func (n *androidNet) InterfaceByIndex(index int) (*transport.Interface, error) {
	for _, ifc := range n.ifs {
		if ifc.Index == index {
			return ifc, nil
		}
	}
	return nil, fmt.Errorf("%w: index=%d", transport.ErrInterfaceNotFound, index)
}

func (n *androidNet) InterfaceByName(name string) (*transport.Interface, error) {
	for _, ifc := range n.ifs {
		if ifc.Name == name {
			return ifc, nil
		}
	}
	return nil, fmt.Errorf("%w: %s", transport.ErrInterfaceNotFound, name)
}

func hasLanIPv4(n transport.Net) bool {
	ifs, err := n.Interfaces()
	if err != nil {
		return false
	}
	for _, ifc := range ifs {
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok && ipn.IP.To4() != nil && !ipn.IP.IsLoopback() {
				return true
			}
		}
	}
	return false
}

func syntheticInterfaces() []*transport.Interface {
	var out []*transport.Interface
	idx := 1
	add := func(name string, ip net.IP, maskBits int, flags net.Flags) {
		ifc := transport.NewInterface(net.Interface{Index: idx, MTU: 1500, Name: name, Flags: flags})
		ifc.AddAddress(&net.IPNet{IP: ip, Mask: net.CIDRMask(maskBits, 32)})
		out = append(out, ifc)
		idx++
	}
	add("lo", net.IPv4(127, 0, 0, 1), 8, net.FlagUp|net.FlagLoopback|net.FlagRunning)
	for i, raw := range strings.Split(os.Getenv("MINEHOST_LOCAL_IPS"), ",") {
		ip := net.ParseIP(strings.TrimSpace(raw))
		if ip == nil || ip.To4() == nil || ip.IsLoopback() {
			continue
		}
		add(fmt.Sprintf("mh%d", i), ip.To4(), 24, net.FlagUp|net.FlagRunning|net.FlagBroadcast|net.FlagMulticast)
	}
	return out
}

// NewNetherNetSettingEngine builds a WebRTC SettingEngine that works on Android 11+ and Windows.
// If udpPort > 0 all player connections share that single UDP port across 127.0.0.1 and active LAN IPv4 interfaces.
// The returned close function releases the UDP mux (may be nil-safe called).
func NewNetherNetSettingEngine(udpPort uint16) (webrtc.SettingEngine, func() error, error) {
	se := webrtc.SettingEngine{}
	closeFn := func() error { return nil }

	std, err := stdnet.NewNet()
	var netImpl transport.Net = std
	if err != nil || !hasLanIPv4(std) {
		netImpl = &androidNet{Net: std, ifs: syntheticInterfaces()}
	}
	se.SetNet(netImpl)
	se.SetIncludeLoopbackCandidate(true)
	se.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})

	if udpPort > 0 {
		candidateIPs := []net.IP{net.IPv4(127, 0, 0, 1)}
		seen := map[string]bool{"127.0.0.1": true}
		if ifs, ierr := netImpl.Interfaces(); ierr == nil {
			for _, ifc := range ifs {
				if ifc.Flags&net.FlagUp == 0 {
					continue
				}
				addrs, _ := ifc.Addrs()
				for _, a := range addrs {
					ipn, ok := a.(*net.IPNet)
					if !ok || ipn.IP == nil {
						continue
					}
					v4 := ipn.IP.To4()
					if v4 == nil || v4.IsUnspecified() || v4.IsLinkLocalUnicast() || v4.IsMulticast() {
						continue
					}
					key := v4.String()
					if seen[key] {
						continue
					}
					seen[key] = true
					candidateIPs = append(candidateIPs, net.IP(append([]byte(nil), v4...)))
				}
			}
		}

		var muxes []ice.UDPMux
		var loopErr error
		for _, ip := range candidateIPs {
			conn, listenErr := netImpl.ListenUDP("udp4", &net.UDPAddr{
				IP:   ip,
				Port: int(udpPort),
			})
			if listenErr != nil {
				if ip.IsLoopback() {
					loopErr = listenErr
				}
				continue
			}
			_ = conn.SetReadBuffer(2 * 1024 * 1024)
			_ = conn.SetWriteBuffer(2 * 1024 * 1024)
			muxes = append(muxes, ice.NewUDPMuxDefault(ice.UDPMuxParams{
				UDPConn: conn,
				Net:     netImpl,
			}))
		}
		if len(muxes) == 0 || loopErr != nil {
			for _, m := range muxes {
				_ = m.Close()
			}
			if loopErr != nil {
				return se, closeFn, fmt.Errorf("allocate UDP mux 127.0.0.1:%d: %w", udpPort, loopErr)
			}
			return se, closeFn, fmt.Errorf("allocate UDP mux on port %d: no sockets bound", udpPort)
		}
		multi := ice.NewMultiUDPMuxDefault(muxes...)
		se.SetICEUDPMux(multi)
		closeFn = multi.Close
	}
	return se, closeFn, nil
}
