package lobby

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/df-mc/dragonfly/server"
	"github.com/df-mc/dragonfly/server/block"
	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/item"
	"github.com/df-mc/dragonfly/server/player"
	"github.com/df-mc/dragonfly/server/player/bossbar"
	"github.com/df-mc/dragonfly/server/player/chat"
	"github.com/df-mc/dragonfly/server/player/title"
	"github.com/df-mc/dragonfly/server/session"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/biome"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/google/uuid"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"

	"minehost/bedrock-engine/internal/bedrocknet"
	"minehost/bedrock-engine/internal/identity"
	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/memtune"
	"minehost/bedrock-engine/internal/netdns"
)

// Config defines the runtime configuration for the MineHost Standby Lobby (Server 2).
type Config struct {
	ServerName           string   `json:"server_name"`
	ListenAddr           string   `json:"listen_addr"`
	NetherNetAddr        string   `json:"nethernet_addr,omitempty"`
	NetherNetUDPPort     int      `json:"nethernet_udp_port,omitempty"`
	DiscoveryAddr        string   `json:"discovery_addr,omitempty"`
	IdentityKeyPath      string   `json:"identity_key_path,omitempty"`
	ControlAddr          string   `json:"control_addr"`
	IPCToken             string   `json:"ipc_token"`
	XboxAuth             bool     `json:"xbox_auth"`
	MaxPlayers           int      `json:"max_players"`
	FallbackTransferHost string   `json:"fallback_transfer_host"`
	FallbackTransferPort int      `json:"fallback_transfer_port"`
	WelcomeTitle         string   `json:"welcome_title"`
	WelcomeSubtitle      string   `json:"welcome_subtitle"`
	InitialBossBarText   string   `json:"initial_bossbar_text"`
	ShowBossBar          bool     `json:"show_bossbar"`
	WaitingMessages      []string `json:"waiting_messages"`
	MaxRamMB             int      `json:"max_ram_mb"`
	MinecraftVersion     string   `json:"minecraft_version,omitempty"`
}

type progressPayload struct {
	Phase       string  `json:"phase"`
	Percent     float64 `json:"percent"`
	ChatMessage string  `json:"chat_message"`
	Title       string  `json:"title"`
	Subtitle    string  `json:"subtitle"`
	ActionBar   string  `json:"action_bar"`
}

type transferAllRequest struct {
	FallbackHost string `json:"fallback_host,omitempty"`
	FallbackPort int    `json:"fallback_port,omitempty"`
	PublicHost   string `json:"public_host,omitempty"`
	PublicPort   int    `json:"public_port,omitempty"`
	Message      string `json:"message,omitempty"`
}

type trackedConn struct {
	conn          session.Conn
	serverAddress string
	displayName   string
	isLoopback    bool
}

type trackingListener struct {
	inner   server.Listener
	mu      *sync.RWMutex
	conns   map[uuid.UUID]trackedConn
}

func (l *trackingListener) Accept() (session.Conn, error) {
	conn, err := l.inner.Accept()
	if err != nil {
		return nil, err
	}
	id, parseErr := uuid.Parse(conn.IdentityData().Identity)
	if parseErr == nil {
		loop := false
		if ra := conn.RemoteAddr(); ra != nil {
			h, _, splitErr := net.SplitHostPort(ra.String())
			if splitErr != nil {
				h = ra.String()
			}
			if ip := net.ParseIP(strings.Trim(h, "[]")); ip != nil && ip.IsLoopback() {
				loop = true
			}
		}
		l.mu.Lock()
		l.conns[id] = trackedConn{
			conn:          conn,
			serverAddress: conn.ClientData().ServerAddress,
			displayName:   conn.IdentityData().DisplayName,
			isLoopback:    loop,
		}
		l.mu.Unlock()
	}
	return conn, nil
}

func (l *trackingListener) Disconnect(conn session.Conn, reason string) error {
	if id, err := uuid.Parse(conn.IdentityData().Identity); err == nil {
		l.mu.Lock()
		delete(l.conns, id)
		l.mu.Unlock()
	}
	return l.inner.Disconnect(conn, reason)
}

func (l *trackingListener) Close() error {
	return l.inner.Close()
}

