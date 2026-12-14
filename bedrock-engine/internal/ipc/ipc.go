package ipc

import (
	"bytes"
	"encoding/json"
	"net"
	"net/http"
	"strings"
	"time"
)

const TokenHeader = "X-MineHost-Token"

// Authorize checks if the incoming local HTTP request matches the expected IPC token.
func Authorize(r *http.Request, expectedToken string) bool {
	if expectedToken == "" {
		return true
	}
	return strings.TrimSpace(r.Header.Get(TokenHeader)) == expectedToken
}

// WriteJSON writes a JSON response with status code.
func WriteJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

// PostJSON sends a short-timeout local HTTP POST request with X-MineHost-Token.
func PostJSON(client *http.Client, url string, token string, payload any) (*http.Response, error) {
	body, err := json.Marshal(payload)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequest(http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set(TokenHeader, token)
	}
	if client == nil {
		client = &http.Client{Timeout: 3 * time.Second}
	}
	return client.Do(req)
}

// IsBindRetryable reports whether a socket bind error may resolve once a closing process releases its port.
func IsBindRetryable(err error) bool {
	if err == nil {
		return false
	}
	m := strings.ToLower(err.Error())
	return strings.Contains(m, "address already in use") ||
		strings.Contains(m, "only one usage of each socket address") ||
		strings.Contains(m, "bind:")
}

// ListenTCPWithRetry binds a local TCP listener with a bounded retry window.
func ListenTCPWithRetry(network, addr string, maxWait time.Duration) (net.Listener, error) {
	deadline := time.Now().Add(maxWait)
	for {
		ln, err := net.Listen(network, addr)
		if err == nil {
			return ln, nil
		}
		if !IsBindRetryable(err) || time.Now().After(deadline) {
			return nil, err
		}
		time.Sleep(150 * time.Millisecond)
	}
}
