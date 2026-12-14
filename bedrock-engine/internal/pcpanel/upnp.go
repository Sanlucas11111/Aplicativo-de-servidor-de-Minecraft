package pcpanel

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// UPnPResult describes the outcome of router UPnP port mapping and CGNAT detection.
type UPnPResult struct {
	Success          bool   `json:"success"`
	RouterExternalIP string `json:"router_external_ip,omitempty"`
	PublicIP         string `json:"public_ip,omitempty"`
	IsCGNAT          bool   `json:"is_cgnat"`
	Message          string `json:"message"`
}

var (
	ssdpLocationRe = regexp.MustCompile(`(?im)^LOCATION:\s*(.+)$`)
	upnpServiceRe  = regexp.MustCompile(`(?s)<serviceType>(urn:schemas-upnp-org:service:WAN(?:IP|PPP)Connection:[12])</serviceType>.*?<controlURL>([^<]+)</controlURL>`)
	upnpExtIPRe    = regexp.MustCompile(`<NewExternalIPAddress>([^<]+)</NewExternalIPAddress>`)
)

// MapUPnPAndCheckCGNAT discovers an UPnP IGD router, maps UDP+TCP on port to localIP,
// and compares the router WAN IP with the internet public IP to detect CGNAT/double NAT.
func MapUPnPAndCheckCGNAT(localIP string, port int) UPnPResult {
	publicIP := fetchPublicIP()

	location, err := discoverIGDLocation()
	if err != nil || location == "" {
		msg := "Nenhum roteador com UPnP ativo foi encontrado nesta rede."
		if publicIP != "" {
			msg += fmt.Sprintf(" Seu IP público de internet é %s (se estiver em CGNAT, use o Playit.gg acima).", publicIP)
		}
		return UPnPResult{
			Success:  false,
			PublicIP: publicIP,
			IsCGNAT:  false,
			Message:  msg,
		}
	}

	serviceType, controlURL, err := fetchIGDControlURL(location)
	if err != nil || controlURL == "" {
		return UPnPResult{
			Success:  false,
			PublicIP: publicIP,
			Message:  fmt.Sprintf("Roteador encontrado (%s), mas serviço WANIPConnection indisponível.", location),
		}
	}

	udpOk := soapAddPortMapping(controlURL, serviceType, localIP, port, "UDP", "MineHost Bedrock UDP")
	tcpOk := soapAddPortMapping(controlURL, serviceType, localIP, port, "TCP", "MineHost Bedrock TCP")
	wanIP := soapGetExternalIP(controlURL, serviceType)

	cgnat := false
	if wanIP != "" && isPrivateOrCGNAT(wanIP) {
		cgnat = true
	} else if wanIP != "" && publicIP != "" && wanIP != publicIP {
		cgnat = true
	}

	if udpOk || tcpOk {
		var sb strings.Builder
		sb.WriteString(fmt.Sprintf("Porta %d aberta no roteador via UPnP (UDP=%s, TCP=%s). ", port, okFail(udpOk), okFail(tcpOk)))
		if cgnat {
			sb.WriteString(fmt.Sprintf("ATENÇÃO — CGNAT/NAT Duplo detectado (WAN do roteador=%s, IP público=%s): sua operadora bloqueia conexões diretas de fora. Use o botão '1-Clique Ativar Link Público (Playit.gg)' acima!", wanIP, nonEmpty(publicIP, "?")))
		} else if wanIP != "" {
			sb.WriteString(fmt.Sprintf("Sem CGNAT! Amigos de fora podem entrar em: %s:%d", wanIP, port))
		} else if publicIP != "" {
			sb.WriteString(fmt.Sprintf("IP público: %s:%d", publicIP, port))
		}
		return UPnPResult{
			Success:          true,
			RouterExternalIP: wanIP,
			PublicIP:         publicIP,
			IsCGNAT:          cgnat,
			Message:          sb.String(),
		}
	}

	return UPnPResult{
		Success:          false,
		RouterExternalIP: wanIP,
		PublicIP:         publicIP,
		IsCGNAT:          cgnat,
		Message:          fmt.Sprintf("O roteador recusou abrir a porta %d via UPnP. Use o Túnel Público Playit.gg acima (não precisa mexer no roteador).", port),
	}
}

func okFail(v bool) string {
	if v {
		return "OK"
	}
	return "Falhou"
}

func nonEmpty(a, b string) string {
	if strings.TrimSpace(a) != "" {
		return a
	}
	return b
}

func discoverIGDLocation() (string, error) {
	targets := []string{
		"urn:schemas-upnp-org:device:InternetGatewayDevice:1",
		"urn:schemas-upnp-org:service:WANIPConnection:1",
		"urn:schemas-upnp-org:service:WANPPPConnection:1",
	}
	conn, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4zero, Port: 0})
	if err != nil {
		return "", err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(2500 * time.Millisecond))

	mcast := &net.UDPAddr{IP: net.IPv4(239, 255, 255, 250), Port: 1900}
	for _, st := range targets {
		msg := fmt.Sprintf("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: %s\r\n\r\n", st)
		_, _ = conn.WriteToUDP([]byte(msg), mcast)
	}
	buf := make([]byte, 4096)
	for {
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			return "", err
		}
		if m := ssdpLocationRe.FindSubmatch(buf[:n]); len(m) >= 2 {
			return strings.TrimSpace(string(m[1])), nil
		}
	}
}

