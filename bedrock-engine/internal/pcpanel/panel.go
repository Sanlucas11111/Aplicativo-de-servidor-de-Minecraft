package pcpanel

import (
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"minehost/bedrock-engine/internal/bedrocknet"
	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/mcserver"
	"minehost/bedrock-engine/internal/proxy"
)

// Options configures the local Web Control Panel / Desktop App for PC & Linux.
type Options struct {
	DataDir     string
	Addr        string
	OpenBrowser bool
	AppMode     bool
}

// Settings holds persisted server/lobby configuration in <DataDir>/server/pc_settings.json.
type Settings struct {
	SchemaVersion      int                `json:"schema_version"`
	ServerName         string             `json:"server_name"`
	MOTD               string             `json:"motd"`
	ExternalPort       int                `json:"external_port"`
	FixedPortLocked    bool               `json:"fixed_port_locked"`
	LobbyPort          int                `json:"lobby_port"`
	MainPort           int                `json:"main_port"`
	MinecraftVersion   string             `json:"minecraft_version"`
	RamLimitMB         int                `json:"ram_limit_mb"`
	MaxPlayers         int                `json:"max_players"`
	ChunkRadius        int                `json:"chunk_radius"`
	GameMode           string             `json:"gamemode"`
	Difficulty         string             `json:"difficulty"`
	WorldType          string             `json:"world_type"`
	ImportedChunkMode  string             `json:"imported_chunk_mode"`
	Seed               string             `json:"seed"`
	GenerateStructures bool               `json:"generate_structures"`
	XboxAuth           bool               `json:"xbox_auth"`
	ActiveWorldFolder  string             `json:"active_world_folder"`
	EnableTCP          bool               `json:"enable_tcp"`
	AutoWake           bool               `json:"auto_wake"`
	AutoStopMinutes    int                `json:"auto_stop_minutes"`
	Gamerules          mcserver.Gamerules `json:"gamerules"`
	LobbyTitle         string             `json:"lobby_title"`
	LobbySubtitle      string             `json:"lobby_subtitle"`
}

func defaultSettings() Settings {
	return Settings{
		SchemaVersion:      3,
		ServerName:         "Mundo dos Amigos",
		MOTD:               "MineHost Bedrock - PC Local",
		ExternalPort:       19132,
		FixedPortLocked:    true,
		LobbyPort:          29133,
		MainPort:           29134,
		MinecraftVersion:   "1.26.70",
		RamLimitMB:         512,
		MaxPlayers:         8,
		ChunkRadius:        8,
		GameMode:           "survival",
		Difficulty:         "normal",
		WorldType:          "natural",
		ImportedChunkMode:  "auto",
		Seed:               "404040",
		GenerateStructures: true,
		XboxAuth:           false,
		ActiveWorldFolder:  "world",
		EnableTCP:          true,
		AutoWake:           true,
		AutoStopMinutes:    10,
		Gamerules: mcserver.Gamerules{
			PvP:                 true,
			KeepInventory:       true,
			DoDaylightCycle:     true,
			DoWeatherCycle:      true,
			MobGriefing:         true,
			NaturalRegeneration: true,
			ShowCoordinates:     true,
		},
		LobbyTitle:    "Bem-vindo ao servidor!",
		LobbySubtitle: "Preparando o mundo principal...",
	}
}

type WorldEntry struct {
	FolderName   string `json:"folder_name"`
	DisplayName  string `json:"display_name"`
	SizeBytes    int64  `json:"size_bytes"`
	IsActive     bool   `json:"is_active"`
	HasLevelDat  bool   `json:"has_level_dat"`
	LastModified int64  `json:"last_modified"`
}

type logRing struct {
	mu    sync.Mutex
	lines []string
	max   int
}

func newLogRing(max int) *logRing {
	return &logRing{max: max}
}

func (r *logRing) Add(line string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if len(r.lines) >= r.max {
		r.lines = append(r.lines[1:], line)
	} else {
		r.lines = append(r.lines, line)
	}
}

func (r *logRing) Snapshot() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, len(r.lines))
	copy(out, r.lines)
	return out
}

type childProc struct {
	role   string
	mu     sync.Mutex
	cmd    *exec.Cmd
	logs   *logRing
	state  string
	onLine func(string)
	onExit func(int)
}

func newChildProc(role string, onLine func(string), onExit func(int)) *childProc {
	return &childProc{
		role:   role,
		logs:   newLogRing(400),
		state:  "STOPPED",
		onLine: onLine,
		onExit: onExit,
	}
}

func (p *childProc) State() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.state
}

func (p *childProc) Start(exe string, args []string, workDir string) error {
	p.Stop(3 * time.Second)
	cmd := exec.Command(exe, args...)
	cmd.Dir = workDir
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		return err
	}
	p.mu.Lock()
	p.cmd = cmd
	p.state = "STARTING"
	p.mu.Unlock()
	p.logs.Add(fmt.Sprintf("[minehost-pc] Iniciado %s: %s", p.role, strings.Join(args, " ")))

	go func() {
		sc := bufio.NewScanner(stdout)
		sc.Buffer(make([]byte, 64*1024), 512*1024)
		for sc.Scan() {
			line := sc.Text()
			if strings.HasPrefix(line, "[MINEHOST_METRICS] ") {
				continue
			}
			p.logs.Add(line)
			if p.onLine != nil {
				p.onLine(line)
			}
		}
		err := cmd.Wait()
		code := 0
		if err != nil {
			var ee *exec.ExitError
			if errors.As(err, &ee) {
				code = ee.ExitCode()
			} else {
				code = 1
			}
		}
		p.mu.Lock()
		if p.cmd == cmd {
			p.cmd = nil
			if p.state != "STOPPED" {
				if code != 0 {
					p.state = "ERROR"
				} else {
					p.state = "STOPPED"
				}
			}
		}
		p.mu.Unlock()
		p.logs.Add(fmt.Sprintf("[minehost-pc] Processo %s encerrado (código %d)", p.role, code))
		if p.onExit != nil {
			p.onExit(code)
		}
	}()
	return nil
}

