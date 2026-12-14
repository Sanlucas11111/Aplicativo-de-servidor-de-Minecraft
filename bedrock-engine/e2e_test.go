package engine_test

import (
	"context"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/df-mc/dragonfly/server/world/mcdb"
	"github.com/df-mc/dragonfly/server/world/mcdb/leveldat"
	"github.com/df-mc/go-nethernet"
	"github.com/df-mc/go-nethernet/endpoint"
	"github.com/google/uuid"
	"github.com/pion/webrtc/v4"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"

	"minehost/bedrock-engine/internal/bedrocknet"
	"minehost/bedrock-engine/internal/ipc"
	"minehost/bedrock-engine/internal/lobby"
	"minehost/bedrock-engine/internal/mcserver"
	"minehost/bedrock-engine/internal/mcserver/worldgen"
	"minehost/bedrock-engine/internal/netdns"
	"minehost/bedrock-engine/internal/proxy"
	"minehost/bedrock-engine/internal/standby"
)

func TestNaturalGeneratorDeterministicBySeed(t *testing.T) {
	world.DefaultBlockRegistry.Finalize()
	seed := worldgen.ParseSeed("minehost-k40s-seed")
	g1 := worldgen.New(seed, "natural", true)
	g2 := worldgen.New(seed, "natural", true)

	c1 := chunk.New(world.DefaultBlockRegistry, world.Overworld.Range())
	c2 := chunk.New(world.DefaultBlockRegistry, world.Overworld.Range())
	g1.GenerateChunk(world.ChunkPos{0, 0}, c1)
	g2.GenerateChunk(world.ChunkPos{0, 0}, c2)

	if !c1.Equals(c2) {
		t.Fatal("expected deterministic chunks for the same seed")
	}
	if g1.DefaultSpawn(world.Overworld).Y() < 60 {
		t.Fatalf("unexpected spawn height: %v", g1.DefaultSpawn(world.Overworld))
	}
}

func TestTLSRootPoolAndDefaultTransportConfigured(t *testing.T) {
	netdns.ConfigureAndroidDNS()
	if _, err := x509.SystemCertPool(); err != nil {
		t.Logf("system cert pool unavailable (expected on minimal environments): %v", err)
	}
	ts := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("ok"))
	}))
	defer ts.Close()

	pool := x509.NewCertPool()
	pool.AddCert(ts.Certificate())
	tr := netdns.NewHTTPTransport()
	tr.TLSClientConfig.RootCAs = pool
	cl := &http.Client{Transport: tr, Timeout: 3 * time.Second}
	resp, err := cl.Get(ts.URL)
	if err != nil {
		t.Fatalf("TLS request through netdns transport failed: %v", err)
	}
	_ = resp.Body.Close()
}

func TestInitWorldCreatesValidLevelDB(t *testing.T) {
	tmp := t.TempDir()
	wDir := filepath.Join(tmp, "meu_mundo")
	cfgPath := filepath.Join(tmp, "init.json")
	writeJSON(t, cfgPath, mcserver.Config{
		ServerName:         "Mundo Teste Amigos",
		WorldDir:           wDir,
		PlayersDir:         filepath.Join(tmp, "players"),
		ConfigDir:          filepath.Join(tmp, "config"),
		GameMode:           "survival",
		Difficulty:         "normal",
		WorldType:          "natural",
		Seed:               "987654",
		GenerateStructures: true,
	})
	if err := mcserver.InitWorld(cfgPath); err != nil {
		t.Fatalf("InitWorld failed: %v", err)
	}
	nameBytes, err := os.ReadFile(filepath.Join(wDir, "levelname.txt"))
	if err != nil || strings.TrimSpace(string(nameBytes)) != "Mundo Teste Amigos" {
		t.Fatalf("unexpected levelname.txt: %q err=%v", string(nameBytes), err)
	}
	stat, err := os.Stat(filepath.Join(wDir, "level.dat"))
	if err != nil || stat.Size() == 0 {
		t.Fatalf("expected non-empty level.dat, err=%v", err)
	}
	dbEntries, err := os.ReadDir(filepath.Join(wDir, "db"))
	if err != nil || len(dbEntries) == 0 {
		t.Fatalf("expected LevelDB chunk files in db/, err=%v count=%d", err, len(dbEntries))
	}
}

