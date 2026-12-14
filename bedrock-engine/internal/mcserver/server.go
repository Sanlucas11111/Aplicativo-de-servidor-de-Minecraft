package mcserver

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/df-mc/dragonfly/server"
	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/item"
	"github.com/df-mc/dragonfly/server/player"
	"github.com/df-mc/dragonfly/server/player/chat"
	"github.com/df-mc/dragonfly/server/player/playerdb"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/mcdb"
	"github.com/go-gl/mathgl/mgl64"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/resource"

	"minehost/bedrock-engine/internal/bedrocknet"
	"minehost/bedrock-engine/internal/identity"
	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/memtune"
	"minehost/bedrock-engine/internal/mcserver/admin"
	"minehost/bedrock-engine/internal/mcserver/plugins"
	"minehost/bedrock-engine/internal/mcserver/worldgen"
	"minehost/bedrock-engine/internal/netdns"
)

// Gamerules holds configurable world rules applied dynamically at runtime.
type Gamerules struct {
	PvP                 bool `json:"pvp"`
	KeepInventory       bool `json:"keep_inventory"`
	DoDaylightCycle     bool `json:"do_daylight_cycle"`
	DoWeatherCycle      bool `json:"do_weather_cycle"`
	MobGriefing         bool `json:"mob_griefing"`
	NaturalRegeneration bool `json:"natural_regeneration"`
	ShowCoordinates     bool `json:"show_coordinates"`
}

// Config defines the runtime configuration for the Main Bedrock Server (Server 1).
type Config struct {
	ServerName         string    `json:"server_name"`
	ListenAddr         string    `json:"listen_addr"`
	NetherNetAddr      string    `json:"nethernet_addr,omitempty"`
	NetherNetUDPPort   int       `json:"nethernet_udp_port,omitempty"`
	DiscoveryAddr      string    `json:"discovery_addr,omitempty"`
	IdentityKeyPath    string    `json:"identity_key_path,omitempty"`
	ControlAddr        string    `json:"control_addr"`
	IPCToken           string    `json:"ipc_token"`
	WorldDir           string    `json:"world_dir"`
	PlayersDir         string    `json:"players_dir"`
	ConfigDir          string    `json:"config_dir"`
	PluginsDir         string    `json:"plugins_dir"`
	AddonsDir          string    `json:"addons_dir"`
	MaxPlayers         int       `json:"max_players"`
	ChunkRadius        int       `json:"chunk_radius"`
	XboxAuth           bool      `json:"xbox_auth"`
	WhitelistEnabled   bool      `json:"whitelist_enabled"`
	GameMode           string    `json:"gamemode"`
	Difficulty         string    `json:"difficulty"`
	WorldType          string    `json:"world_type"`
	Seed               string    `json:"seed"`
	GenerateStructures bool      `json:"generate_structures"`
	ResourcesRequired  bool      `json:"resources_required"`
	Gamerules          Gamerules `json:"gamerules"`
	MaxRamMB           int       `json:"max_ram_mb"`
	MinecraftVersion   string    `json:"minecraft_version,omitempty"`
	ImportedChunkMode  string    `json:"imported_chunk_mode,omitempty"`
}

type mainPlayerHandler struct {
	player.NopHandler
	p       *player.Player
	srv     *server.Server
	store   *admin.Store
	friends *plugins.FriendsManager
	rulesMu *sync.RWMutex
	rules   *Gamerules
	spawn   cube.Pos
}

func (h mainPlayerHandler) HandleChat(ctx *player.Context, message *string) {
	if h.friends.HandleChatCommand(h.srv, h.p, *message) {
		ctx.Cancel()
	}
}

func (h mainPlayerHandler) HandleDeath(p *player.Player, _ world.DamageSource, keepInv *bool) {
	h.rulesMu.RLock()
	ki := h.rules.KeepInventory
	h.rulesMu.RUnlock()
	if ki {
		*keepInv = true
	}
}

