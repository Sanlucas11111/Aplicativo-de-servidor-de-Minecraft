package pcpanel

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	playitWindowsSignedURL = "https://github.com/playit-cloud/playit-agent/releases/latest/download/playit-windows-x86_64-signed.exe"
	playitLinuxAmd64URL    = "https://github.com/playit-cloud/playit-agent/releases/latest/download/playit-linux-amd64"
	playitLinuxArm64URL    = "https://github.com/playit-cloud/playit-agent/releases/latest/download/playit-linux-aarch64"
)

var (
	ansiEscapeRe  = regexp.MustCompile(`\x1b\[[0-9;]*[a-zA-Z]`)
	playitClaimRe = regexp.MustCompile(`https://playit\.gg/claim/[a-zA-Z0-9_-]+`)
	playitAddrRe  = regexp.MustCompile(`([a-zA-Z0-9_.-]+(?:\.(?:ply\.gg|joinmc\.link|playit\.gg)|(?:\.[0-9]+){3}):[0-9]{2,5})\s*(?:=>|->|$|\s)`)
)

// TunnelState describes the live status of the built-in BoraGG-style public tunnel for the PC panel.
type TunnelState struct {
	Status        string   `json:"status"`
	PublicAddress string   `json:"public_address,omitempty"`
	ClaimURL      string   `json:"claim_url,omitempty"`
	Detail        string   `json:"detail"`
	Logs          []string `json:"logs"`
}

type tunnelManager struct {
	mu      sync.Mutex
	exeDir  string
	dataDir string
	cmd     *exec.Cmd
	state   TunnelState
	logs    *logRing
}

func newTunnelManager(exePath, dataDir string) *tunnelManager {
	return &tunnelManager{
		exeDir:  filepath.Dir(exePath),
		dataDir: dataDir,
		logs:    newLogRing(200),
		state: TunnelState{
			Status: "OFFLINE",
			Detail: "Túnel público desligado. Clique em Ativar para gerar um endereço estilo BoraGG (sem abrir porta no roteador).",
		},
	}
}

func (t *tunnelManager) agentPath() string {
	name := "playit"
	if runtime.GOOS == "windows" {
		name = "playit.exe"
	}
	return filepath.Join(t.exeDir, name)
}

func playitDownloadURL() (string, error) {
	switch runtime.GOOS + "/" + runtime.GOARCH {
	case "windows/amd64":
		return playitWindowsSignedURL, nil
	case "linux/amd64":
		return playitLinuxAmd64URL, nil
	case "linux/arm64":
		return playitLinuxArm64URL, nil
	default:
		return "", fmt.Errorf("download automático do agente Playit não suportado em %s/%s", runtime.GOOS, runtime.GOARCH)
	}
}

func (t *tunnelManager) PublicHostPort() (string, int) {
	t.mu.Lock()
	st := t.state
	t.mu.Unlock()
	if st.Status != "CONNECTED" || strings.TrimSpace(st.PublicAddress) == "" {
		return "", 0
	}
	parts := strings.Split(strings.TrimSpace(st.PublicAddress), ":")
	if len(parts) != 2 {
		return "", 0
	}
	p, err := strconv.Atoi(parts[1])
	if err != nil || p <= 0 || p > 65535 {
		return "", 0
	}
	return parts[0], p
}

func (t *tunnelManager) Snapshot() TunnelState {
	t.mu.Lock()
	st := t.state
	t.mu.Unlock()
	st.Logs = t.logs.Snapshot()
	return st
}