func TestSanitizeLevelDatStripsUnknownTags(t *testing.T) {
	tmp := t.TempDir()
	wDir := filepath.Join(tmp, "imported")
	cfgPath := filepath.Join(tmp, "init.json")
	writeJSON(t, cfgPath, mcserver.Config{
		ServerName: "Importado",
		WorldDir:   wDir,
		PlayersDir: filepath.Join(tmp, "players"),
		ConfigDir:  filepath.Join(tmp, "config"),
		WorldType:  "flat",
		Seed:       "123",
	})
	if err := mcserver.InitWorld(cfgPath); err != nil {
		t.Fatalf("InitWorld failed: %v", err)
	}

	// Inject unknown Bedrock Editor / newer client tags into level.dat
	ldPath := filepath.Join(wDir, "level.dat")
	ld, err := leveldat.ReadFile(ldPath)
	if err != nil {
		t.Fatal(err)
	}
	var raw map[string]any
	if err := ld.Unmarshal(&raw); err != nil {
		t.Fatal(err)
	}
	raw[".editorLevelMigrationVersion"] = int32(2)
	raw["someFutureTag"] = "future"
	if err := ld.Marshal(raw); err != nil {
		t.Fatal(err)
	}
	if err := ld.WriteFile(ldPath); err != nil {
		t.Fatal(err)
	}

	if err := mcserver.SanitizeLevelDat(wDir); err != nil {
		t.Fatalf("SanitizeLevelDat failed: %v", err)
	}
	db, err := mcdb.Config{}.Open(wDir)
	if err != nil {
		t.Fatalf("mcdb.Open after sanitize failed: %v", err)
	}
	_ = db.Close()
}

func TestMainServerFailsCleanlyOnPortConflictWithoutReady(t *testing.T) {
	tmp := t.TempDir()
	busy, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	busyPort := busy.LocalAddr().(*net.UDPAddr).Port

	cfgPath := filepath.Join(tmp, "server.json")
	writeJSON(t, cfgPath, mcserver.Config{
		ServerName:  "Conflito Teste",
		ListenAddr:  fmt.Sprintf("127.0.0.1:%d", busyPort),
		ControlAddr: fmt.Sprintf("127.0.0.1:%d", freeTCPPort(t)),
		IPCToken:    "tok",
		WorldDir:    filepath.Join(tmp, "world"),
		PlayersDir:  filepath.Join(tmp, "players"),
		ConfigDir:   filepath.Join(tmp, "config"),
		PluginsDir:  filepath.Join(tmp, "plugins"),
		AddonsDir:   filepath.Join(tmp, "addons"),
		XboxAuth:    false,
	})

	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	err = mcserver.Run(ctx, cfgPath)
	if err == nil {
		t.Fatal("expected mcserver.Run to return an error when UDP port is busy")
	}
}

func TestMultiVersionProtocolResolution(t *testing.T) {
	world.DefaultBlockRegistry.Finalize()

	native, pN, vN, ramN, err := bedrocknet.ResolveProtocols("1.26.70", world.DefaultBlockRegistry)
	if err != nil || len(native) != 0 || pN != 2259 || vN != "1.26.70" || ramN != 0 {
		t.Fatalf("unexpected 1.26.70 resolution: len=%d p=%d v=%s ram=%d err=%v", len(native), pN, vN, ramN, err)
	}

	v130, p130, vStr130, ram130, err := bedrocknet.ResolveProtocols("1.21.130", world.DefaultBlockRegistry)
	if err != nil || len(v130) != 1 || p130 != 898 || vStr130 != "1.21.130" || ram130 < 64 {
		t.Fatalf("unexpected 1.21.130 resolution: len=%d p=%d v=%s ram=%d err=%v", len(v130), p130, vStr130, ram130, err)
	}

	auto26, pA, _, ramA, err := bedrocknet.ResolveProtocols("auto_1_26", world.DefaultBlockRegistry)
	if err != nil || len(auto26) < 6 || pA != 2259 || ramA < 120 {
		t.Fatalf("unexpected auto_1_26 resolution: len=%d p=%d ram=%d err=%v", len(auto26), pA, ramA, err)
	}
}