func (p *childProc) SetState(s string) {
	p.mu.Lock()
	p.state = s
	p.mu.Unlock()
}

func (p *childProc) Stop(timeout time.Duration) {
	p.mu.Lock()
	cmd := p.cmd
	p.state = "STOPPED"
	p.mu.Unlock()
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
	case <-time.After(timeout):
		_ = cmd.Process.Kill()
	}
	p.mu.Lock()
	if p.cmd == cmd {
		p.cmd = nil
	}
	p.mu.Unlock()
}

type Manager struct {
	dataDir string
	exePath string
	token   string

	mu            sync.Mutex
	settings      Settings
	hostingActive bool
	proxyTarget   string
	lastError     string
	mainPlayers   []string
	lobbyPlayers  []string

	proxyProc *childProc
	lobbyProc *childProc
	mainProc  *childProc
	tunnelMgr *tunnelManager

	proxyCtrlAddr string
	lobbyCtrlAddr string
	mainCtrlAddr  string
	wakePort      int
}

func randomToken() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func newManager(dataDir string) (*Manager, error) {
	absData, err := filepath.Abs(dataDir)
	if err != nil {
		return nil, err
	}
	exe, err := os.Executable()
	if err != nil {
		return nil, err
	}
	m := &Manager{
		dataDir:       absData,
		exePath:       exe,
		token:         randomToken(),
		proxyTarget:   "lobby",
		tunnelMgr:     newTunnelManager(exe, absData),
		proxyCtrlAddr: fmt.Sprintf("127.0.0.1:%d", freePort("tcp")),
		lobbyCtrlAddr: fmt.Sprintf("127.0.0.1:%d", freePort("tcp")),
		mainCtrlAddr:  fmt.Sprintf("127.0.0.1:%d", freePort("tcp")),
		wakePort:      freePort("tcp"),
	}
	m.ensureDirs()
	m.loadOrInitSettings()

	m.proxyProc = newChildProc("proxy", func(line string) {
		if strings.HasPrefix(line, "[MINEHOST_PROXY_READY]") {
			m.proxyProc.SetState("ONLINE")
		}
	}, nil)
	m.lobbyProc = newChildProc("lobby", func(line string) {
		if strings.HasPrefix(line, "[MINEHOST_LOBBY_READY]") {
			m.lobbyProc.SetState("ONLINE")
		}
	}, nil)
	m.mainProc = newChildProc("main", func(line string) {
		if strings.Contains(line, "[ERRO]") || strings.HasPrefix(line, "[MINEHOST_FATAL]") {
			m.mu.Lock()
			m.lastError = line
			m.mu.Unlock()
		}
		if strings.HasPrefix(line, "[MINEHOST_READY]") {
			go m.confirmMainReady()
		}
	}, func(code int) {
		m.mu.Lock()
		m.proxyTarget = "lobby"
		m.mainPlayers = nil
		m.mu.Unlock()
		_, _ = ipc.PostJSON(nil, "http://"+m.proxyCtrlAddr+"/route", m.token, map[string]any{"target": "lobby"})
	})
	return m, nil
}

