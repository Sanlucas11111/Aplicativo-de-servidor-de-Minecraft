package netdns

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	// Embedded Mozilla CA bundle: used automatically by crypto/x509 when the OS has no
	// readable root store (Android has no /etc/ssl/certs; LG K40S Android 9 roots are old).
	_ "golang.org/x/crypto/x509roots/fallback"
)

// androidCADirs are the directories where Android keeps its trusted root certificates.
var androidCADirs = []string{
	"/apex/com.android.conscrypt/cacerts",
	"/system/etc/security/cacerts",
}

var (
	rootPoolOnce sync.Once
	rootPool     *x509.CertPool
)

// ConfigureAndroidDNS sets up a pure-Go DNS resolver for Android where /etc/resolv.conf does not exist,
// and installs an HTTP transport with valid root CAs as the process-wide default.
// It reads comma-separated DNS servers from MINEHOST_DNS and falls back to 1.1.1.1 and 8.8.8.8.
func ConfigureAndroidDNS() {
	servers := parseDNSServers(os.Getenv("MINEHOST_DNS"))
	dialer := &net.Dialer{Timeout: 4 * time.Second}

	if runtime.GOOS != "windows" {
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

	tr := NewHTTPTransport()
	http.DefaultTransport = tr
	http.DefaultClient.Transport = tr
}

// RootCAs returns the root pool used for TLS (nil on Windows = use the native store).
func RootCAs() *x509.CertPool {
	rootPoolOnce.Do(func() { rootPool = buildRootCAPool() })
	return rootPool
}

func buildRootCAPool() *x509.CertPool {
	if runtime.GOOS == "windows" {
		return nil
	}
	pool, err := x509.SystemCertPool()
	if err != nil || pool == nil {
		pool = x509.NewCertPool()
	}
	for _, dir := range androidCADirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			if e.IsDir() {
				continue
			}
			data, err := os.ReadFile(filepath.Join(dir, e.Name()))
			if err != nil {
				continue
			}
			if !pool.AppendCertsFromPEM(data) {
				if cert, err := x509.ParseCertificate(data); err == nil {
					pool.AddCert(cert)
				}
			}
		}
	}
	return pool
}

// NewHTTPTransport returns a transport using the Go resolver and valid root CAs.
func NewHTTPTransport() *http.Transport {
	dialer := &net.Dialer{
		Timeout:   10 * time.Second,
		KeepAlive: 30 * time.Second,
		Resolver:  net.DefaultResolver,
	}
	return &http.Transport{
		DialContext:           dialer.DialContext,
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          16,
		IdleConnTimeout:       60 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
		TLSClientConfig: &tls.Config{
			RootCAs:    RootCAs(),
			MinVersion: tls.VersionTLS12,
		},
	}
}

// NewHTTPClient returns an HTTP client bound to the configured Go resolver and root CAs.
func NewHTTPClient() *http.Client {
	return &http.Client{
		Timeout:   20 * time.Second,
		Transport: NewHTTPTransport(),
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
