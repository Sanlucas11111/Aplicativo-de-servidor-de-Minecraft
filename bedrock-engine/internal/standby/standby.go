package standby

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/lobby"
	"minehost/bedrock-engine/internal/memtune"
	"minehost/bedrock-engine/internal/proxy"
)

type lobbyCtrlProbe struct {
	ControlAddr string `json:"control_addr"`
	IPCToken    string `json:"ipc_token"`
}

// Run starts Lobby + Smart Proxy inside a single Go runtime process to halve
// Android child-process count (mitigating Android 12-16 Phantom Process Killer) and save RAM.
func Run(ctx context.Context, lobbyCfgPath string, proxyCfgPath string) error {
	prevStandby := os.Getenv("MINEHOST_IN_STANDBY")
	_ = os.Setenv("MINEHOST_IN_STANDBY", "1")
	defer func() {
		if prevStandby == "" {
			_ = os.Unsetenv("MINEHOST_IN_STANDBY")
		} else {
			_ = os.Setenv("MINEHOST_IN_STANDBY", prevStandby)
		}
	}()

	rawLobby, err := os.ReadFile(lobbyCfgPath)
	if err != nil {
		return fmt.Errorf("read lobby config: %w", err)
	}
	var probe lobbyCtrlProbe
	if err := json.Unmarshal(rawLobby, &probe); err != nil {
		return fmt.Errorf("decode lobby probe config: %w", err)
	}
	if strings.TrimSpace(probe.ControlAddr) == "" {
		probe.ControlAddr = "127.0.0.1:28992"
	}

	memtune.ApplyFromEnv(224)

	sigCtx, stop := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	runCtx, cancel := context.WithCancel(sigCtx)
	defer cancel()
	memtune.WatchParent(runCtx, "standby", cancel)
	memtune.StartMetricsReporter(runCtx, "standby", 2*time.Second, func() (int, int, string) {
		return 0, 0, "standby"
	})

	lobbyErrCh := make(chan error, 1)
	go func() {
		lobbyErrCh <- lobby.Run(runCtx, lobbyCfgPath)
	}()

	if err := waitForLobbyControl(runCtx, probe.ControlAddr, probe.IPCToken, lobbyErrCh); err != nil {
		cancel()
		return err
	}

	proxyErrCh := make(chan error, 1)
	go func() {
		proxyErrCh <- proxy.Run(runCtx, proxyCfgPath)
	}()

	fmt.Printf("[MINEHOST_STANDBY_READY] lobby_control=%s\n", probe.ControlAddr)

	select {
	case <-runCtx.Done():
		cancel()
		return nil
	case lerr := <-lobbyErrCh:
		cancel()
		if runCtx.Err() != nil && ctx.Err() != nil {
			return nil
		}
		if lerr != nil {
			return fmt.Errorf("lobby in standby exited: %w", lerr)
		}
		return nil
	case perr := <-proxyErrCh:
		cancel()
		if runCtx.Err() != nil && ctx.Err() != nil {
			return nil
		}
		if perr != nil {
			return fmt.Errorf("proxy in standby exited: %w", perr)
		}
		return nil
	}
}

func waitForLobbyControl(ctx context.Context, controlAddr string, token string, lobbyErrCh <-chan error) error {
	url := fmt.Sprintf("http://%s/players", controlAddr)
	client := &http.Client{Timeout: 600 * time.Millisecond}
	deadline := time.Now().Add(30 * time.Second)
	for time.Now().Before(deadline) {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case err := <-lobbyErrCh:
			if err != nil {
				return err
			}
			return fmt.Errorf("lobby exited before standby ready")
		default:
		}
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
		if token != "" {
			req.Header.Set(ipc.TokenHeader, token)
		}
		resp, err := client.Do(req)
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode == http.StatusOK {
				return nil
			}
		}
		time.Sleep(80 * time.Millisecond)
	}
	return fmt.Errorf("timeout waiting for lobby control %s", controlAddr)
}