func freePort(network string) int {
	if network == "udp" {
		pc, err := net.ListenPacket("udp", "127.0.0.1:0")
		if err != nil {
			return 28999
		}
		defer pc.Close()
		return pc.LocalAddr().(*net.UDPAddr).Port
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 28998
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port
}

func (m *Manager) ensureDirs() {
	for _, sub := range []string{
		"", "world", "worlds", "players", "addons", filepath.Join("addons", "resource_packs"),
		"plugins", "config", "logs", "backups", "keys", "server",
	} {
		_ = os.MkdirAll(filepath.Join(m.dataDir, sub), 0755)
	}
}

func (m *Manager) settingsPath() string {
	return filepath.Join(m.dataDir, "server", "pc_settings.json")
}

func (m *Manager) loadOrInitSettings() {
	s := defaultSettings()
	if raw, err := os.ReadFile(m.settingsPath()); err == nil {
		var meta struct {
			SchemaVersion int `json:"schema_version"`
		}
		_ = json.Unmarshal(raw, &meta)
		_ = json.Unmarshal(raw, &s)
		s.SchemaVersion = meta.SchemaVersion
	}
	if s.SchemaVersion < 3 {
		s.EnableTCP = true
		s.SchemaVersion = 3
	}
	if s.ExternalPort <= 0 {
		s.ExternalPort = 19132
	}
	if s.LobbyPort <= 0 || s.LobbyPort == s.ExternalPort {
		s.LobbyPort = 29133
	}
	if s.MainPort <= 0 || s.MainPort == s.ExternalPort || s.MainPort == s.LobbyPort {
		s.MainPort = 29134
	}
	if s.ActiveWorldFolder == "" {
		s.ActiveWorldFolder = "world"
	}
	if strings.TrimSpace(s.ImportedChunkMode) == "" {
		s.ImportedChunkMode = "auto"
	}
	m.settings = s
	_ = m.saveSettingsLocked()
}

func (m *Manager) saveSettingsLocked() error {
	b, err := json.MarshalIndent(m.settings, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(m.settingsPath(), b, 0644)
}

func (m *Manager) resolveWorldDir(folder string) string {
	clean := strings.TrimSpace(folder)
	if clean == "" || clean == "world" {
		return filepath.Join(m.dataDir, "world")
	}
	return filepath.Join(m.dataDir, "worlds", clean)
}

func (m *Manager) buildServerConfig(s Settings, worldDir string) mcserver.Config {
	netherAddr := ""
	netherUDPPort := 0
	if s.EnableTCP {
		netherAddr = fmt.Sprintf("127.0.0.1:%d", s.MainPort)
		netherUDPPort = s.MainPort + 100
	}
	discAddr := fmt.Sprintf("127.0.0.1:%d", s.MainPort+200)
	return mcserver.Config{
		ServerName:         s.MOTD,
		ListenAddr:         fmt.Sprintf("127.0.0.1:%d", s.MainPort),
		NetherNetAddr:      netherAddr,
		NetherNetUDPPort:   netherUDPPort,
		DiscoveryAddr:      discAddr,
		IdentityKeyPath:    filepath.Join(m.dataDir, "keys", "server_identity_key.pem"),
		ControlAddr:        m.mainCtrlAddr,
		IPCToken:           m.token,
		WorldDir:           worldDir,
		PlayersDir:         filepath.Join(m.dataDir, "players"),
		ConfigDir:          filepath.Join(m.dataDir, "config"),
		PluginsDir:         filepath.Join(m.dataDir, "plugins"),
		AddonsDir:          filepath.Join(m.dataDir, "addons"),
		MaxPlayers:         s.MaxPlayers,
		ChunkRadius:        s.ChunkRadius,
		XboxAuth:           s.XboxAuth,
		GameMode:           s.GameMode,
		Difficulty:         s.Difficulty,
		WorldType:          s.WorldType,
		Seed:               s.Seed,
		GenerateStructures: s.GenerateStructures,
		Gamerules:          s.Gamerules,
		MaxRamMB:           s.RamLimitMB,
		MinecraftVersion:   s.MinecraftVersion,
		ImportedChunkMode:  s.ImportedChunkMode,
	}
}

func (m *Manager) StartHosting() error {
	m.mu.Lock()
	s := m.settings
	if m.hostingActive {
		m.mu.Unlock()
		return nil
	}
	m.lastError = ""
	m.mu.Unlock()

	lobbyNetherAddr := ""
	lobbyNetherUDPPort := 0
	lobbyWebRTCAddr := ""
	mainWebRTCAddr := ""
	if s.EnableTCP {
		lobbyNetherAddr = fmt.Sprintf("127.0.0.1:%d", s.LobbyPort)
		lobbyNetherUDPPort = s.LobbyPort + 100
		lobbyWebRTCAddr = fmt.Sprintf("127.0.0.1:%d", s.LobbyPort+100)
		mainWebRTCAddr = fmt.Sprintf("127.0.0.1:%d", s.MainPort+100)
	}
	lobbyDiscAddr := fmt.Sprintf("127.0.0.1:%d", s.LobbyPort+200)
	mainDiscAddr := fmt.Sprintf("127.0.0.1:%d", s.MainPort+200)
	idKeyPath := filepath.Join(m.dataDir, "keys", "server_identity_key.pem")

	lobbyCfg := map[string]any{
		"server_name":            s.ServerName + " (Lobby)",
		"listen_addr":            fmt.Sprintf("127.0.0.1:%d", s.LobbyPort),
		"nethernet_addr":         lobbyNetherAddr,
		"nethernet_udp_port":     lobbyNetherUDPPort,
		"discovery_addr":         lobbyDiscAddr,
		"identity_key_path":      idKeyPath,
		"control_addr":           m.lobbyCtrlAddr,
		"ipc_token":              m.token,
		"xbox_auth":              s.XboxAuth,
		"max_players":            16,
		"fallback_transfer_host": preferredLanIP(),
		"fallback_transfer_port": s.ExternalPort,
		"welcome_title":          s.LobbyTitle,
		"welcome_subtitle":       s.LobbySubtitle,
		"initial_bossbar_text":   "Aguardando servidor principal...",
		"show_bossbar":           true,
		"minecraft_version":      s.MinecraftVersion,
		"waiting_messages": []string{
			"Bem-vindo ao servidor!",
			"Nosso servidor principal está iniciando...",
			"Carregando o mundo...",
			"Quase tudo pronto! Aguarde.",
		},
		"max_ram_mb": 64,
	}
	lobbyPath := filepath.Join(m.dataDir, "server", "pc_lobby.json")
	if b, err := json.MarshalIndent(lobbyCfg, "", "  "); err == nil {
		_ = os.WriteFile(lobbyPath, b, 0644)
	}
	if err := m.lobbyProc.Start(m.exePath, []string{"lobby", "--config", lobbyPath}, m.dataDir); err != nil {
		return err
	}
	if !waitHTTP("http://"+m.lobbyCtrlAddr+"/players", m.token, 12*time.Second) {
		return errors.New("lobby não respondeu na porta de controle")
	}
	m.lobbyProc.SetState("ONLINE")

	advProto, advVer := versionProtocolAndString(s.MinecraftVersion)
	proxyCfg := proxy.Config{
		ListenHost:          "0.0.0.0",
		ExternalPort:        s.ExternalPort,
		LobbyAddr:           fmt.Sprintf("127.0.0.1:%d", s.LobbyPort),
		MainAddr:            fmt.Sprintf("127.0.0.1:%d", s.MainPort),
		LobbyWebRTCAddr:     lobbyWebRTCAddr,
		MainWebRTCAddr:      mainWebRTCAddr,
		EnableLANDiscovery:  true,
		DiscoveryPort:       7551,
		LobbyDiscoveryAddr:  lobbyDiscAddr,
		MainDiscoveryAddr:   mainDiscAddr,
		ControlAddr:         m.proxyCtrlAddr,
		OrchestratorWakeURL: fmt.Sprintf("http://127.0.0.1:%d/api/v1/wake", m.wakePort),
		IPCToken:            m.token,
		InitialTarget:       "lobby",
		WakeOnPing:          false,
		EnableTCP:           s.EnableTCP,
		AdvertisedProtocol:  advProto,
		AdvertisedVersion:   advVer,
		MaxRamMB:            32,
	}
	proxyPath := filepath.Join(m.dataDir, "server", "pc_proxy.json")
	if b, err := json.MarshalIndent(proxyCfg, "", "  "); err == nil {
		_ = os.WriteFile(proxyPath, b, 0644)
	}
	if err := m.proxyProc.Start(m.exePath, []string{"proxy", "--config", proxyPath}, m.dataDir); err != nil {
		return err
	}
	if !waitHTTP("http://"+m.proxyCtrlAddr+"/status", m.token, 12*time.Second) {
		return errors.New("proxy não respondeu na porta de controle")
	}
	m.proxyProc.SetState("ONLINE")

	m.mu.Lock()
	m.hostingActive = true
	m.proxyTarget = "lobby"
	m.mu.Unlock()
	return nil
}

func (m *Manager) StartMain() error {
	m.mu.Lock()
	if !m.hostingActive {
		m.mu.Unlock()
		if err := m.StartHosting(); err != nil {
			return err
		}
		m.mu.Lock()
	}
	st := m.mainProc.State()
	if st == "ONLINE" || st == "STARTING" {
		m.mu.Unlock()
		return nil
	}
	s := m.settings
	m.lastError = ""
	m.mu.Unlock()

	srvCfg := m.buildServerConfig(s, m.resolveWorldDir(s.ActiveWorldFolder))
	srvPath := filepath.Join(m.dataDir, "server", "pc_server.json")
	b, _ := json.MarshalIndent(srvCfg, "", "  ")
	_ = os.WriteFile(srvPath, b, 0644)

	return m.mainProc.Start(m.exePath, []string{"server", "--config", srvPath}, m.dataDir)
}

func (m *Manager) StopMain() {
	m.mu.Lock()
	m.proxyTarget = "lobby"
	m.mu.Unlock()
	_, _ = ipc.PostJSON(nil, "http://"+m.proxyCtrlAddr+"/route", m.token, map[string]any{"target": "lobby"})
	_, _ = ipc.PostJSON(nil, "http://"+m.mainCtrlAddr+"/graceful-stop", m.token, map[string]any{})
	time.Sleep(400 * time.Millisecond)
	m.mainProc.Stop(5 * time.Second)
}

func (m *Manager) StopAll() {
	m.StopMain()
	m.tunnelMgr.Stop()
	m.proxyProc.Stop(3 * time.Second)
	m.lobbyProc.Stop(3 * time.Second)
	m.mu.Lock()
	m.hostingActive = false
	m.proxyTarget = "lobby"
	m.mu.Unlock()
}

func (m *Manager) confirmMainReady() {
	m.mu.Lock()
	port := m.settings.MainPort
	extPort := m.settings.ExternalPort
	m.mu.Unlock()

	if _, _, err := ProbeRakNet("127.0.0.1", port, 2500*time.Millisecond); err != nil {
		time.Sleep(400 * time.Millisecond)
		if _, _, err2 := ProbeRakNet("127.0.0.1", port, 2500*time.Millisecond); err2 != nil {
			m.mu.Lock()
			m.lastError = fmt.Sprintf("Servidor não respondeu na porta %d: %v", port, err2)
			m.mu.Unlock()
			return
		}
	}
	m.mainProc.SetState("ONLINE")
	_, _ = ipc.PostJSON(nil, "http://"+m.lobbyCtrlAddr+"/progress", m.token, map[string]any{
		"phase": "READY", "percent": 100, "chat_message": "Servidor pronto! Transferindo...",
	})
	_, _ = ipc.PostJSON(nil, "http://"+m.proxyCtrlAddr+"/route", m.token, map[string]any{"target": "main"})
	m.mu.Lock()
	m.proxyTarget = "main"
	m.mu.Unlock()

	pubHost, pubPort := m.tunnelMgr.PublicHostPort()
	_, _ = ipc.PostJSON(nil, "http://"+m.lobbyCtrlAddr+"/transfer-all", m.token, map[string]any{
		"fallback_host": preferredLanIP(),
		"fallback_port": extPort,
		"public_host":   pubHost,
		"public_port":   pubPort,
		"message":       "Conectando ao servidor principal!",
	})
}

func (m *Manager) CreateWorld(name, seed, worldType, gamemode, difficulty string, structures bool) (WorldEntry, error) {
	folder := sanitizeFolder(name)
	targetDir := m.resolveWorldDir(folder)
	for i := 2; ; i++ {
		if _, err := os.Stat(targetDir); os.IsNotExist(err) {
			break
		}
		entries, _ := os.ReadDir(targetDir)
		if len(entries) == 0 {
			break
		}
		folder = fmt.Sprintf("%s_%d", sanitizeFolder(name), i)
		targetDir = m.resolveWorldDir(folder)
	}
	if err := os.MkdirAll(targetDir, 0755); err != nil {
		return WorldEntry{}, err
	}
	display := strings.TrimSpace(name)
	if display == "" {
		display = folder
	}
	_ = os.WriteFile(filepath.Join(targetDir, "levelname.txt"), []byte(display), 0644)

	m.mu.Lock()
	m.settings.ActiveWorldFolder = folder
	if strings.TrimSpace(seed) != "" {
		m.settings.Seed = strings.TrimSpace(seed)
	}
	if worldType != "" {
		m.settings.WorldType = worldType
	}
	if gamemode != "" {
		m.settings.GameMode = gamemode
	}
	if difficulty != "" {
		m.settings.Difficulty = difficulty
	}
	m.settings.GenerateStructures = structures
	_ = m.saveSettingsLocked()
	s := m.settings
	wasMainOnline := m.mainProc.State() == "ONLINE" || m.mainProc.State() == "STARTING"
	m.mu.Unlock()

	if wasMainOnline {
		m.StopMain()
	}

	initCfg := m.buildServerConfig(s, targetDir)
	initCfg.ServerName = display
	initPath := filepath.Join(m.dataDir, "server", "pc_init_world.json")
	b, _ := json.MarshalIndent(initCfg, "", "  ")
	_ = os.WriteFile(initPath, b, 0644)

	out, err := exec.Command(m.exePath, "init-world", "--config", initPath).CombinedOutput()
	if err != nil {
		return WorldEntry{}, fmt.Errorf("init-world falhou: %v (%s)", err, string(out))
	}

	if wasMainOnline {
		_ = m.StartMain()
	}

	return m.describeWorld(targetDir, folder, true), nil
}

func (m *Manager) ListWorlds() []WorldEntry {
	m.mu.Lock()
	active := m.settings.ActiveWorldFolder
	m.mu.Unlock()

	var list []WorldEntry
	defDir := filepath.Join(m.dataDir, "world")
	list = append(list, m.describeWorld(defDir, "world", active == "world"))
	if entries, err := os.ReadDir(filepath.Join(m.dataDir, "worlds")); err == nil {
		for _, e := range entries {
			if e.IsDir() {
				list = append(list, m.describeWorld(filepath.Join(m.dataDir, "worlds", e.Name()), e.Name(), active == e.Name()))
			}
		}
	}
	sort.Slice(list, func(i, j int) bool {
		if list[i].IsActive != list[j].IsActive {
			return list[i].IsActive
		}
		return list[i].LastModified > list[j].LastModified
	})
	return list
}

func (m *Manager) describeWorld(dir, folder string, active bool) WorldEntry {
	display := folder
	if b, err := os.ReadFile(filepath.Join(dir, "levelname.txt")); err == nil {
		if s := strings.TrimSpace(string(b)); s != "" {
			display = s
		}
	}
	var size int64
	_ = filepath.WalkDir(dir, func(_ string, d os.DirEntry, err error) error {
		if err == nil && !d.IsDir() {
			if info, ierr := d.Info(); ierr == nil {
				size += info.Size()
			}
		}
		return nil
	})
	_, lerr := os.Stat(filepath.Join(dir, "level.dat"))
	mod := int64(0)
	if info, err := os.Stat(dir); err == nil {
		mod = info.ModTime().UnixMilli()
	}
	return WorldEntry{
		FolderName:   folder,
		DisplayName:  display,
		SizeBytes:    size,
		IsActive:     active,
		HasLevelDat:  lerr == nil,
		LastModified: mod,
	}
}

func sanitizeFolder(raw string) string {
	re := regexp.MustCompile(`[^a-z0-9_-]`)
	s := strings.Trim(re.ReplaceAllString(strings.ToLower(raw), "_"), "_")
	if s == "" || s == "world" {
		return fmt.Sprintf("mundo_%d", time.Now().Unix()%10000)
	}
	return s
}

func versionProtocolAndString(sel string) (int, string) {
	for _, v := range bedrocknet.CatalogVersions() {
		if v.ID == sel {
			return v.ProtocolID, v.AdvertisedVer
		}
	}
	return 0, ""
}

func preferredLanIP() string {
	for _, ip := range listLanIPs() {
		return ip
	}
	return "127.0.0.1"
}

func listLanIPs() []string {
	var ips []string
	ifaces, err := net.Interfaces()
	if err != nil {
		return ips
	}
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, err := ifc.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok {
				if v4 := ipn.IP.To4(); v4 != nil && !v4.IsLoopback() && !v4.IsLinkLocalUnicast() {
					ips = append(ips, v4.String())
				}
			}
		}
	}
	return ips
}