func (h mainPlayerHandler) HandleAttackEntity(ctx *player.Context, e world.Entity, _, _ *float64, _ *bool) {
	if _, isPlayer := e.(*player.Player); isPlayer {
		h.rulesMu.RLock()
		pvp := h.rules.PvP
		h.rulesMu.RUnlock()
		if !pvp {
			ctx.Cancel()
		}
	}
}

func (h mainPlayerHandler) HandleHeal(ctx *player.Context, _ *float64, src world.HealingSource) {
	h.rulesMu.RLock()
	nat := h.rules.NaturalRegeneration
	h.rulesMu.RUnlock()
	if !nat {
		// Cancel only natural regeneration if disabled; potions/golden apples still work via other sources
		if fmt.Sprintf("%T", src) == "entity.NaturalHealingSource" {
			ctx.Cancel()
		}
	}
}

func (h mainPlayerHandler) HandleBlockBreak(ctx *player.Context, pos cube.Pos, _ *[]item.Stack, _ *int) {
	p := h.p
	if h.friends.Settings.SpawnProtection && !h.store.IsOp(p.Name()) {
		dx := pos.X() - h.spawn.X()
		dz := pos.Z() - h.spawn.Z()
		if dx < 0 {
			dx = -dx
		}
		if dz < 0 {
			dz = -dz
		}
		rad := h.friends.Settings.SpawnProtectRad
		if rad <= 0 {
			rad = 12
		}
		if dx <= rad && dz <= rad {
			ctx.Cancel()
			p.Message("§cÁrea de spawn protegida!")
		}
	}
}

func (h mainPlayerHandler) HandleBlockPlace(ctx *player.Context, pos cube.Pos, _ world.Block) {
	p := h.p
	if h.friends.Settings.SpawnProtection && !h.store.IsOp(p.Name()) {
		dx := pos.X() - h.spawn.X()
		dz := pos.Z() - h.spawn.Z()
		if dx < 0 {
			dx = -dx
		}
		if dz < 0 {
			dz = -dz
		}
		rad := h.friends.Settings.SpawnProtectRad
		if rad <= 0 {
			rad = 12
		}
		if dx <= rad && dz <= rad {
			ctx.Cancel()
			p.Message("§cÁrea de spawn protegida!")
		}
	}
}

func (h mainPlayerHandler) HandleQuit(p *player.Player) {
	fmt.Printf("[MINEHOST_PLAYER_QUIT] player=%s\n", p.Name())
}