type lobbyPlayerHandler struct {
	player.NopHandler
	p     *player.Player
	mu    *sync.RWMutex
	conns map[uuid.UUID]trackedConn
}

func (h lobbyPlayerHandler) HandleHurt(ctx *player.Context, _ *float64, _ bool, _ *time.Duration, _ world.DamageSource) {
	ctx.Cancel()
}
func (h lobbyPlayerHandler) HandleFoodLoss(ctx *player.Context, _ int, _ *int) { ctx.Cancel() }
func (h lobbyPlayerHandler) HandleBlockBreak(ctx *player.Context, _ cube.Pos, _ *[]item.Stack, _ *int) {
	ctx.Cancel()
}
func (h lobbyPlayerHandler) HandleBlockPlace(ctx *player.Context, _ cube.Pos, _ world.Block) {
	ctx.Cancel()
}
func (h lobbyPlayerHandler) HandleAttackEntity(ctx *player.Context, _ world.Entity, _, _ *float64, _ *bool) {
	ctx.Cancel()
}
func (h lobbyPlayerHandler) HandleQuit(p *player.Player) {
	h.mu.Lock()
	delete(h.conns, p.UUID())
	h.mu.Unlock()
	fmt.Printf("[MINEHOST_LOBBY_LEAVE] player=%s\n", p.Name())
}

// lobbyIslandGenerator builds a compact 11x11 floating waiting island with invisible barriers.
type lobbyIslandGenerator struct {
	biomeID    uint32
	quartzID   uint32
	lanternID  uint32
	glassID    uint32
	barrierID  uint32
}

func newLobbyIslandGenerator() lobbyIslandGenerator {
	br := world.DefaultBlockRegistry
	return lobbyIslandGenerator{
		biomeID:   uint32(biome.Plains{}.EncodeBiome()),
		quartzID:  br.BlockRuntimeID(block.Quartz{Smooth: true}),
		lanternID: br.BlockRuntimeID(block.SeaLantern{}),
		glassID:   br.BlockRuntimeID(block.Glass{}),
		barrierID: br.BlockRuntimeID(block.Barrier{}),
	}
}

func (g lobbyIslandGenerator) GenerateChunk(pos world.ChunkPos, c *chunk.Chunk) {
	for x := uint8(0); x < 16; x++ {
		for z := uint8(0); z < 16; z++ {
			for y := int16(c.Range().Min()); y <= int16(c.Range().Max()); y++ {
				c.SetBiome(x, y, z, g.biomeID)
			}
		}
	}
	// Only build platform inside chunk (0,0) and adjacent edge chunks (-1..0) centered at (0,64,0)
	if pos[0] < -1 || pos[0] > 0 || pos[1] < -1 || pos[1] > 0 {
		return
	}
	for lx := uint8(0); lx < 16; lx++ {
		wx := int(pos[0])*16 + int(lx)
		for lz := uint8(0); lz < 16; lz++ {
			wz := int(pos[1])*16 + int(lz)
			absX := wx
			if absX < 0 {
				absX = -absX
			}
			absZ := wz
			if absZ < 0 {
				absZ = -absZ
			}
			if absX <= 5 && absZ <= 5 {
				id := g.quartzID
				if absX <= 1 && absZ <= 1 {
					id = g.lanternID
				} else if absX == 5 || absZ == 5 {
					id = g.glassID
				}
				c.SetBlock(lx, 64, lz, 0, id)
				if absX == 5 || absZ == 5 {
					for by := int16(65); by <= 68; by++ {
						c.SetBlock(lx, by, lz, 0, g.barrierID)
					}
				}
			}
		}
	}
}

func (g lobbyIslandGenerator) DefaultSpawn(_ world.Dimension) cube.Pos {
	return cube.Pos{0, 66, 0}
}