func fetchIGDControlURL(location string) (string, string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, location, nil)
	if err != nil {
		return "", "", err
	}
	resp, err := (&http.Client{Timeout: 3 * time.Second}).Do(req)
	if err != nil {
		return "", "", err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	if err != nil {
		return "", "", err
	}
	m := upnpServiceRe.FindSubmatch(body)
	if len(m) < 3 {
		return "", "", fmt.Errorf("wan connection service not found")
	}
	svcType := string(m[1])
	rel := strings.TrimSpace(string(m[2]))
	baseURL, err := url.Parse(location)
	if err != nil {
		return "", "", err
	}
	relURL, err := url.Parse(rel)
	if err != nil {
		return "", "", err
	}
	return svcType, baseURL.ResolveReference(relURL).String(), nil
}

func soapAddPortMapping(controlURL, serviceType, internalIP string, port int, proto, desc string) bool {
	soap := fmt.Sprintf(`<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:AddPortMapping xmlns:u="%s">
      <NewRemoteHost></NewRemoteHost>
      <NewExternalPort>%d</NewExternalPort>
      <NewProtocol>%s</NewProtocol>
      <NewInternalPort>%d</NewInternalPort>
      <NewInternalClient>%s</NewInternalClient>
      <NewEnabled>1</NewEnabled>
      <NewPortMappingDescription>%s</NewPortMappingDescription>
      <NewLeaseDuration>0</NewLeaseDuration>
    </u:AddPortMapping>
  </s:Body>
</s:Envelope>`, serviceType, port, proto, port, internalIP, desc)
	req, err := http.NewRequest(http.MethodPost, controlURL, bytes.NewBufferString(soap))
	if err != nil {
		return false
	}
	req.Header.Set("Content-Type", `text/xml; charset="utf-8"`)
	req.Header.Set("SOAPAction", fmt.Sprintf(`"%s#AddPortMapping"`, serviceType))
	resp, err := (&http.Client{Timeout: 3 * time.Second}).Do(req)
	if err != nil {
		return false
	}
	_ = resp.Body.Close()
	return resp.StatusCode >= 200 && resp.StatusCode < 300
}

func soapGetExternalIP(controlURL, serviceType string) string {
	soap := fmt.Sprintf(`<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:GetExternalIPAddress xmlns:u="%s" />
  </s:Body>
</s:Envelope>`, serviceType)
	req, err := http.NewRequest(http.MethodPost, controlURL, bytes.NewBufferString(soap))
	if err != nil {
		return ""
	}
	req.Header.Set("Content-Type", `text/xml; charset="utf-8"`)
	req.Header.Set("SOAPAction", fmt.Sprintf(`"%s#GetExternalIPAddress"`, serviceType))
	resp, err := (&http.Client{Timeout: 3 * time.Second}).Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return ""
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 32*1024))
	if err != nil {
		return ""
	}
	if m := upnpExtIPRe.FindSubmatch(body); len(m) >= 2 {
		return strings.TrimSpace(string(m[1]))
	}
	return ""
}

func fetchPublicIP() string {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://api.ipify.org", nil)
	if err != nil {
		return ""
	}
	resp, err := (&http.Client{Timeout: 4 * time.Second}).Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return ""
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 128))
	if err != nil {
		return ""
	}
	ip := strings.TrimSpace(string(b))
	if net.ParseIP(ip) == nil {
		return ""
	}
	return ip
}

func isPrivateOrCGNAT(ipStr string) bool {
	ip := net.ParseIP(strings.TrimSpace(ipStr))
	if ip == nil {
		return false
	}
	v4 := ip.To4()
	if v4 == nil {
		return false
	}
	a, b := int(v4[0]), int(v4[1])
	switch {
	case a == 10:
		return true
	case a == 172 && b >= 16 && b <= 31:
		return true
	case a == 192 && b == 168:
		return true
	case a == 100 && b >= 64 && b <= 127: // CGNAT RFC 6598
		return true
	default:
		return false
	}
}

func isVPNInterfaceIP(ip net.IP) bool {
	v4 := ip.To4()
	if v4 == nil {
		return false
	}
	a, b := int(v4[0]), int(v4[1])
	// Tailscale / CGNAT VPN (100.64.0.0/10), Radmin VPN (26.0.0.0/8), Hamachi (25.0.0.0/8)
	return (a == 100 && b >= 64 && b <= 127) || a == 26 || a == 25
}

func parseHostPortString(raw string) (string, int) {
	h, pStr, err := net.SplitHostPort(strings.TrimSpace(raw))
	if err != nil {
		return "", 0
	}
	p, err := strconv.Atoi(pStr)
	if err != nil || p <= 0 || p > 65535 {
		return "", 0
	}
	return h, p
}