// Run starts the Main Bedrock Server until stop command, SIGINT/SIGTERM, or context cancellation.
func Run(ctx context.Context, cfgPath string) error {
	raw, err := os.ReadFile(cfgPath)
	if err != nil {
		return fmt.Errorf("read server config: %w", err)
	}
	var cfg Config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return fmt.Errorf("decode server config: %w", err)
	}
	applyDefaults(&cfg)

	fmt.Println("[MINEHOST_PHASE] 15 PREPARING_ENV")
	_ = os.MkdirAll(cfg.WorldDir, 0755)
	playersDir := cfg.PlayersDir
	if strings.TrimSpace(playersDir) != "" {
		playersDir = filepath.Join(playersDir, "world_"+sanitizeWorldKey(filepath.Base(cfg.WorldDir)))
		_ = os.MkdirAll(playersDir, 0755)
	}
	_ = os.MkdirAll(cfg.ConfigDir, 0755)
	_ = os.MkdirAll(cfg.PluginsDir, 0755)
	_ = os.MkdirAll(filepath.Join(cfg.AddonsDir, "resource_packs"), 0755)

	logger := ipc.NewConsoleLogger()
	httpClient := netdns.NewHTTPClient()

	world.DefaultBlockRegistry.Finalize()
	acceptedProtos, _, _, ramFloorMB, perr := bedrocknet.ResolveProtocols(cfg.MinecraftVersion, world.DefaultBlockRegistry)
	if perr != nil {
		return perr
	}
	if ramFloorMB > cfg.MaxRamMB {
		cfg.MaxRamMB = ramFloorMB
	}
	memtune.ApplyFromEnv(cfg.MaxRamMB)

	ctx, stopSig := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stopSig()

	fmt.Println("[MINEHOST_PHASE] 45 LOADING_WORLD")
	if _, err := os.Stat(filepath.Join(cfg.WorldDir, "levelname.txt")); os.IsNotExist(err) {
		_ = os.WriteFile(filepath.Join(cfg.WorldDir, "levelname.txt"), []byte(cfg.ServerName), 0644)
	}
	if serr := SanitizeLevelDat(cfg.WorldDir); serr != nil {
		logger.Warn("aviso ao sanitizar level.dat", "err", serr)
	}
	meta := ReadWorldMeta(cfg.WorldDir)
	scanStats, rerr := RepairImportedWorldChunks(cfg.WorldDir, world.DefaultBlockRegistry, logger)
	if rerr != nil {
		logger.Warn("aviso ao verificar chunks do mundo", "err", rerr)
	}
	fmt.Printf("[MINEHOST_WORLD_INFO] imported=%v chunks=%d repaired_subs=%d repaired_biomes=%d cleaned_borders=%d generator=%d spawn=%d,%d,%d\n",
		meta.IsImported, scanStats.TotalChunks, scanStats.RepairedSubChunks, scanStats.RepairedBiomes,
		scanStats.CleanedBorderStubs, meta.Generator, meta.SpawnPos.X(), meta.SpawnPos.Y(), meta.SpawnPos.Z())

	mcdbProv, err := mcdb.Config{Log: logger}.Open(cfg.WorldDir)
	if err != nil {
		return fmt.Errorf("abrir mundo em %s: %w", cfg.WorldDir, err)
	}
	worldProv := NewResilientProvider(mcdbProv, logger)
	playerProv, err := playerdb.NewProvider(playersDir)
	if err != nil {
		_ = worldProv.Close()
		return fmt.Errorf("abrir dados dos jogadores: %w", err)
	}
	seedInt := worldgen.ParseSeed(cfg.Seed)
	if meta.IsImported && meta.HasSeed {
		seedInt = meta.RandomSeed
	}
	genType := cfg.WorldType
	if meta.IsImported {
		mode := strings.ToLower(strings.TrimSpace(cfg.ImportedChunkMode))
		switch mode {
		case "void", "flat", "natural":
			genType = mode
		default:
			if meta.Generator == 2 {
				genType = "flat"
			} else {
				genType = "natural"
			}
		}
	}
	var spawnPtr *cube.Pos
	if meta.IsImported && meta.HasSpawn {
		sp := meta.SpawnPos
		spawnPtr = &sp
	}
	gen := worldgen.NewForWorld(seedInt, genType, cfg.GenerateStructures, meta.IsImported, meta.FlatWorldLayers, spawnPtr)

	fmt.Println("[MINEHOST_PHASE] 75 LOADING_ADDONS")
	packs := loadResourcePacks(filepath.Join(cfg.AddonsDir, "resource_packs"), logger)
	store := admin.NewStore(cfg.ConfigDir, cfg.WhitelistEnabled)
	pluginSettings := plugins.LoadSettings(cfg.PluginsDir)
	friendsMgr := plugins.NewFriendsManager(cfg.PluginsDir, pluginSettings)

	fmt.Println("[MINEHOST_PHASE] 90 BINDING_NETWORK")
	// Bind listeners BEFORE conf.New(): dragonfly only logs listener errors, which previously
	// produced a fake "ready" server that nobody could join.
	lc := minecraft.ListenConfig{
		MaximumPlayers:         cfg.MaxPlayers,
		AuthenticationDisabled: !cfg.XboxAuth,
		ResourcePacks:          packs,
		TexturePacksRequired:   cfg.ResourcesRequired,
		Allow:                  store.Allow,
		HTTPClient:             httpClient,
		AcceptedProtocols:      acceptedProtos,
		StatusProvider:         minecraft.NewStatusProvider(cfg.ServerName, "MineHost Bedrock"),
		ListenerGroup:          new(minecraft.ListenerGroup),
	}
	var listeners []server.Listener
	closeAll := func() {
		for _, l := range listeners {
			_ = l.Close()
		}
		_ = playerProv.Close()
		_ = worldProv.Close()
	}
	rak, err := bedrocknet.ListenRakNet(lc, cfg.ListenAddr)
	if err != nil {
		closeAll()
		if cfg.XboxAuth {
			return fmt.Errorf("falha ao ativar Xbox Live Auth (%v). Verifique a internet ou desative 'Exigir Conta Xbox Live' para jogar offline/LAN", err)
		}
		return fmt.Errorf("falha ao abrir porta UDP %s: %w", cfg.ListenAddr, err)
	}
	listeners = append(listeners, rak)
	if strings.TrimSpace(cfg.NetherNetAddr) != "" || strings.TrimSpace(cfg.DiscoveryAddr) != "" {
		key, kerr := identity.LoadOrCreateP384(cfg.IdentityKeyPath)
		if kerr != nil {
			closeAll()
			return fmt.Errorf("chave de identidade NetherNet: %w", kerr)
		}
		if strings.TrimSpace(cfg.NetherNetAddr) != "" {
			udpPort := uint16(0)
			if cfg.NetherNetUDPPort > 0 && cfg.NetherNetUDPPort <= 65535 {
				udpPort = uint16(cfg.NetherNetUDPPort)
			}
			nn, nerr := bedrocknet.ListenNetherNet(lc, cfg.NetherNetAddr, udpPort, key, logger)
			if nerr != nil {
				closeAll()
				return nerr
			}
			listeners = append(listeners, nn)
		}
		if strings.TrimSpace(cfg.DiscoveryAddr) != "" {
			disc, derr := bedrocknet.ListenNetherNetDiscovery(lc, cfg.DiscoveryAddr, key, logger)
			if derr != nil {
				logger.Warn("descoberta LAN NetherNet desativada neste inicio", "err", derr)
			} else {
				listeners = append(listeners, disc)
			}
		}
	}

	conf := server.Config{
		Log:                     logger,
		Name:                    cfg.ServerName,
		Resources:               packs,
		ResourcesRequired:       cfg.ResourcesRequired,
		DisableResourceBuilding: true,
		Allower:                 store,
		AuthDisabled:            !cfg.XboxAuth,
		MaxPlayers:              cfg.MaxPlayers,
		MaxChunkRadius:          cfg.ChunkRadius,
		JoinMessage:             chat.MessageJoin,
		QuitMessage:             chat.MessageQuit,
		WorldProvider:           worldProv,
		PlayerProvider:          playerProv,
		SaveInterval:            2 * time.Minute,
		Generator:               func(_ world.Dimension) world.Generator { return gen },
	}
	for _, l := range listeners {
		bound := l
		conf.Listeners = append(conf.Listeners, func(server.Config) (server.Listener, error) { return bound, nil })
	}

	srv := conf.New()
	srv.Listen()

	w := srv.World()
	w.SetDefaultGameMode(parseGameMode(cfg.GameMode))
	w.SetDifficulty(parseDifficulty(cfg.Difficulty))
	if !cfg.Gamerules.DoDaylightCycle {
		w.StopTime()
	}
	if !cfg.Gamerules.DoWeatherCycle {
		w.StopRaining()
	}

	var rulesMu sync.RWMutex
	rules := cfg.Gamerules

	var shuttingDown atomic.Bool
	shutdownFn := func() {
		if shuttingDown.CompareAndSwap(false, true) {
			stopSig()
		}
	}

	ctrlSrv, err := startMainControlServer(cfg, srv, store, &rulesMu, &rules, shutdownFn)
	if err != nil {
		_ = srv.Close()
		return fmt.Errorf("main control server: %w", err)
	}

	if pluginSettings.AutoBroadcaster && len(pluginSettings.BroadcastMessages) > 0 {
		go runAutoBroadcaster(ctx, srv, pluginSettings.BroadcastMessages)
	}

	go readConsoleStdin(ctx, srv, store, &rulesMu, &rules, shutdownFn)
	memtune.WatchParentPID(ctx, "server", shutdownFn)

	memtune.StartMetricsReporter(ctx, "server", 3*time.Second, func() (int, int, string) {
		return srv.PlayerCount(), srv.MaxPlayerCount(), "main"
	})

	fmt.Printf("[MINEHOST_READY] addr=%s control=%s seed=%d\n", cfg.ListenAddr, cfg.ControlAddr, seedInt)

	go func() {
		<-ctx.Done()
		shutCtx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = ctrlSrv.Shutdown(shutCtx)
		cancel()
		srv.World().Save()
		_ = srv.Close()
	}()

	spawnPos := w.Spawn()
	for p := range srv.Accept() {
		p.Handle(mainPlayerHandler{
			p:       p,
			srv:     srv,
			store:   store,
			friends: friendsMgr,
			rulesMu: &rulesMu,
			rules:   &rules,
			spawn:   spawnPos,
		})
		rulesMu.RLock()
		showCoords := rules.ShowCoordinates
		rulesMu.RUnlock()
		if !showCoords {
			p.HideCoordinates()
		}
		friendsMgr.OnPlayerJoin(p)
		fmt.Printf("[MINEHOST_PLAYER_JOIN] player=%s\n", p.Name())
	}
	return nil
}