// Run starts the Bedrock Waiting Lobby until SIGINT/SIGTERM or context cancellation.
func Run(ctx context.Context, cfgPath string) error {
	raw, err := os.ReadFile(cfgPath)
	if err != nil {
		return fmt.Errorf("read lobby config: %w", err)
	}
	var cfg Config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return fmt.Errorf("decode lobby config: %w", err)
	}
	if cfg.ListenAddr == "" {
		cfg.ListenAddr = "127.0.0.1:19133"
	}
	if cfg.ControlAddr == "" {
		cfg.ControlAddr = "127.0.0.1:28992"
	}
	if cfg.ServerName == "" {
		cfg.ServerName = "§eMineHost Lobby §7(Aguardando Servidor)"
	}
	if cfg.WelcomeTitle == "" {
		cfg.WelcomeTitle = "§aBem-vindo ao servidor!"
	}
	if cfg.WelcomeSubtitle == "" {
		cfg.WelcomeSubtitle = "§eIniciando o mundo principal..."
	}
	if cfg.InitialBossBarText == "" {
		cfg.InitialBossBarText = "§ePreparando o servidor principal..."
	}
	if cfg.MaxPlayers <= 0 {
		cfg.MaxPlayers = 16
	}
	if cfg.MaxRamMB <= 0 {
		cfg.MaxRamMB = 96
	}
	world.DefaultBlockRegistry.Finalize()
	acceptedProtos, _, _, ramFloorMB, perr := bedrocknet.ResolveProtocols(cfg.MinecraftVersion, world.DefaultBlockRegistry)
	if perr != nil {
		return perr
	}
	if ramFloorMB > cfg.MaxRamMB {
		cfg.MaxRamMB = ramFloorMB
	}
	memtune.ApplyFromEnv(cfg.MaxRamMB)

	ctx, stop := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	memtune.WatchParent(ctx, "lobby", cancel)

	logger := ipc.NewConsoleLogger()
	httpClient := netdns.NewHTTPClient()

	var mu sync.RWMutex
	conns := make(map[uuid.UUID]trackedConn)

	lc := minecraft.ListenConfig{
		MaximumPlayers:         cfg.MaxPlayers,
		AuthenticationDisabled: !cfg.XboxAuth,
		HTTPClient:             httpClient,
		AcceptedProtocols:      acceptedProtos,
		StatusProvider:         minecraft.NewStatusProvider(cfg.ServerName, "MineHost Lobby"),
		ListenerGroup:          new(minecraft.ListenerGroup),
	}
	var listeners []server.Listener
	rak, err := bedrocknet.ListenRakNet(lc, cfg.ListenAddr)
	if err != nil {
		if cfg.XboxAuth {
			return fmt.Errorf("falha ao ativar Xbox Live Auth no Lobby (%v). Verifique a internet ou desative 'Exigir Conta Xbox Live'", err)
		}
		return fmt.Errorf("falha ao abrir porta UDP do Lobby %s: %w", cfg.ListenAddr, err)
	}
	listeners = append(listeners, &trackingListener{inner: rak, mu: &mu, conns: conns})
	if strings.TrimSpace(cfg.NetherNetAddr) != "" || strings.TrimSpace(cfg.DiscoveryAddr) != "" {
		key, kerr := identity.LoadOrCreateP384(cfg.IdentityKeyPath)
		if kerr != nil {
			_ = rak.Close()
			return fmt.Errorf("chave de identidade NetherNet: %w", kerr)
		}
		if strings.TrimSpace(cfg.NetherNetAddr) != "" {
			udpPort := uint16(0)
			if cfg.NetherNetUDPPort > 0 && cfg.NetherNetUDPPort <= 65535 {
				udpPort = uint16(cfg.NetherNetUDPPort)
			}
			nn, nerr := bedrocknet.ListenNetherNet(lc, cfg.NetherNetAddr, udpPort, key, logger)
			if nerr != nil {
				_ = rak.Close()
				return nerr
			}
			listeners = append(listeners, &trackingListener{inner: nn, mu: &mu, conns: conns})
		}
		if strings.TrimSpace(cfg.DiscoveryAddr) != "" {
			disc, derr := bedrocknet.ListenNetherNetDiscovery(lc, cfg.DiscoveryAddr, key, logger)
			if derr != nil {
				logger.Warn("descoberta LAN NetherNet desativada neste inicio", "err", derr)
			} else {
				listeners = append(listeners, &trackingListener{inner: disc, mu: &mu, conns: conns})
			}
		}
	}

	conf := server.Config{
		Log:                     logger,
		Name:                    cfg.ServerName,
		AuthDisabled:            !cfg.XboxAuth,
		MaxPlayers:              cfg.MaxPlayers,
		MaxChunkRadius:          4,
		ReadOnlyWorld:           true,
		SaveInterval:            -1,
		DisableResourceBuilding: true,
		Generator:               func(_ world.Dimension) world.Generator { return newLobbyIslandGenerator() },
		ShutdownMessage:         chat.Translation{},
	}
	for _, l := range listeners {
		bound := l
		conf.Listeners = append(conf.Listeners, func(server.Config) (server.Listener, error) { return bound, nil })
	}

	srv := conf.New()
	srv.Listen()
	srv.World().StopTime()
	srv.World().SetTime(6000)

	var lastProgressMu sync.RWMutex
	lastProgress := progressPayload{
		Phase:   "STANDBY",
		Percent: 10,
		Title:   cfg.WelcomeTitle,
		Subtitle: cfg.WelcomeSubtitle,
	}

	ctrlSrv, err := startControlServer(cfg, srv, &mu, conns, &lastProgressMu, &lastProgress)
	if err != nil {
		_ = srv.Close()
		return fmt.Errorf("lobby control server: %w", err)
	}

	fmt.Printf("[MINEHOST_LOBBY_READY] addr=%s control=%s\n", cfg.ListenAddr, cfg.ControlAddr)

	memtune.StartMetricsReporter(ctx, "lobby", 3*time.Second, func() (int, int, string) {
		return srv.PlayerCount(), srv.MaxPlayerCount(), "lobby"
	})

	go func() {
		<-ctx.Done()
		shutCtx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = ctrlSrv.Shutdown(shutCtx)
		cancel()
		_ = srv.Close()
	}()

	for p := range srv.Accept() {
		p.SetGameMode(world.GameModeAdventure)
		p.Handle(lobbyPlayerHandler{p: p, mu: &mu, conns: conns})
		p.SendTitle(title.New(cfg.WelcomeTitle).WithSubtitle(cfg.WelcomeSubtitle).WithDuration(3 * time.Second))
		if cfg.ShowBossBar {
			lastProgressMu.RLock()
			pct := lastProgress.Percent
			lastProgressMu.RUnlock()
			p.SendBossBar(bossbar.New(cfg.InitialBossBarText).WithHealthPercentage(clamp01(pct / 100.0)).WithColour(bossbar.Green()))
		}
		for _, msg := range cfg.WaitingMessages {
			if strings.TrimSpace(msg) != "" {
				p.Message(msg)
			}
		}
		fmt.Printf("[MINEHOST_LOBBY_JOIN] player=%s\n", p.Name())
	}
	return nil
}