func listVpnIPs() []string {
	var ips []string
	ifaces, err := net.Interfaces()
	if err != nil {
		return ips
	}
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, err := ifc.Addrs()
		if err != nil {
			continue
		}
		lowerName := strings.ToLower(ifc.Name)
		isVpnName := strings.Contains(lowerName, "tailscale") ||
			strings.Contains(lowerName, "zt") ||
			strings.Contains(lowerName, "zerotier") ||
			strings.Contains(lowerName, "radmin") ||
			strings.Contains(lowerName, "hamachi") ||
			strings.Contains(lowerName, "wg")
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok {
				if v4 := ipn.IP.To4(); v4 != nil && !v4.IsLoopback() {
					if isVpnName || isVPNInterfaceIP(v4) {
						ips = append(ips, v4.String())
					}
				}
			}
		}
	}
	return ips
}

func waitHTTP(url, token string, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	client := &http.Client{Timeout: 600 * time.Millisecond}
	for time.Now().Before(deadline) {
		req, _ := http.NewRequest(http.MethodGet, url, nil)
		req.Header.Set(ipc.TokenHeader, token)
		resp, err := client.Do(req)
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode >= 200 && resp.StatusCode < 300 {
				return true
			}
		}
		time.Sleep(120 * time.Millisecond)
	}
	return false
}