func (t *tunnelManager) Start(localPort int, secretKey string) error {
	dlURL, urlErr := playitDownloadURL()
	if urlErr != nil {
		t.mu.Lock()
		t.state = TunnelState{Status: "ERROR", Detail: urlErr.Error()}
		t.mu.Unlock()
		t.logs.Add("[tunnel] ERRO: " + urlErr.Error())
		return urlErr
	}

	t.Stop()

	bin := t.agentPath()
	if _, err := os.Stat(bin); os.IsNotExist(err) {
		t.mu.Lock()
		t.state = TunnelState{
			Status: "DOWNLOADING",
			Detail: "Baixando agente oficial Playit.gg (1ª vez)...",
		}
		t.mu.Unlock()
		t.logs.Add("[tunnel] Baixando " + dlURL)

		if err := downloadFile(dlURL, bin); err != nil {
			msg := fmt.Sprintf("Falha ao baixar Playit.gg: %v", err)
			t.mu.Lock()
			t.state = TunnelState{Status: "ERROR", Detail: msg}
			t.mu.Unlock()
			t.logs.Add("[tunnel] ERRO: " + msg)
			return errors.New(msg)
		}
		t.logs.Add("[tunnel] Agente salvo em " + bin)
	}
	if runtime.GOOS != "windows" {
		_ = os.Chmod(bin, 0755)
	}

	srvDir := filepath.Join(t.dataDir, "server")
	_ = os.MkdirAll(srvDir, 0755)
	secretPath := filepath.Join(srvDir, "playit.toml")
	if strings.TrimSpace(secretKey) != "" {
		_ = os.WriteFile(secretPath, []byte(fmt.Sprintf("secret_key = %q\n", strings.TrimSpace(secretKey))), 0600)
	}

	args := []string{"--secret_path", secretPath, "--stdout"}
	cmd := exec.Command(bin, args...)
	cmd.Dir = srvDir
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		msg := fmt.Sprintf("Erro ao iniciar Playit: %v", err)
		t.mu.Lock()
		t.state = TunnelState{Status: "ERROR", Detail: msg}
		t.mu.Unlock()
		t.logs.Add("[tunnel] ERRO: " + msg)
		return errors.New(msg)
	}

	t.mu.Lock()
	t.cmd = cmd
	t.state = TunnelState{
		Status: "STARTING",
		Detail: fmt.Sprintf("Conectando túnel público Playit para porta local %d...", localPort),
	}
	t.mu.Unlock()
	t.logs.Add(fmt.Sprintf("[tunnel] Iniciado %s %s", bin, strings.Join(args, " ")))

	go t.readOutput(cmd, stdout, localPort)
	return nil
}

func (t *tunnelManager) readOutput(cmd *exec.Cmd, stdout io.ReadCloser, localPort int) {
	sc := bufio.NewScanner(stdout)
	sc.Buffer(make([]byte, 32*1024), 256*1024)
	for sc.Scan() {
		line := ansiEscapeRe.ReplaceAllString(sc.Text(), "")
		if strings.TrimSpace(line) == "" {
			continue
		}
		t.logs.Add(line)

		t.mu.Lock()
		if t.cmd == cmd {
			if m := playitClaimRe.FindString(line); m != "" {
				t.state.Status = "CLAIM_REQUIRED"
				t.state.ClaimURL = m
				t.state.Detail = fmt.Sprintf("1) Abra o link Playit abaixo e clique em Claim. 2) Crie um túnel Minecraft Bedrock / UDP+TCP apontando para a porta local %d.", localPort)
			}
			if m := playitAddrRe.FindStringSubmatch(line); len(m) >= 2 {
				t.state.Status = "CONNECTED"
				t.state.PublicAddress = m[1]
				t.state.Detail = "Link público ativo! Envie esse endereço para qualquer amigo entrar sem abrir porta no roteador."
			}
		}
		t.mu.Unlock()
	}

	err := cmd.Wait()
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.cmd == cmd {
		t.cmd = nil
		if t.state.Status != "OFFLINE" {
			t.state.Status = "OFFLINE"
			if err != nil {
				t.state.Detail = fmt.Sprintf("Túnel encerrado (%v)", err)
			} else {
				t.state.Detail = "Túnel desligado."
			}
		}
	}
}

func (t *tunnelManager) Stop() {
	t.mu.Lock()
	cmd := t.cmd
	t.cmd = nil
	t.state = TunnelState{
		Status: "OFFLINE",
		Detail: "Túnel público desligado.",
	}
	t.mu.Unlock()

	if cmd == nil || cmd.Process == nil {
		return
	}
	_ = cmd.Process.Signal(os.Interrupt)
	done := make(chan struct{})
	go func() {
		_, _ = cmd.Process.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		_ = cmd.Process.Kill()
	}
}

func downloadFile(urlStr, dstPath string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, urlStr, nil)
	if err != nil {
		return err
	}
	client := &http.Client{Timeout: 90 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("HTTP %s", resp.Status)
	}
	_ = os.MkdirAll(filepath.Dir(dstPath), 0755)
	tmp := dstPath + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		return err
	}
	_, copyErr := io.Copy(f, resp.Body)
	closeErr := f.Close()
	if copyErr != nil {
		_ = os.Remove(tmp)
		return copyErr
	}
	if closeErr != nil {
		_ = os.Remove(tmp)
		return closeErr
	}
	return os.Rename(tmp, dstPath)
}