func startControlServer(
	cfg Config,
	srv *server.Server,
	mu *sync.RWMutex,
	conns map[uuid.UUID]trackedConn,
	lpMu *sync.RWMutex,
	lastProgress *progressPayload,
) (*http.Server, error) {
	mux := http.NewServeMux()
	mux.HandleFunc("/progress", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var req progressPayload
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "invalid json", http.StatusBadRequest)
			return
		}
		lpMu.Lock()
		*lastProgress = req
		lpMu.Unlock()

		for p := range srv.Players(nil) {
			if strings.TrimSpace(req.ChatMessage) != "" {
				p.Message(req.ChatMessage)
			}
			if strings.TrimSpace(req.Title) != "" || strings.TrimSpace(req.Subtitle) != "" {
				p.SendTitle(title.New(req.Title).WithSubtitle(req.Subtitle).WithDuration(2 * time.Second))
			}
			if strings.TrimSpace(req.ActionBar) != "" {
				p.SendTip(req.ActionBar)
			}
			if cfg.ShowBossBar {
				label := req.ActionBar
				if label == "" {
					label = req.ChatMessage
				}
				if label == "" {
					label = cfg.InitialBossBarText
				}
				p.SendBossBar(bossbar.New(label).WithHealthPercentage(clamp01(req.Percent / 100.0)).WithColour(bossbar.Green()))
			}
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true, "players": srv.PlayerCount()})
	})

	mux.HandleFunc("/transfer-all", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var req transferAllRequest
		_ = json.NewDecoder(r.Body).Decode(&req)
		fbHost := firstNonEmpty(req.FallbackHost, cfg.FallbackTransferHost, "127.0.0.1")
		fbPort := req.FallbackPort
		if fbPort <= 0 {
			fbPort = cfg.FallbackTransferPort
		}
		if fbPort <= 0 {
			fbPort = 19132
		}

		transferred := 0
		for p := range srv.Players(nil) {
			if strings.TrimSpace(req.Message) != "" {
				p.Message(req.Message)
			}
			mu.RLock()
			tc, ok := conns[p.UUID()]
			mu.RUnlock()

			effFbHost, effFbPort := fbHost, fbPort
			if ok && tc.isLoopback && strings.TrimSpace(req.PublicHost) != "" && req.PublicPort > 0 && req.PublicPort <= 65535 {
				effFbHost = strings.TrimSpace(req.PublicHost)
				effFbPort = req.PublicPort
			}
			host, port := ResolveTransferTarget(tc.serverAddress, effFbHost, effFbPort)
			if ok && tc.conn != nil {
				if err := tc.conn.WritePacket(&packet.Transfer{
					Address: host,
					Port:    uint16(port),
				}); err == nil {
					transferred++
					fmt.Printf("[MINEHOST_LOBBY_TRANSFER] player=%s target=%s:%d\n", p.Name(), host, port)
					continue
				}
			}
			if err := p.Transfer(net.JoinHostPort(host, strconv.Itoa(port))); err == nil {
				transferred++
			}
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true, "transferred": transferred})
	})

	mux.HandleFunc("/players", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var names []string
		for p := range srv.Players(nil) {
			names = append(names, p.Name())
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"count": len(names), "players": names})
	})

	ln, err := ipc.ListenTCPWithRetry("tcp", cfg.ControlAddr, 2500*time.Millisecond)
	if err != nil {
		return nil, err
	}
	httpSrv := &http.Server{Handler: mux, ReadHeaderTimeout: 3 * time.Second}
	go func() {
		if err := httpSrv.Serve(ln); err != nil && !errors.Is(err, http.ErrServerClosed) && !errors.Is(err, io.EOF) {
			fmt.Printf("[MINEHOST_LOBBY_ERR] control http: %v\n", err)
		}
	}()
	return httpSrv, nil
}