// ProbeRakNet sends a real RakNet Unconnected Ping (0x01) and parses the Unconnected Pong (0x1c).
func ProbeRakNet(host string, port int, timeout time.Duration) (string, int64, error) {
	addr, err := net.ResolveUDPAddr("udp", net.JoinHostPort(host, strconv.Itoa(port)))
	if err != nil {
		return "", 0, err
	}
	conn, err := net.DialUDP("udp", nil, addr)
	if err != nil {
		return "", 0, err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(timeout))

	magic := []byte{0x00, 0xff, 0xff, 0x00, 0xfe, 0xfe, 0xfe, 0xfe, 0xfd, 0xfd, 0xfd, 0xfd, 0x12, 0x34, 0x56, 0x78}
	pkt := make([]byte, 1+8+16+8)
	pkt[0] = 0x01
	binary.BigEndian.PutUint64(pkt[1:9], uint64(time.Now().UnixMilli()))
	copy(pkt[9:25], magic)
	binary.BigEndian.PutUint64(pkt[25:33], 0x1988776655443322)

	t0 := time.Now()
	if _, err := conn.Write(pkt); err != nil {
		return "", 0, err
	}
	buf := make([]byte, 2048)
	n, err := conn.Read(buf)
	if err != nil {
		return "", 0, err
	}
	lat := time.Since(t0).Milliseconds()
	if n < 35 || buf[0] != 0x1c {
		return "", lat, fmt.Errorf("resposta inesperada (%d bytes)", n)
	}
	slen := int(binary.BigEndian.Uint16(buf[33:35]))
	if 35+slen > n {
		slen = n - 35
	}
	return string(buf[35 : 35+slen]), lat, nil
}

// ProbeNetherNet queries GET http://host:port/v1/join to verify Bedrock 1.26+ NetherNet signaling.
func ProbeNetherNet(host string, port int, timeout time.Duration) (string, int64, error) {
	urlStr := fmt.Sprintf("http://%s/v1/join", net.JoinHostPort(host, strconv.Itoa(port)))
	client := &http.Client{Timeout: timeout}
	t0 := time.Now()
	resp, err := client.Get(urlStr)
	if err != nil {
		return "", 0, err
	}
	defer resp.Body.Close()
	lat := time.Since(t0).Milliseconds()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 16*1024))
	if err != nil {
		return "", lat, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", lat, fmt.Errorf("HTTP %s", resp.Status)
	}
	return strings.TrimSpace(string(body)), lat, nil
}