func startMainControlServer(
	cfg Config,
	srv *server.Server,
	store *admin.Store,
	rulesMu *sync.RWMutex,
	rules *Gamerules,
	shutdownFn func(),
) (*http.Server, error) {
	mux := http.NewServeMux()
	mux.HandleFunc("/status", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var names []string
		for p := range srv.Players(nil) {
			names = append(names, p.Name())
		}
		ops, wl, bans, wlOn := store.Snapshot()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{
			"ok":                true,
			"player_count":      len(names),
			"max_players":       srv.MaxPlayerCount(),
			"players":           names,
			"ops":               ops,
			"whitelist":         wl,
			"bans":              bans,
			"whitelist_enabled": wlOn,
		})
	})

	mux.HandleFunc("/command", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var body struct {
			Command string `json:"command"`
		}
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			http.Error(w, "invalid json", http.StatusBadRequest)
			return
		}
		out := executeAdminCommand(body.Command, srv, store, rulesMu, rules, shutdownFn)
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true, "output": out})
	})

	mux.HandleFunc("/graceful-stop", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !ipc.Authorize(r, cfg.IPCToken) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		for p := range srv.Players(nil) {
			p.Message("§e[MineHost] §fSalvando mundo e encerrando servidor...")
		}
		srv.World().Save()
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
		go func() {
			time.Sleep(150 * time.Millisecond)
			shutdownFn()
		}()
	})

	ln, err := ipc.ListenTCPWithRetry("tcp", cfg.ControlAddr, 2500*time.Millisecond)
	if err != nil {
		return nil, err
	}
	httpSrv := &http.Server{Handler: mux, ReadHeaderTimeout: 3 * time.Second}
	go func() {
		if err := httpSrv.Serve(ln); err != nil && !errors.Is(err, http.ErrServerClosed) && !errors.Is(err, io.EOF) {
			fmt.Printf("[MINEHOST_SERVER_ERR] control http: %v\n", err)
		}
	}()
	return httpSrv, nil
}