// ResolveTransferTarget cleans dialed addresses (including NetherNet HTTP URLs) to extract transfer host and port.
// Numeric NetherNet Network IDs (from UDP 7551 LAN Discovery) or non-routable hostnames fall back to fallbackHost:fallbackPort.
func ResolveTransferTarget(dialed string, fallbackHost string, fallbackPort int) (string, int) {
	dialed = strings.TrimSpace(dialed)
	lower := strings.ToLower(dialed)
	if strings.HasPrefix(lower, "https://") {
		dialed = dialed[len("https://"):]
	} else if strings.HasPrefix(lower, "http://") {
		dialed = dialed[len("http://"):]
	}
	if slashIdx := strings.IndexByte(dialed, '/'); slashIdx >= 0 {
		dialed = dialed[:slashIdx]
	}
	dialed = strings.TrimSpace(dialed)
	if dialed == "" {
		return fallbackHost, fallbackPort
	}
	if host, portStr, err := net.SplitHostPort(dialed); err == nil {
		p, perr := strconv.Atoi(portStr)
		if isTransferableHost(host) && perr == nil && p > 0 && p <= 65535 {
			return host, p
		}
		return fallbackHost, fallbackPort
	}
	if !strings.Contains(dialed, ":") && isTransferableHost(dialed) {
		return dialed, fallbackPort
	}
	return fallbackHost, fallbackPort
}

func isTransferableHost(host string) bool {
	h := strings.TrimSpace(strings.Trim(host, "[]"))
	if h == "" {
		return false
	}
	if strings.EqualFold(h, "localhost") {
		return true
	}
	if net.ParseIP(h) != nil {
		return true
	}
	// Reject pure numeric strings (e.g. NetherNet discovery NetworkIDs like "847291048291").
	allDigits := true
	for _, r := range h {
		if r < '0' || r > '9' {
			allDigits = false
			break
		}
	}
	if allDigits {
		return false
	}
	return strings.Contains(h, ".")
}

func clamp01(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 1 {
		return 1
	}
	return v
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}