// Run starts the PC local Web Control Panel and blocks until SIGINT/SIGTERM or context done.
func Run(ctx context.Context, opts Options) error {
	if opts.DataDir == "" {
		opts.DataDir = "./pc-data"
	}
	if opts.Addr == "" {
		opts.Addr = "127.0.0.1:8088"
	}
	ctx, stop := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	mgr, err := newManager(opts.DataDir)
	if err != nil {
		return err
	}
	defer mgr.StopAll()

	// Internal Auto-Wake HTTP server for Proxy -> Manager
	wakeMux := http.NewServeMux()
	wakeMux.HandleFunc("/api/v1/wake", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, mgr.token) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		mgr.mu.Lock()
		autoWake := mgr.settings.AutoWake
		mgr.mu.Unlock()
		if autoWake {
			go func() { _ = mgr.StartMain() }()
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})
	wakeLn, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", mgr.wakePort))
	if err != nil {
		return err
	}
	wakeSrv := &http.Server{Handler: wakeMux}
	go func() { _ = wakeSrv.Serve(wakeLn) }()
	defer wakeSrv.Close()

	// Web Panel HTTP API & UI
	mux := mgr.routes()
	ln, err := net.Listen("tcp", opts.Addr)
	if err != nil {
		return fmt.Errorf("abrir painel web em %s: %w", opts.Addr, err)
	}
	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() { _ = srv.Serve(ln) }()

	panelURL := "http://" + ln.Addr().String()
	fmt.Printf("\n=======================================================\n")
	fmt.Printf(" MineHost Bedrock - Painel Local no PC ativo!\n")
	fmt.Printf(" Acesse no navegador: %s\n", panelURL)
	fmt.Printf(" Pasta de dados: %s\n", mgr.dataDir)
	fmt.Printf("=======================================================\n\n")

	if opts.OpenBrowser {
		openDesktopPanel(panelURL, opts.AppMode)
	}

	<-ctx.Done()
	shutCtx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	_ = srv.Shutdown(shutCtx)
	cancel()
	return nil
}