func readConsoleStdin(
	ctx context.Context,
	srv *server.Server,
	store *admin.Store,
	rulesMu *sync.RWMutex,
	rules *Gamerules,
	shutdownFn func(),
) {
	scanner := bufio.NewScanner(os.Stdin)
	for scanner.Scan() {
		if ctx.Err() != nil {
			return
		}
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		out := executeAdminCommand(line, srv, store, rulesMu, rules, shutdownFn)
		if out != "" {
			fmt.Println(out)
		}
	}
	if ctx.Err() == nil && os.Getenv("MINEHOST_WATCH_STDIN") == "1" {
		fmt.Println("[MINEHOST_WATCHDOG] role=server parent stdin closed; shutting down")
		if shutdownFn != nil {
			shutdownFn()
		}
	}
}

func executeAdminCommand(
	raw string,
	srv *server.Server,
	store *admin.Store,
	rulesMu *sync.RWMutex,
	rules *Gamerules,
	shutdownFn func(),
) string {
	trimmed := strings.TrimPrefix(strings.TrimSpace(raw), "/")
	if trimmed == "" {
		return ""
	}
	parts := strings.Fields(trimmed)
	cmd := strings.ToLower(parts[0])
	args := parts[1:]

	switch cmd {
	case "help":
		return "[Console] Comandos: list, say <msg>, op <nome>, deop <nome>, kick <nome> [motivo], ban <nome> [motivo], pardon <nome>, whitelist <on|off|add|remove|list>, gamemode <mode> [nome], difficulty <diff>, time set <day|night|ticks>, weather <clear|rain|thunder>, tp <p1> <p2|x y z>, gamerule <regra> <true|false>, save-all, stop"
	case "list":
		var names []string
		for p := range srv.Players(nil) {
			names = append(names, p.Name())
		}
		return fmt.Sprintf("[Console] Jogadores online (%d/%d): %s", len(names), srv.MaxPlayerCount(), strings.Join(names, ", "))
	case "say":
		if len(args) == 0 {
			return "[Console] Uso: say <mensagem>"
		}
		msg := "§d[Servidor] §f" + strings.Join(args, " ")
		for p := range srv.Players(nil) {
			p.Message(msg)
		}
		return "[Console] Mensagem enviada: " + strings.Join(args, " ")
	case "op":
		if len(args) < 1 {
			return "[Console] Uso: op <jogador>"
		}
		store.SetOp(args[0], true)
		return "[Console] OP concedido a " + args[0]
	case "deop":
		if len(args) < 1 {
			return "[Console] Uso: deop <jogador>"
		}
		store.SetOp(args[0], false)
		return "[Console] OP removido de " + args[0]
	case "kick":
		if len(args) < 1 {
			return "[Console] Uso: kick <jogador> [motivo]"
		}
		reason := "Expulso pelo administrador."
		if len(args) > 1 {
			reason = strings.Join(args[1:], " ")
		}
		if h, ok := srv.PlayerByName(args[0]); ok {
			player.Do(h, func(_ *world.Tx, p *player.Player) {
				p.Disconnect(reason)
			})
			return "[Console] Jogador expulso: " + args[0]
		}
		return "[Console] Jogador não encontrado online: " + args[0]
	case "ban":
		if len(args) < 1 {
			return "[Console] Uso: ban <jogador> [motivo]"
		}
		reason := "Banido pelo administrador."
		if len(args) > 1 {
			reason = strings.Join(args[1:], " ")
		}
		store.Ban(args[0], reason)
		if h, ok := srv.PlayerByName(args[0]); ok {
			player.Do(h, func(_ *world.Tx, p *player.Player) {
				p.Disconnect(reason)
			})
		}
		return "[Console] Jogador banido: " + args[0]
	case "pardon", "unban":
		if len(args) < 1 {
			return "[Console] Uso: pardon <jogador>"
		}
		if store.Pardon(args[0]) {
			return "[Console] Jogador desbanido: " + args[0]
		}
		return "[Console] Jogador não estava banido: " + args[0]
	case "whitelist":
		if len(args) < 1 {
			return "[Console] Uso: whitelist <on|off|add|remove|list>"
		}
		switch strings.ToLower(args[0]) {
		case "on":
			store.SetWhitelistEnabled(true)
			return "[Console] Whitelist ativada."
		case "off":
			store.SetWhitelistEnabled(false)
			return "[Console] Whitelist desativada."
		case "add":
			if len(args) < 2 {
				return "[Console] Uso: whitelist add <jogador>"
			}
			store.AddWhitelist(args[1])
			return "[Console] Adicionado à whitelist: " + args[1]
		case "remove":
			if len(args) < 2 {
				return "[Console] Uso: whitelist remove <jogador>"
			}
			store.RemoveWhitelist(args[1])
			return "[Console] Removido da whitelist: " + args[1]
		case "list":
			_, wl, _, on := store.Snapshot()
			return fmt.Sprintf("[Console] Whitelist (ativa=%v): %s", on, strings.Join(wl, ", "))
		}
	case "gamemode":
		if len(args) < 1 {
			return "[Console] Uso: gamemode <survival|creative|adventure|spectator> [jogador]"
		}
		gm := parseGameMode(args[0])
		if len(args) >= 2 {
			if h, ok := srv.PlayerByName(args[1]); ok {
				player.Do(h, func(_ *world.Tx, p *player.Player) {
					p.SetGameMode(gm)
				})
				return "[Console] Modo de jogo atualizado para " + args[1]
			}
			return "[Console] Jogador offline: " + args[1]
		}
		srv.World().SetDefaultGameMode(gm)
		for p := range srv.Players(nil) {
			p.SetGameMode(gm)
		}
		return "[Console] Modo de jogo padrão alterado para " + args[0]
	case "difficulty":
		if len(args) < 1 {
			return "[Console] Uso: difficulty <peaceful|easy|normal|hard>"
		}
		srv.World().SetDifficulty(parseDifficulty(args[0]))
		return "[Console] Dificuldade alterada para " + args[0]
	case "time":
		if len(args) >= 2 && strings.ToLower(args[0]) == "set" {
			switch strings.ToLower(args[1]) {
			case "day":
				srv.World().SetTime(1000)
			case "noon":
				srv.World().SetTime(6000)
			case "night":
				srv.World().SetTime(13000)
			case "midnight":
				srv.World().SetTime(18000)
			default:
				if v, err := strconv.Atoi(args[1]); err == nil {
					srv.World().SetTime(v)
				}
			}
			return "[Console] Horário do mundo ajustado para " + args[1]
		}
	case "weather":
		if len(args) >= 1 {
			switch strings.ToLower(args[0]) {
			case "clear":
				srv.World().StopRaining()
				return "[Console] Clima limpo."
			case "rain":
				srv.World().StartRaining(5 * time.Minute)
				return "[Console] Chuva iniciada."
			case "thunder":
				srv.World().StartThundering(5 * time.Minute)
				return "[Console] Tempestade iniciada."
			}
		}
	case "tp":
		if len(args) == 2 {
			h1, ok1 := srv.PlayerByName(args[0])
			h2, ok2 := srv.PlayerByName(args[1])
			if !ok1 || !ok2 {
				return "[Console] Jogador(es) não encontrados online."
			}
			player.Do(h2, func(_ *world.Tx, target *player.Player) {
				dest := target.Position()
				player.Do(h1, func(_ *world.Tx, p *player.Player) {
					p.Teleport(dest)
				})
			})
			return fmt.Sprintf("[Console] %s teleportado até %s", args[0], args[1])
		}
		if len(args) == 4 {
			h1, ok1 := srv.PlayerByName(args[0])
			if !ok1 {
				return "[Console] Jogador não encontrado: " + args[0]
			}
			x, ex := strconv.ParseFloat(args[1], 64)
			y, ey := strconv.ParseFloat(args[2], 64)
			z, ez := strconv.ParseFloat(args[3], 64)
			if ex != nil || ey != nil || ez != nil {
				return "[Console] Coordenadas inválidas."
			}
			player.Do(h1, func(_ *world.Tx, p *player.Player) {
				p.Teleport(mgl64.Vec3{x, y, z})
			})
			return fmt.Sprintf("[Console] %s teleportado para (%.1f, %.1f, %.1f)", args[0], x, y, z)
		}
	case "gamerule":
		if len(args) >= 2 {
			val := strings.ToLower(args[1]) == "true"
			rulesMu.Lock()
			switch strings.ToLower(args[0]) {
			case "pvp":
				rules.PvP = val
			case "keepinventory", "keep_inventory":
				rules.KeepInventory = val
			case "dodaylightcycle", "do_daylight_cycle":
				rules.DoDaylightCycle = val
				if val {
					srv.World().StartTime()
				} else {
					srv.World().StopTime()
				}
			case "doweathercycle", "do_weather_cycle":
				rules.DoWeatherCycle = val
			case "mobgriefing", "mob_griefing":
				rules.MobGriefing = val
			case "naturalregeneration", "natural_regeneration":
				rules.NaturalRegeneration = val
			}
			rulesMu.Unlock()
			return fmt.Sprintf("[Console] Gamerule %s = %v", args[0], val)
		}
	case "save-all", "save":
		srv.World().Save()
		return "[Console] Mundo salvo com sucesso."
	case "stop", "shutdown":
		srv.World().Save()
		shutdownFn()
		return "[Console] Encerrando servidor principal..."
	}
	return "[Console] Comando desconhecido. Digite 'help'."
}