func TestEndToEndProxyLobbyWakeAndTransferToMainServer(t *testing.T) {
	tmp := t.TempDir()
	token := "test-ipc-token-123"

	proxyExtPort := freeDualPort(t)
	lobbyPort := freeDualPort(t)
	mainPort := freeDualPort(t)
	proxyCtrlPort := freeTCPPort(t)
	lobbyCtrlPort := freeTCPPort(t)
	mainCtrlPort := freeTCPPort(t)
	orchPort := freeTCPPort(t)

	proxyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", proxyCtrlPort)
	lobbyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", lobbyCtrlPort)
	mainCtrlAddr := fmt.Sprintf("127.0.0.1:%d", mainCtrlPort)
	proxyAddr := fmt.Sprintf("127.0.0.1:%d", proxyExtPort)
	lobbyAddr := fmt.Sprintf("127.0.0.1:%d", lobbyPort)
	mainAddr := fmt.Sprintf("127.0.0.1:%d", mainPort)

	var wakeTriggered atomic.Bool
	wakeCh := make(chan struct{}, 1)

	orchMux := http.NewServeMux()
	orchMux.HandleFunc("/api/v1/wake", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, token) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		if wakeTriggered.CompareAndSwap(false, true) {
			close(wakeCh)
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})
	orchLn, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", orchPort))
	if err != nil {
		t.Fatalf("listen mock orchestrator: %v", err)
	}
	orchSrv := &http.Server{Handler: orchMux}
	go func() { _ = orchSrv.Serve(orchLn) }()
	defer orchSrv.Close()

	lobbyCfgPath := filepath.Join(tmp, "lobby.json")
	writeJSON(t, lobbyCfgPath, lobby.Config{
		ServerName:           "Lobby Teste",
		ListenAddr:           lobbyAddr,
		ControlAddr:          lobbyCtrlAddr,
		IPCToken:             token,
		XboxAuth:             false,
		MaxPlayers:           8,
		FallbackTransferHost: "127.0.0.1",
		FallbackTransferPort: proxyExtPort,
		WelcomeTitle:         "Bem-vindo ao servidor!",
		WelcomeSubtitle:      "Iniciando mundo principal...",
		InitialBossBarText:   "Carregando...",
		ShowBossBar:          true,
		WaitingMessages: []string{
			"Bem-vindo ao servidor!",
			"Nosso servidor principal está desligado no momento.",
		},
	})

	proxyCfgPath := filepath.Join(tmp, "proxy.json")
	writeJSON(t, proxyCfgPath, proxy.Config{
		ListenHost:          "127.0.0.1",
		ExternalPort:        proxyExtPort,
		LobbyAddr:           lobbyAddr,
		MainAddr:            mainAddr,
		ControlAddr:         proxyCtrlAddr,
		OrchestratorWakeURL: fmt.Sprintf("http://127.0.0.1:%d/api/v1/wake", orchPort),
		IPCToken:            token,
		InitialTarget:       "lobby",
		EnableTCP:           false,
	})

	mainCfgPath := filepath.Join(tmp, "server.json")
	writeJSON(t, mainCfgPath, mcserver.Config{
		ServerName:  "Servidor Principal Teste",
		ListenAddr:  mainAddr,
		ControlAddr: mainCtrlAddr,
		IPCToken:    token,
		WorldDir:    filepath.Join(tmp, "world"),
		PlayersDir:  filepath.Join(tmp, "players"),
		ConfigDir:   filepath.Join(tmp, "config"),
		PluginsDir:  filepath.Join(tmp, "plugins"),
		AddonsDir:   filepath.Join(tmp, "addons"),
		MaxPlayers:  6,
		ChunkRadius: 4,
		XboxAuth:    false,
		WorldType:   "flat",
		Seed:        "12345",
		Gamerules: mcserver.Gamerules{
			PvP: true, KeepInventory: true, DoDaylightCycle: true, DoWeatherCycle: true, NaturalRegeneration: true, ShowCoordinates: true,
		},
	})

	ctx, cancel := context.WithCancel(context.Background())
	var wg sync.WaitGroup
	defer func() {
		cancel()
		wg.Wait()
	}()

	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := lobby.Run(ctx, lobbyCfgPath); err != nil {
			t.Logf("lobby stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+lobbyCtrlAddr+"/players", token)

	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := proxy.Run(ctx, proxyCfgPath); err != nil {
			t.Logf("proxy stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+proxyCtrlAddr+"/status", token)

	// Verify EnableTCP=false refuses TCP fast so Bedrock 1.26.70 switches straight to RakNet UDP.
	if tc, terr := net.DialTimeout("tcp", proxyAddr, 300*time.Millisecond); terr == nil {
		_ = tc.Close()
		t.Fatal("expected TCP listener disabled when EnableTCP=false")
	}

	// 1. Connect real Bedrock client through Proxy while Main Server is OFF
	dialer := minecraft.Dialer{
		ErrorLog:             nil,
		DownloadResourcePack: func(_ uuid.UUID, _ string, _, _ int) bool { return false },
	}
	conn, err := dialer.Dial("raknet", proxyAddr)
	if err != nil {
		t.Fatalf("dial proxy->lobby failed: %v", err)
	}
	defer conn.Close()
	if err := conn.DoSpawn(); err != nil {
		t.Fatalf("spawn in lobby failed: %v", err)
	}
	t.Logf("Client connected: local=%v remote=%v", conn.LocalAddr(), conn.RemoteAddr())

	// 2. Verify Proxy triggered Wake
	select {
	case <-wakeCh:
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for proxy wake signal")
	}

	// 3. Start Main Server after wake
	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := mcserver.Run(ctx, mainCfgPath); err != nil {
			t.Logf("main server stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+mainCtrlAddr+"/status", token)

	// 4. Send progress message to Lobby, switch Proxy route to main, and transfer player
	resp, err := ipc.PostJSON(nil, "http://"+lobbyCtrlAddr+"/progress", token, map[string]any{
		"phase":        "READY",
		"percent":      95,
		"chat_message": "Quase tudo pronto! Aguarde.",
	})
	if err != nil {
		t.Fatalf("post progress failed: %v", err)
	}
	_ = resp.Body.Close()

	resp, err = ipc.PostJSON(nil, "http://"+proxyCtrlAddr+"/route", token, map[string]any{
		"target": "main",
	})
	if err != nil {
		t.Fatalf("switch route failed: %v", err)
	}
	_ = resp.Body.Close()

	resp, err = ipc.PostJSON(nil, "http://"+lobbyCtrlAddr+"/transfer-all", token, map[string]any{
		"fallback_host": "127.0.0.1",
		"fallback_port": proxyExtPort,
		"message":       "Conectando ao servidor principal!",
	})
	if err != nil {
		t.Fatalf("transfer-all failed: %v", err)
	}
	_ = resp.Body.Close()

	// 5. Read packets from Lobby until packet.Transfer arrives
	var transferPkt *packet.Transfer
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		_ = conn.SetReadDeadline(time.Now().Add(2 * time.Second))
		pk, err := conn.ReadPacket()
		if err != nil {
			break
		}
		if tr, ok := pk.(*packet.Transfer); ok {
			transferPkt = tr
			break
		}
	}
	if transferPkt == nil {
		t.Fatal("expected packet.Transfer from lobby, got none")
	}
	_ = conn.Close()

	targetAddr := net.JoinHostPort(transferPkt.Address, fmt.Sprintf("%d", transferPkt.Port))
	if targetAddr != proxyAddr {
		t.Fatalf("expected transfer back to proxy %s, got %s", proxyAddr, targetAddr)
	}

	// 6. Reconnect using transfer target -> should now land on Main Server!
	connMain, err := dialer.Dial("raknet", targetAddr)
	if err != nil {
		t.Fatalf("dial proxy->main failed: %v", err)
	}
	defer connMain.Close()
	if err := connMain.DoSpawn(); err != nil {
		t.Fatalf("spawn in main server failed: %v", err)
	}

	// Confirm Main Server reports 1 player online (wait briefly for Accept() transaction)
	var playerCount int
	checkDeadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(checkDeadline) {
		req, _ := http.NewRequest(http.MethodGet, "http://"+mainCtrlAddr+"/status", nil)
		req.Header.Set(ipc.TokenHeader, token)
		stResp, err := http.DefaultClient.Do(req)
		if err == nil {
			var st struct {
				PlayerCount int `json:"player_count"`
			}
			_ = json.NewDecoder(stResp.Body).Decode(&st)
			_ = stResp.Body.Close()
			playerCount = st.PlayerCount
			if playerCount == 1 {
				break
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	if playerCount != 1 {
		t.Fatalf("expected 1 player on main server, got %d", playerCount)
	}
}

func TestEndToEndNetherNetProxyLobbyWakeAndTransferToMainServer(t *testing.T) {
	tmp := t.TempDir()
	token := "test-nn-ipc-token-456"

	proxyExtPort := freeDualPort(t)
	lobbyPort := freeDualPort(t)
	mainPort := freeDualPort(t)
	lobbyWebRTCPort := freeUDPPort(t)
	mainWebRTCPort := freeUDPPort(t)
	proxyCtrlPort := freeTCPPort(t)
	lobbyCtrlPort := freeTCPPort(t)
	mainCtrlPort := freeTCPPort(t)
	orchPort := freeTCPPort(t)

	proxyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", proxyCtrlPort)
	lobbyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", lobbyCtrlPort)
	mainCtrlAddr := fmt.Sprintf("127.0.0.1:%d", mainCtrlPort)
	proxyAddr := fmt.Sprintf("127.0.0.1:%d", proxyExtPort)
	proxyURL := fmt.Sprintf("http://127.0.0.1:%d", proxyExtPort)
	lobbyAddr := fmt.Sprintf("127.0.0.1:%d", lobbyPort)
	mainAddr := fmt.Sprintf("127.0.0.1:%d", mainPort)
	lobbyWebRTCAddr := fmt.Sprintf("127.0.0.1:%d", lobbyWebRTCPort)
	mainWebRTCAddr := fmt.Sprintf("127.0.0.1:%d", mainWebRTCPort)
	idKeyPath := filepath.Join(tmp, "server_identity_key.pem")

	var wakeTriggered atomic.Bool
	wakeCh := make(chan struct{}, 1)

	orchMux := http.NewServeMux()
	orchMux.HandleFunc("/api/v1/wake", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, token) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		if wakeTriggered.CompareAndSwap(false, true) {
			close(wakeCh)
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})
	orchLn, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", orchPort))
	if err != nil {
		t.Fatalf("listen mock orchestrator: %v", err)
	}
	orchSrv := &http.Server{Handler: orchMux}
	go func() { _ = orchSrv.Serve(orchLn) }()
	defer orchSrv.Close()

	lobbyCfgPath := filepath.Join(tmp, "lobby_nn.json")
	writeJSON(t, lobbyCfgPath, lobby.Config{
		ServerName:           "Lobby NetherNet Teste",
		ListenAddr:           lobbyAddr,
		NetherNetAddr:        lobbyAddr,
		NetherNetUDPPort:     lobbyWebRTCPort,
		IdentityKeyPath:      idKeyPath,
		ControlAddr:          lobbyCtrlAddr,
		IPCToken:             token,
		XboxAuth:             false,
		MaxPlayers:           8,
		FallbackTransferHost: "127.0.0.1",
		FallbackTransferPort: proxyExtPort,
		WelcomeTitle:         "Bem-vindo ao servidor!",
		WelcomeSubtitle:      "Iniciando mundo principal...",
		InitialBossBarText:   "Carregando...",
		ShowBossBar:          true,
		WaitingMessages:      []string{"Preparando o mundo..."},
	})

	proxyCfgPath := filepath.Join(tmp, "proxy_nn.json")
	writeJSON(t, proxyCfgPath, proxy.Config{
		ListenHost:          "127.0.0.1",
		ExternalPort:        proxyExtPort,
		LobbyAddr:           lobbyAddr,
		MainAddr:            mainAddr,
		LobbyWebRTCAddr:     lobbyWebRTCAddr,
		MainWebRTCAddr:      mainWebRTCAddr,
		ControlAddr:         proxyCtrlAddr,
		OrchestratorWakeURL: fmt.Sprintf("http://127.0.0.1:%d/api/v1/wake", orchPort),
		IPCToken:            token,
		InitialTarget:       "lobby",
		EnableTCP:           true,
	})

	mainCfgPath := filepath.Join(tmp, "server_nn.json")
	writeJSON(t, mainCfgPath, mcserver.Config{
		ServerName:       "Principal NetherNet Teste",
		ListenAddr:       mainAddr,
		NetherNetAddr:    mainAddr,
		NetherNetUDPPort: mainWebRTCPort,
		IdentityKeyPath:  idKeyPath,
		ControlAddr:      mainCtrlAddr,
		IPCToken:         token,
		WorldDir:         filepath.Join(tmp, "world"),
		PlayersDir:       filepath.Join(tmp, "players"),
		ConfigDir:        filepath.Join(tmp, "config"),
		PluginsDir:       filepath.Join(tmp, "plugins"),
		AddonsDir:        filepath.Join(tmp, "addons"),
		MaxPlayers:       6,
		ChunkRadius:      4,
		XboxAuth:         false,
		WorldType:        "flat",
		Seed:             "12345",
		Gamerules: mcserver.Gamerules{
			PvP: true, KeepInventory: true, DoDaylightCycle: true, DoWeatherCycle: true, NaturalRegeneration: true, ShowCoordinates: true,
		},
	})

	ctx, cancel := context.WithCancel(context.Background())
	var wg sync.WaitGroup
	defer func() {
		cancel()
		wg.Wait()
	}()

	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := lobby.Run(ctx, lobbyCfgPath); err != nil {
			t.Logf("lobby stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+lobbyCtrlAddr+"/players", token)

	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := proxy.Run(ctx, proxyCfgPath); err != nil {
			t.Logf("proxy stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+proxyCtrlAddr+"/status", token)

	// 1. Verify GET /v1/join works over TCP single-port proxy
	joinResp, err := http.Get(proxyURL + "/v1/join")
	if err != nil {
		t.Fatalf("GET /v1/join failed: %v", err)
	}
	var nnStatus endpoint.Status
	if err := json.NewDecoder(joinResp.Body).Decode(&nnStatus); err != nil {
		_ = joinResp.Body.Close()
		t.Fatalf("decode /v1/join status: %v", err)
	}
	_ = joinResp.Body.Close()
	if !strings.Contains(nnStatus.ServerName, "Lobby NetherNet") {
		t.Fatalf("unexpected /v1/join status: %+v", nnStatus)
	}

	// 2. Dial Lobby using NetherNet through Proxy's single TCP+UDP port
	se := webrtc.SettingEngine{}
	se.SetIncludeLoopbackCandidate(true)
	se.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})
	nnNet := minecraft.NetherNet{
		Signaling: endpoint.NewClient(),
		Dialer: nethernet.Dialer{
			API: webrtc.NewAPI(webrtc.WithSettingEngine(se)),
		},
	}
	dialer := minecraft.Dialer{
		DownloadResourcePack: func(_ uuid.UUID, _ string, _, _ int) bool { return false },
	}
	conn, err := dialer.DialContextNetwork(ctx, nnNet, proxyURL)
	if err != nil {
		t.Fatalf("nethernet dial proxy->lobby failed: %v", err)
	}
	defer conn.Close()
	if err := conn.DoSpawn(); err != nil {
		t.Fatalf("nethernet spawn in lobby failed: %v", err)
	}

	// 3. Verify Auto-Wake fired on NetherNet join
	select {
	case <-wakeCh:
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for NetherNet proxy wake signal")
	}

	// 4. Start Main Server and route Proxy -> Main
	wg.Add(1)
	go func() {
		defer wg.Done()
		if err := mcserver.Run(ctx, mainCfgPath); err != nil {
			t.Logf("main server stopped: %v", err)
		}
	}()
	waitForHTTP(t, "http://"+mainCtrlAddr+"/status", token)

	resp, err := ipc.PostJSON(nil, "http://"+proxyCtrlAddr+"/route", token, map[string]any{"target": "main"})
	if err != nil {
		t.Fatalf("switch route failed: %v", err)
	}
	_ = resp.Body.Close()

	resp, err = ipc.PostJSON(nil, "http://"+lobbyCtrlAddr+"/transfer-all", token, map[string]any{
		"fallback_host": "127.0.0.1",
		"fallback_port": proxyExtPort,
		"message":       "Transferindo via NetherNet...",
	})
	if err != nil {
		t.Fatalf("transfer-all failed: %v", err)
	}
	_ = resp.Body.Close()

	var transferPkt *packet.Transfer
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		_ = conn.SetReadDeadline(time.Now().Add(2 * time.Second))
		pk, err := conn.ReadPacket()
		if err != nil {
			break
		}
		if tr, ok := pk.(*packet.Transfer); ok {
			transferPkt = tr
			break
		}
	}
	if transferPkt == nil {
		t.Fatal("expected packet.Transfer from NetherNet lobby, got none")
	}
	_ = conn.Close()

	transferAddr := net.JoinHostPort(transferPkt.Address, fmt.Sprintf("%d", transferPkt.Port))
	if transferAddr != proxyAddr {
		t.Fatalf("expected transfer back to proxy %s, got %s", proxyAddr, transferAddr)
	}

	// 5. Reconnect over NetherNet to same Proxy single port -> lands on Main Server!
	connMain, err := dialer.DialContextNetwork(ctx, minecraft.NetherNet{
		Signaling: endpoint.NewClient(),
		Dialer: nethernet.Dialer{
			API: webrtc.NewAPI(webrtc.WithSettingEngine(se)),
		},
	}, "http://"+transferAddr)
	if err != nil {
		t.Fatalf("nethernet dial proxy->main failed: %v", err)
	}
	defer connMain.Close()
	if err := connMain.DoSpawn(); err != nil {
		t.Fatalf("nethernet spawn in main server failed: %v", err)
	}

	var playerCount int
	checkDeadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(checkDeadline) {
		req, _ := http.NewRequest(http.MethodGet, "http://"+mainCtrlAddr+"/status", nil)
		req.Header.Set(ipc.TokenHeader, token)
		stResp, err := http.DefaultClient.Do(req)
		if err == nil {
			var st struct {
				PlayerCount int `json:"player_count"`
			}
			_ = json.NewDecoder(stResp.Body).Decode(&st)
			_ = stResp.Body.Close()
			playerCount = st.PlayerCount
			if playerCount == 1 {
				break
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	if playerCount != 1 {
		t.Fatalf("expected 1 player on main server after NetherNet transfer, got %d", playerCount)
	}
}

func freeDualPort(t *testing.T) int {
	t.Helper()
	for i := 0; i < 32; i++ {
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			continue
		}
		port := ln.Addr().(*net.TCPAddr).Port
		_ = ln.Close()
		pc, uerr := net.ListenPacket("udp", fmt.Sprintf("127.0.0.1:%d", port))
		if uerr == nil {
			_ = pc.Close()
			// Re-verify TCP isn't already bound after close.
			if ln2, terr := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port)); terr == nil {
				_ = ln2.Close()
				return port
			}
		}
	}
	return freeUDPPort(t)
}

func freeUDPPort(t *testing.T) int {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	return pc.LocalAddr().(*net.UDPAddr).Port
}

func freeTCPPort(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port
}

func writeJSON(t *testing.T, path string, v any) {
	t.Helper()
	b, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, b, 0644); err != nil {
		t.Fatal(err)
	}
}

func waitForHTTP(t *testing.T, url string, token string) {
	t.Helper()
	deadline := time.Now().Add(15 * time.Second)
	for time.Now().Before(deadline) {
		req, _ := http.NewRequest(http.MethodGet, url, nil)
		req.Header.Set(ipc.TokenHeader, token)
		resp, err := http.DefaultClient.Do(req)
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode == http.StatusOK {
				return
			}
		}
		time.Sleep(100 * time.Millisecond)
	}
	t.Fatalf("timeout waiting for %s", url)
}

func TestResolveTransferTargetStripsNetherNetSchemeAndPath(t *testing.T) {
	cases := []struct {
		dialed string
		fbHost string
		fbPort int
		wantH  string
		wantP  int
	}{
		{"http://192.168.0.9:19132", "127.0.0.1", 19132, "192.168.0.9", 19132},
		{"https://tunnel.ply.gg:45123/v1/join", "192.168.0.9", 19132, "tunnel.ply.gg", 45123},
		{"192.168.0.9:19135", "127.0.0.1", 19132, "192.168.0.9", 19135},
		{"play.example.com", "127.0.0.1", 19132, "play.example.com", 19132},
		{"847291048291", "192.168.0.9", 19132, "192.168.0.9", 19132},
		{"847291048291:19132", "tunnel.ply.gg", 45123, "tunnel.ply.gg", 45123},
		{"localhost:19132", "192.168.0.9", 19132, "localhost", 19132},
		{"", "192.168.0.9", 19135, "192.168.0.9", 19135},
	}
	for _, tc := range cases {
		h, p := lobby.ResolveTransferTarget(tc.dialed, tc.fbHost, tc.fbPort)
		if h != tc.wantH || p != tc.wantP {
			t.Fatalf("ResolveTransferTarget(%q) = %s:%d; want %s:%d", tc.dialed, h, p, tc.wantH, tc.wantP)
		}
	}
}

func TestStandbyUnifiedProcessRunsProxyAndLobby(t *testing.T) {
	tmp := t.TempDir()
	token := "standby-test-token-789"

	proxyExtPort := freeDualPort(t)
	lobbyPort := freeDualPort(t)
	mainPort := freeDualPort(t)
	lobbyWebRTCPort := freeUDPPort(t)
	proxyCtrlPort := freeTCPPort(t)
	lobbyCtrlPort := freeTCPPort(t)
	orchPort := freeTCPPort(t)

	proxyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", proxyCtrlPort)
	lobbyCtrlAddr := fmt.Sprintf("127.0.0.1:%d", lobbyCtrlPort)
	proxyAddr := fmt.Sprintf("127.0.0.1:%d", proxyExtPort)
	proxyURL := fmt.Sprintf("http://127.0.0.1:%d", proxyExtPort)
	lobbyAddr := fmt.Sprintf("127.0.0.1:%d", lobbyPort)
	mainAddr := fmt.Sprintf("127.0.0.1:%d", mainPort)
	idKeyPath := filepath.Join(tmp, "standby_id.pem")

	var wakeTriggered atomic.Bool
	wakeCh := make(chan struct{}, 1)
	orchMux := http.NewServeMux()
	orchMux.HandleFunc("/api/v1/wake", func(w http.ResponseWriter, r *http.Request) {
		if !ipc.Authorize(r, token) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		if wakeTriggered.CompareAndSwap(false, true) {
			close(wakeCh)
		}
		ipc.WriteJSON(w, http.StatusOK, map[string]any{"ok": true})
	})
	orchLn, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", orchPort))
	if err != nil {
		t.Fatalf("listen mock orchestrator: %v", err)
	}
	orchSrv := &http.Server{Handler: orchMux}
	go func() { _ = orchSrv.Serve(orchLn) }()
	defer orchSrv.Close()

	lobbyCfgPath := filepath.Join(tmp, "standby_lobby.json")
	writeJSON(t, lobbyCfgPath, lobby.Config{
		ServerName:           "Lobby Standby Unificado",
		ListenAddr:           lobbyAddr,
		NetherNetAddr:        lobbyAddr,
		NetherNetUDPPort:     lobbyWebRTCPort,
		IdentityKeyPath:      idKeyPath,
		ControlAddr:          lobbyCtrlAddr,
		IPCToken:             token,
		XboxAuth:             false,
		MaxPlayers:           8,
		FallbackTransferHost: "127.0.0.1",
		FallbackTransferPort: proxyExtPort,
		WelcomeTitle:         "Bem-vindo!",
		WelcomeSubtitle:      "Lobby Unificado",
		InitialBossBarText:   "Carregando...",
		ShowBossBar:          true,
		WaitingMessages:      []string{"Iniciando mundo..."},
	})

	proxyCfgPath := filepath.Join(tmp, "standby_proxy.json")
	writeJSON(t, proxyCfgPath, proxy.Config{
		ListenHost:          "127.0.0.1",
		ExternalPort:        proxyExtPort,
		LobbyAddr:           lobbyAddr,
		MainAddr:            mainAddr,
		LobbyWebRTCAddr:     fmt.Sprintf("127.0.0.1:%d", lobbyWebRTCPort),
		ControlAddr:         proxyCtrlAddr,
		OrchestratorWakeURL: fmt.Sprintf("http://127.0.0.1:%d/api/v1/wake", orchPort),
		IPCToken:            token,
		InitialTarget:       "lobby",
		EnableTCP:           true,
	})

	ctx, cancel := context.WithCancel(context.Background())
	doneCh := make(chan error, 1)
	go func() {
		doneCh <- standby.Run(ctx, lobbyCfgPath, proxyCfgPath)
	}()
	defer func() {
		cancel()
		<-doneCh
	}()

	waitForHTTP(t, "http://"+lobbyCtrlAddr+"/players", token)
	waitForHTTP(t, "http://"+proxyCtrlAddr+"/status", token)

	joinResp, err := http.Get(proxyURL + "/v1/join")
	if err != nil {
		t.Fatalf("GET /v1/join on unified standby failed: %v", err)
	}
	_ = joinResp.Body.Close()
	if joinResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK from /v1/join, got %d", joinResp.StatusCode)
	}

	dialer := minecraft.Dialer{
		ErrorLog:             nil,
		DownloadResourcePack: func(_ uuid.UUID, _ string, _, _ int) bool { return false },
	}
	conn, err := dialer.Dial("raknet", proxyAddr)
	if err != nil {
		t.Fatalf("dial unified standby proxy->lobby failed: %v", err)
	}
	defer conn.Close()
	if err := conn.DoSpawn(); err != nil {
		t.Fatalf("spawn in unified standby lobby failed: %v", err)
	}

	select {
	case <-wakeCh:
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for unified standby wake signal")
	}
}