func (m *Manager) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = io.WriteString(w, panelHTML)
	})

	mux.HandleFunc("/api/status", func(w http.ResponseWriter, r *http.Request) {
		m.mu.Lock()
		s := m.settings
		hosting := m.hostingActive
		target := m.proxyTarget
		lastErr := m.lastError
		m.mu.Unlock()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"os":             runtime.GOOS,
			"arch":           runtime.GOARCH,
			"hosting_active": hosting,
			"proxy_state":    m.proxyProc.State(),
			"lobby_state":    m.lobbyProc.State(),
			"main_state":     m.mainProc.State(),
			"proxy_target":   target,
			"last_error":     lastErr,
			"lan_ips":        listLanIPs(),
			"vpn_ips":        listVpnIPs(),
			"settings":       s,
			"versions":       bedrocknet.CatalogVersions(),
			"tunnel":         m.tunnelMgr.Snapshot(),
			"logs": map[string][]string{
				"main":   m.mainProc.logs.Snapshot(),
				"lobby":  m.lobbyProc.logs.Snapshot(),
				"proxy":  m.proxyProc.logs.Snapshot(),
				"tunnel": m.tunnelMgr.logs.Snapshot(),
			},
		})
	})

	mux.HandleFunc("/api/settings", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		var next Settings
		if err := json.NewDecoder(r.Body).Decode(&next); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		if next.ExternalPort < 1024 || next.ExternalPort > 65535 {
			next.ExternalPort = 19132
		}
		m.mu.Lock()
		next.SchemaVersion = 3
		next.LobbyPort = m.settings.LobbyPort
		next.MainPort = m.settings.MainPort
		next.ActiveWorldFolder = m.settings.ActiveWorldFolder
		m.settings = next
		_ = m.saveSettingsLocked()
		m.mu.Unlock()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/tunnel/start", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		var body struct {
			SecretKey string `json:"secret_key"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		m.mu.Lock()
		port := m.settings.ExternalPort
		m.mu.Unlock()
		go func() { _ = m.tunnelMgr.Start(port, body.SecretKey) }()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/tunnel/stop", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		m.tunnelMgr.Stop()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	fixFwHandler := func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		m.mu.Lock()
		port := m.settings.ExternalPort
		m.mu.Unlock()
		if runtime.GOOS == "linux" {
			if err := m.fixLinuxFirewall(port); err != nil {
				ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
				return
			}
			ipc.WriteJSON(w, http.StatusOK, map[string]any{
				"ok":      true,
				"message": fmt.Sprintf("Portas TCP/UDP %d, UDP 7551 (LAN) e UDP 29233-29234 liberadas no Firewall do Linux!", port),
			})
			return
		}
		if err := m.fixWindowsFirewall(port); err != nil {
			ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"message": fmt.Sprintf("Portas TCP/UDP %d, UDP 7551 (LAN) e Loopback liberados no Firewall do Windows!", port),
		})
	}
	mux.HandleFunc("/api/system/fix-firewall", fixFwHandler)
	mux.HandleFunc("/api/windows/fix-firewall", fixFwHandler)

	mux.HandleFunc("/api/network/upnp", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		m.mu.Lock()
		port := m.settings.ExternalPort
		m.mu.Unlock()
		res := MapUPnPAndCheckCGNAT(preferredLanIP(), port)
		ipc.WriteJSON(w, http.StatusOK, res)
	})

	mux.HandleFunc("/api/hosting/start", func(w http.ResponseWriter, r *http.Request) {
		if err := m.StartHosting(); err != nil {
			ipc.WriteJSON(w, http.StatusInternalServerError, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/hosting/stop", func(w http.ResponseWriter, r *http.Request) {
		m.StopAll()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/main/start", func(w http.ResponseWriter, r *http.Request) {
		if err := m.StartMain(); err != nil {
			ipc.WriteJSON(w, http.StatusInternalServerError, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/main/stop", func(w http.ResponseWriter, r *http.Request) {
		m.StopMain()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/console", func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Command string `json:"command"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		resp, err := ipc.PostJSON(nil, "http://"+m.mainCtrlAddr+"/command", m.token, body)
		if err != nil {
			ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": false, "output": "Servidor principal desligado."})
			return
		}
		defer resp.Body.Close()
		var out map[string]any
		_ = json.NewDecoder(resp.Body).Decode(&out)
		if msg, ok := out["output"].(string); ok && msg != "" {
			m.mainProc.logs.Add(msg)
		}
		ipc.WriteJSON(w, http.StatusOK, out)
	})

	mux.HandleFunc("/api/ping", func(w http.ResponseWriter, r *http.Request) {
		m.mu.Lock()
		port := m.settings.ExternalPort
		tcpOn := m.settings.EnableTCP
		m.mu.Unlock()
		motd, rakLat, rakErr := ProbeRakNet("127.0.0.1", port, 2*time.Second)
		nnStatus, nnLat, nnErr := "", int64(0), error(nil)
		if tcpOn {
			nnStatus, nnLat, nnErr = ProbeNetherNet("127.0.0.1", port, 2*time.Second)
		}
		errMsg := ""
		if rakErr != nil {
			errMsg = rakErr.Error()
		}
		if tcpOn && nnErr != nil {
			if errMsg != "" {
				errMsg += " | "
			}
			errMsg += "NetherNet: " + nnErr.Error()
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"ok":               rakErr == nil && (!tcpOn || nnErr == nil),
			"raknet_ok":        rakErr == nil,
			"nethernet_ok":     tcpOn && nnErr == nil,
			"nethernet_needed": tcpOn,
			"motd":             motd,
			"nethernet_status": nnStatus,
			"latency_ms":       rakLat,
			"nethernet_ms":     nnLat,
			"error":            errMsg,
		})
	})

	mux.HandleFunc("/api/worlds", func(w http.ResponseWriter, r *http.Request) {
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"worlds": m.ListWorlds()})
	})

	mux.HandleFunc("/api/worlds/create", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		var req struct {
			Name       string `json:"name"`
			Seed       string `json:"seed"`
			WorldType  string `json:"world_type"`
			GameMode   string `json:"gamemode"`
			Difficulty string `json:"difficulty"`
			Structures bool   `json:"generate_structures"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		entry, err := m.CreateWorld(req.Name, req.Seed, req.WorldType, req.GameMode, req.Difficulty, req.Structures)
		if err != nil {
			ipc.WriteJSON(w, http.StatusInternalServerError, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true, "world": entry})
	})

	mux.HandleFunc("/api/worlds/activate", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Folder string `json:"folder"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		m.mu.Lock()
		wasOnline := m.mainProc.State() == "ONLINE" || m.mainProc.State() == "STARTING"
		m.settings.ActiveWorldFolder = req.Folder
		_ = m.saveSettingsLocked()
		m.mu.Unlock()
		if wasOnline {
			m.StopMain()
			_ = m.StartMain()
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/worlds/delete", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Folder string `json:"folder"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		m.mu.Lock()
		active := m.settings.ActiveWorldFolder
		m.mu.Unlock()
		if req.Folder == "world" || req.Folder == active || strings.Contains(req.Folder, "..") {
			ipc.WriteJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "Não é possível excluir o mundo ativo ou padrão."})
			return
		}
		_ = os.RemoveAll(m.resolveWorldDir(req.Folder))
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/api/worlds/export", func(w http.ResponseWriter, r *http.Request) {
		folder := r.URL.Query().Get("folder")
		if folder == "" {
			folder = "world"
		}
		dir := m.resolveWorldDir(folder)
		if _, err := os.Stat(dir); err != nil {
			http.NotFound(w, r)
			return
		}
		var buf bytes.Buffer
		zw := zip.NewWriter(&buf)
		_ = filepath.WalkDir(dir, func(path string, d os.DirEntry, err error) error {
			if err != nil || d.IsDir() {
				return err
			}
			rel, _ := filepath.Rel(dir, path)
			f, err := zw.Create(filepath.ToSlash(rel))
			if err != nil {
				return err
			}
			src, err := os.Open(path)
			if err != nil {
				return err
			}
			defer src.Close()
			_, err = io.Copy(f, src)
			return err
		})
		_ = zw.Close()
		w.Header().Set("Content-Type", "application/zip")
		w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", folder+".mcworld"))
		_, _ = w.Write(buf.Bytes())
	})

	mux.HandleFunc("/api/worlds/import", func(w http.ResponseWriter, r *http.Request) {
		if err := r.ParseMultipartForm(256 << 20); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		file, hdr, err := r.FormFile("file")
		if err != nil {
			http.Error(w, "arquivo ausente", http.StatusBadRequest)
			return
		}
		defer file.Close()
		data, err := io.ReadAll(file)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		base := strings.TrimSuffix(hdr.Filename, filepath.Ext(hdr.Filename))
		folder := sanitizeFolder(base)
		targetDir := m.resolveWorldDir(folder)
		_ = os.RemoveAll(targetDir)
		_ = os.MkdirAll(targetDir, 0755)
		zr, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
		if err != nil {
			http.Error(w, "zip/.mcworld inválido: "+err.Error(), http.StatusBadRequest)
			return
		}
		for _, f := range zr.File {
			cleanRel := filepath.Clean(f.Name)
			if strings.HasPrefix(cleanRel, "..") || filepath.IsAbs(cleanRel) {
				continue
			}
			outPath := filepath.Join(targetDir, cleanRel)
			if f.FileInfo().IsDir() {
				_ = os.MkdirAll(outPath, 0755)
				continue
			}
			_ = os.MkdirAll(filepath.Dir(outPath), 0755)
			rc, err := f.Open()
			if err != nil {
				continue
			}
			dst, err := os.Create(outPath)
			if err == nil {
				_, _ = io.Copy(dst, rc)
				_ = dst.Close()
			}
			_ = rc.Close()
		}
		// Flatten if archive had a single top-level directory containing level.dat or db/
		if items, rerr := os.ReadDir(targetDir); rerr == nil && len(items) == 1 && items[0].IsDir() {
			if _, lerr := os.Stat(filepath.Join(targetDir, "level.dat")); os.IsNotExist(lerr) {
				nested := filepath.Join(targetDir, items[0].Name())
				if sub, serr := os.ReadDir(nested); serr == nil {
					for _, e := range sub {
						_ = os.Rename(filepath.Join(nested, e.Name()), filepath.Join(targetDir, e.Name()))
					}
					_ = os.RemoveAll(nested)
				}
			}
		}
		_ = os.Remove(filepath.Join(targetDir, "db", "LOCK"))
		_ = mcserver.SanitizeLevelDat(targetDir)
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true, "folder": folder})
	})
	return mux
}