func loadResourcePacks(dir string, logger *slog.Logger) []*resource.Pack {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var packs []*resource.Pack
	for _, e := range entries {
		full := filepath.Join(dir, e.Name())
		pack, err := resource.ReadPath(full)
		if err != nil {
			logger.Warn("ignored invalid resource pack", "path", full, "err", err)
			continue
		}
		packs = append(packs, pack)
	}
	return packs
}

func runAutoBroadcaster(ctx context.Context, srv *server.Server, msgs []string) {
	idx := 0
	ticker := time.NewTicker(4 * time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			m := msgs[idx%len(msgs)]
			idx++
			for p := range srv.Players(nil) {
				p.Message(m)
			}
		}
	}
}

func parseGameMode(raw string) world.GameMode {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "creative", "1", "c":
		return world.GameModeCreative
	case "adventure", "2", "a":
		return world.GameModeAdventure
	case "spectator", "3", "sp":
		return world.GameModeSpectator
	default:
		return world.GameModeSurvival
	}
}

func parseDifficulty(raw string) world.Difficulty {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "peaceful", "0", "p":
		return world.DifficultyPeaceful
	case "easy", "1", "e":
		return world.DifficultyEasy
	case "hard", "3", "h":
		return world.DifficultyHard
	default:
		return world.DifficultyNormal
	}
}

func applyDefaults(cfg *Config) {
	if cfg.ServerName == "" {
		cfg.ServerName = "MineHost Bedrock Amigos"
	}
	if cfg.ListenAddr == "" {
		cfg.ListenAddr = "127.0.0.1:19134"
	}
	if cfg.ControlAddr == "" {
		cfg.ControlAddr = "127.0.0.1:28993"
	}
	if cfg.MaxPlayers <= 0 {
		cfg.MaxPlayers = 6
	}
	if cfg.ChunkRadius <= 0 {
		cfg.ChunkRadius = 6
	}
	if cfg.MaxRamMB <= 0 {
		cfg.MaxRamMB = 384
	}
	if strings.TrimSpace(cfg.ImportedChunkMode) == "" {
		cfg.ImportedChunkMode = "auto"
	}
}

func sanitizeWorldKey(raw string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(raw)) {
		if (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	out := strings.Trim(b.String(), "_")
	if out == "" {
		return "world"
	}
	return out
}
