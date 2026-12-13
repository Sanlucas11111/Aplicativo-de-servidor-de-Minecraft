package netdns

import (
	"context"
	"net"
	"net/http"
	"os"
	"strings"
	"time"
)

// ConfigureAndroidDNS sets up a pure-Go DNS resolver for Android where /etc/resolv.conf does not exist.
// It reads comma-separated DNS servers from MINEHOST_DNS and falls back to 1.1.1.1 and 8.8.8.8.
func ConfigureAndroidDNS() {
	servers := parseDNSServers(os.Getenv("MINEHOST_DNS"))
	dialer := &net.Dialer{Timeout: 4 * time.Second}

	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			for _, srv := range servers {
				conn, err := dialer.DialContext(ctx, network, srv)
				if err == nil {
					return conn, nil
				}
			}
			return dialer.DialContext(ctx, network, "1.1.1.1:53")
		},
	}
}

// NewHTTPClient returns an HTTP client bound to the configured Go resolver.
func NewHTTPClient() *http.Client {
	dialer := &net.Dialer{
		Timeout:   10 * time.Second,
		KeepAlive: 30 * time.Second,
		Resolver:  net.DefaultResolver,
	}
	return &http.Client{
		Timeout: 20 * time.Second,
		Transport: &http.Transport{
			DialContext:           dialer.DialContext,
			ForceAttemptHTTP2:     true,
			MaxIdleConns:          16,
			IdleConnTimeout:       60 * time.Second,
			TLSHandshakeTimeout:   10 * time.Second,
			ExpectContinueTimeout: 1 * time.Second,
		},
	}
}

func parseDNSServers(raw string) []string {
	var out []string
	for _, part := range strings.Split(raw, ",") {
		p := strings.TrimSpace(part)
		if p == "" {
			continue
		}
		if !strings.Contains(p, ":") {
			p = net.JoinHostPort(p, "53")
		}
		out = append(out, p)
	}
	if len(out) == 0 {
		return []string{"1.1.1.1:53", "8.8.8.8:53"}
	}
	return out
}