func openDesktopPanel(panelURL string, appMode bool) {
	if runtime.GOOS == "linux" {
		if appMode {
			browsers := []string{"google-chrome", "chromium", "chromium-browser", "brave-browser", "microsoft-edge", "vivaldi"}
			for _, b := range browsers {
				if p, err := exec.LookPath(b); err == nil {
					_ = exec.Command(p, "--app="+panelURL, "--class=MineHostBedrock").Start()
					return
				}
			}
		}
		_ = exec.Command("xdg-open", panelURL).Start()
		return
	}
	if runtime.GOOS == "windows" {
		if appMode {
			candidates := []string{
				`C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe`,
				`C:\Program Files\Microsoft\Edge\Application\msedge.exe`,
				`C:\Program Files\Google\Chrome\Application\chrome.exe`,
			}
			for _, p := range candidates {
				if _, err := os.Stat(p); err == nil {
					_ = exec.Command(p, "--app="+panelURL).Start()
					return
				}
			}
		}
		_ = exec.Command("rundll32", "url.dll,FileProtocolHandler", panelURL).Start()
	}
}

func (m *Manager) fixLinuxFirewall(port int) error {
	if runtime.GOOS != "linux" {
		return errors.New("regra de firewall Linux disponível apenas no Linux")
	}
	if port < 1024 || port > 65535 {
		port = 19132
	}
	cmdStr := fmt.Sprintf(
		"if command -v ufw >/dev/null 2>&1; then ufw allow %d/udp; ufw allow %d/tcp; ufw allow 7551/udp; ufw allow 29233:29234/udp; "+
			"elif command -v firewall-cmd >/dev/null 2>&1; then firewall-cmd --add-port=%d/udp --permanent; firewall-cmd --add-port=%d/tcp --permanent; firewall-cmd --add-port=7551/udp --permanent; firewall-cmd --add-port=29233-29234/udp --permanent; firewall-cmd --reload; "+
			"elif command -v iptables >/dev/null 2>&1; then iptables -I INPUT -p udp --dport %d -j ACCEPT; iptables -I INPUT -p tcp --dport %d -j ACCEPT; iptables -I INPUT -p udp --dport 7551 -j ACCEPT; iptables -I INPUT -p udp --dport 29233:29234 -j ACCEPT; "+
			"else exit 127; fi",
		port, port, port, port, port, port,
	)
	if os.Geteuid() == 0 {
		out, err := exec.Command("sh", "-c", cmdStr).CombinedOutput()
		if err != nil {
			return fmt.Errorf("falha ao configurar firewall Linux (%v): %s", err, strings.TrimSpace(string(out)))
		}
		return nil
	}
	if _, err := exec.LookPath("pkexec"); err == nil {
		out, err := exec.Command("pkexec", "sh", "-c", cmdStr).CombinedOutput()
		if err != nil {
			return fmt.Errorf("pkexec/firewall falhou (%v): %s (ou execute ./Liberar-Portas-Firewall-Linux.sh)", err, strings.TrimSpace(string(out)))
		}
		return nil
	}
	return errors.New("pkexec não encontrado. Execute ./Liberar-Portas-Firewall-Linux.sh no terminal com sudo")
}

func (m *Manager) fixWindowsFirewall(port int) error {
	if runtime.GOOS != "windows" {
		return errors.New("regra de firewall automática é apenas para Windows")
	}
	if port < 1024 || port > 65535 {
		port = 19132
	}
	script := strings.Join([]string{
		"@echo off",
		fmt.Sprintf(`netsh advfirewall firewall delete rule name="MineHost Bedrock UDP %d" >nul 2>&1`, port),
		fmt.Sprintf(`netsh advfirewall firewall delete rule name="MineHost Bedrock TCP %d" >nul 2>&1`, port),
		fmt.Sprintf(`netsh advfirewall firewall delete rule name="MineHost Bedrock LAN 7551 UDP" >nul 2>&1`),
		fmt.Sprintf(`netsh advfirewall firewall delete rule name="MineHost Bedrock WebRTC" >nul 2>&1`),
		fmt.Sprintf(`netsh advfirewall firewall add rule name="MineHost Bedrock UDP %d" dir=in action=allow protocol=UDP localport=%d profile=any`, port, port),
		fmt.Sprintf(`netsh advfirewall firewall add rule name="MineHost Bedrock TCP %d" dir=in action=allow protocol=TCP localport=%d profile=any`, port, port),
		`netsh advfirewall firewall add rule name="MineHost Bedrock LAN 7551 UDP" dir=in action=allow protocol=UDP localport=7551 profile=any`,
		`netsh advfirewall firewall add rule name="MineHost Bedrock WebRTC" dir=in action=allow protocol=UDP localport=29233-29234 profile=any`,
		`CheckNetIsolation LoopbackExempt -a -n="Microsoft.MinecraftUWP_8wekyb3d8bbwe" >nul 2>&1`,
	}, "\r\n") + "\r\n"

	tmpBat := filepath.Join(os.TempDir(), "minehost_fix_firewall.bat")
	if err := os.WriteFile(tmpBat, []byte(script), 0700); err != nil {
		return err
	}
	defer os.Remove(tmpBat)

	psCmd := fmt.Sprintf(`$p = Start-Process -FilePath cmd.exe -ArgumentList '/c', '"%s"' -Verb RunAs -PassThru -Wait -WindowStyle Hidden; exit $p.ExitCode`, tmpBat)
	out, err := exec.Command("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", psCmd).CombinedOutput()
	if err != nil {
		return fmt.Errorf("elevação UAC/firewall falhou (%v): %s", err, strings.TrimSpace(string(out)))
	}
	return nil
}
