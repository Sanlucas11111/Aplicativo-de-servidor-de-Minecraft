package com.minehost.bedrock.core.orchestrator

import android.content.Context
import com.minehost.bedrock.core.common.FileLogger
import com.minehost.bedrock.core.common.HashUtils
import com.minehost.bedrock.core.database.ActivityEventDao
import com.minehost.bedrock.core.database.ActivityEventEntity
import com.minehost.bedrock.core.database.MineHostPreferences
import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.LobbyConfig
import com.minehost.bedrock.core.model.NativePluginsConfig
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ProxyTarget
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TransportMode
import com.minehost.bedrock.core.network.BedrockConnectionVerifier
import com.minehost.bedrock.core.network.NetworkUtils
import com.minehost.bedrock.core.network.TunnelController
import com.minehost.bedrock.core.runtime.HardwareTelemetryMonitor
import com.minehost.bedrock.core.runtime.ManagedProcess
import com.minehost.bedrock.core.runtime.NativeBinaryLocator
import com.minehost.bedrock.core.server.AddonAndPluginManager
import com.minehost.bedrock.core.server.BackupManager
import com.minehost.bedrock.core.server.ServerStorageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
private data class LobbyPlayersResponse(
    val count: Int = 0,
    val players: List<String> = emptyList()
)

class DualServerOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val layout: ServerStorageLayout,
    private val preferences: MineHostPreferences,
    private val locator: NativeBinaryLocator,
    private val telemetryMonitor: HardwareTelemetryMonitor,
    private val tunnelController: TunnelController,
    private val addonManager: AddonAndPluginManager,
    private val activityDao: ActivityEventDao,
    private val logger: FileLogger,
    private val backupManager: BackupManager? = null
) {
    companion object {
        private const val PROXY_CTRL_ADDR = "127.0.0.1:28990"
        private const val ORCH_HTTP_PORT = 28991
        private const val LOBBY_CTRL_ADDR = "127.0.0.1:28992"
        private const val MAIN_CTRL_ADDR = "127.0.0.1:28993"
    }

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val lifecycleMutex = Mutex()
    private val ipcToken = HashUtils.randomToken(20)

    val proxyProcess = ManagedProcess("proxy", context, logger, scope)
    val lobbyProcess = ManagedProcess("lobby", context, logger, scope)
    val mainProcess = ManagedProcess("main", context, logger, scope)

    private val _snapshot = MutableStateFlow(HostingSnapshot())
    val snapshot: StateFlow<HostingSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var activeProfile: ServerProfile = ServerProfile()

    @Volatile
    private var activeLobby: LobbyConfig = LobbyConfig()

    @Volatile
    private var activePolicy: AutomationPolicy = AutomationPolicy()

    private var ipcSocket: ServerSocket? = null
    private var governanceJob: Job? = null
    private val explicitHostingStop = AtomicBoolean(false)
    private val explicitMainStop = AtomicBoolean(false)
    private var hostingStartedAtMs: Long = 0L
    private var mainStartedAtMs: Long = 0L
    private var lastIdleStartMs: Long = 0L
    @Volatile
    private var lastPhasePercentSent = -1

    @Volatile
    private var lastScheduledRestartAtMs: Long = 0L

    @Volatile
    private var lastMainFatalLine: String? = null

    fun updateActiveSettings(
        profile: ServerProfile,
        lobby: LobbyConfig,
        policy: AutomationPolicy,
        plugins: NativePluginsConfig
    ) {
        activeProfile = profile
        activeLobby = lobby
        activePolicy = policy
        addonManager.writeNativePluginsConfig(plugins)
        _snapshot.update { it.copy(maxPlayers = profile.maxPlayers) }
    }

    suspend fun startHosting(
        profile: ServerProfile,
        lobby: LobbyConfig,
        policy: AutomationPolicy,
        plugins: NativePluginsConfig
    ) = lifecycleMutex.withLock {
        updateActiveSettings(profile, lobby, policy, plugins)
        val bin = locator.engineBinary()
        if (bin == null) {
            recordEvent("ERROR", "Motor nativo ausente", "libminehost_engine.so não encontrado em ${locator.nativeDirPath()}", isWarning = true)
            _snapshot.update { it.copy(lastError = "Motor nativo libminehost_engine.so não encontrado.") }
            return@withLock
        }

        layout.ensureDirectories()
        explicitHostingStop.set(false)
        hostingStartedAtMs = System.currentTimeMillis()

        startLocalIpcServer()
        startLobbyInternal(bin, profile, lobby)
        val lobbyUp = waitForLocalHttp("http://$LOBBY_CTRL_ADDR/players", 10_000)
        if (!lobbyUp) {
            _snapshot.update { it.copy(lobbyState = ProcessState.ERROR, lastError = "Falha ao iniciar servidor Lobby.") }
            recordEvent("ERROR", "Falha no Lobby", "Lobby não respondeu na porta de controle.", isWarning = true)
            return@withLock
        }
        _snapshot.update { it.copy(lobbyState = ProcessState.ONLINE, hostingActive = true, lastError = null) }

        startProxyInternal(bin, profile, policy, initialTarget = "lobby")
        val proxyUp = waitForLocalHttp("http://$PROXY_CTRL_ADDR/status", 10_000)
        if (!proxyUp) {
            _snapshot.update { it.copy(proxyState = ProcessState.ERROR, lastError = "Falha ao iniciar Proxy Bedrock.") }
            recordEvent("ERROR", "Falha no Proxy", "Proxy não respondeu na porta de controle.", isWarning = true)
            return@withLock
        }
        _snapshot.update { it.copy(proxyState = ProcessState.ONLINE, proxyTarget = ProxyTarget.LOBBY, hostingActive = true) }

        val tunnelCfg = preferences.currentTunnel()
        tunnelController.start(tunnelCfg, profile.externalPort)

        startGovernanceLoop()
        recordEvent("HOSTING", "Modo Hospedagem Ativo", "Proxy (porta ${profile.externalPort}) e Lobby de Espera prontos. Servidor principal em standby (0 MB RAM).")
    }

    suspend fun startMainServer(triggerSource: String = "Manual") {
        lifecycleMutex.withLock {
            startMainInternal(triggerSource)
        }
    }

    private suspend fun startMainInternal(triggerSource: String) {
        val state = _snapshot.value.mainState
        if (state == ProcessState.STARTING || state == ProcessState.ONLINE) return

        val bin = locator.engineBinary() ?: return
        val profile = activeProfile
        val lobby = activeLobby
        val policy = activePolicy
        val telem = telemetryMonitor.telemetry.value

        if (triggerSource.startsWith("Auto")) {
            val (allowed, reason) = OrchestratorPolicy.canAutoWake(policy, telem.isCharging, telem.batteryTempCelsius)
            if (!allowed) {
                if (reason != null) {
                    pushLobbyProgress("BLOCKED", 5, reason, "Aguardando...", reason)
                    recordEvent("POWER", "Auto-start bloqueado", reason, isWarning = true)
                }
                return
            }
        }

        layout.ensureDirectories()
        explicitMainStop.set(false)
        lastPhasePercentSent = -1
        lastMainFatalLine = null
        lastIdleStartMs = 0L
        mainStartedAtMs = System.currentTimeMillis()
        lastScheduledRestartAtMs = mainStartedAtMs

        _snapshot.update {
            it.copy(
                mainState = ProcessState.STARTING,
                mainBootPhase = "Iniciando ambiente...",
                mainBootPercent = 10,
                lastError = null
            )
        }
        recordEvent("MAIN", "Iniciando Servidor Principal", "Gatilho: $triggerSource (RAM máx ${profile.ramLimitMb} MB)")
        pushLobbyProgress("STARTING", 10, lobby.waitingMessages.firstOrNull() ?: "Iniciando servidor...", "Iniciando Mundo", "Aguarde alguns instantes...")

        val cfgFile = File(layout.serverDir, "server_runtime.json")
        val identityKey = File(layout.keysDir, "server_identity_key.pem").absolutePath
        val netherEnabled = profile.transportMode != TransportMode.RAKNET
        val netherAddr = if (netherEnabled) "127.0.0.1:${profile.mainPort}" else ""
        val netherUdp = if (netherEnabled) profile.mainPort + 100 else 0
        val discAddr = "127.0.0.1:${profile.mainPort + 200}"
        val wire = ServerWireConfig(
            server_name = profile.motd.ifBlank { profile.name },
            listen_addr = "127.0.0.1:${profile.mainPort}",
            nethernet_addr = netherAddr,
            nethernet_udp_port = netherUdp,
            discovery_addr = discAddr,
            identity_key_path = identityKey,
            control_addr = MAIN_CTRL_ADDR,
            ipc_token = ipcToken,
            world_dir = layout.resolveWorldDir(profile.activeWorldFolder).absolutePath,
            players_dir = layout.playersDir.absolutePath,
            config_dir = layout.configDir.absolutePath,
            plugins_dir = layout.pluginsDir.absolutePath,
            addons_dir = layout.addonsDir.absolutePath,
            max_players = profile.maxPlayers,
            chunk_radius = profile.chunkRadius,
            xbox_auth = profile.xboxAuthRequired,
            whitelist_enabled = profile.whitelistEnabled,
            gamemode = profile.gamemode.wireValue,
            difficulty = profile.difficulty.wireValue,
            world_type = profile.worldType.wireValue,
            seed = profile.seed,
            generate_structures = profile.generateStructures,
            resources_required = profile.resourcesRequired,
            gamerules = GamerulesWire(
                pvp = profile.gamerules.pvp,
                keep_inventory = profile.gamerules.keepInventory,
                do_daylight_cycle = profile.gamerules.doDaylightCycle,
                do_weather_cycle = profile.gamerules.doWeatherCycle,
                mob_griefing = profile.gamerules.mobGriefing,
                natural_regeneration = profile.gamerules.naturalRegeneration,
                show_coordinates = profile.gamerules.showCoordinates
            ),
            max_ram_mb = profile.ramLimitMb,
            minecraft_version = profile.minecraftVersion.wireValue
        )
        cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)

        mainProcess.start(
            binary = bin,
            args = listOf("server", "--config", cfgFile.absolutePath),
            workDir = layout.rootDir,
            maxRamMb = profile.ramLimitMb,
            logFile = File(layout.logsDir, "latest.log"),
            onLine = { line ->
                handleMainStdoutLine(line)
            },
            onExit = { code ->
                val wasExplicit = explicitMainStop.getAndSet(false)
                val fatalDetail = lastMainFatalLine
                val errSummary = when {
                    !wasExplicit && code != 0 && !fatalDetail.isNullOrBlank() -> fatalDetail
                    !wasExplicit && code != 0 -> "Servidor encerrado com erro ($code). Veja o Console."
                    else -> null
                }
                _snapshot.update {
                    it.copy(
                        mainState = if (!wasExplicit && code != 0) ProcessState.ERROR else ProcessState.STOPPED,
                        mainPlayers = emptyList(),
                        mainBootPhase = if (!wasExplicit && code != 0) "Erro ($code)" else "Desligado",
                        mainBootPercent = 0,
                        proxyTarget = ProxyTarget.LOBBY,
                        lastError = errSummary ?: it.lastError
                    )
                }
                scope.launch {
                    postLocalJson("http://$PROXY_CTRL_ADDR/route", """{"target":"lobby"}""")
                    if (!wasExplicit && code != 0) {
                        recordEvent("CRASH", "Servidor Principal caiu (código $code)", fatalDetail ?: "Verifique o console/logs.", isWarning = true)
                        if (activePolicy.autoRestartOnCrash && _snapshot.value.hostingActive) {
                            delay(2500)
                            startMainServer("Auto-Recuperação pós-falha")
                        }
                    }
                }
            }
        )
    }

    private fun handleMainStdoutLine(line: String) {
        if (line.startsWith("[MINEHOST_FATAL]") || line.contains("[ERRO]") || line.contains("level=ERROR")) {
            lastMainFatalLine = line.removePrefix("[MINEHOST_FATAL]").trim()
        }
        if (line.startsWith("[MINEHOST_PHASE] ")) {
            val parts = line.removePrefix("[MINEHOST_PHASE] ").trim().split(" ", limit = 2)
            val pct = parts.firstOrNull()?.toIntOrNull() ?: 25
            val label = parts.getOrNull(1) ?: "PREPARING"
            val ptLabel = when (label) {
                "PREPARING_ENV" -> "Preparando o ambiente..."
                "LOADING_WORLD" -> "Carregando o mundo..."
                "LOADING_ADDONS" -> "Carregando addons e plugins..."
                "BINDING_NETWORK" -> "Quase tudo pronto! Abrindo rede..."
                else -> label
            }
            _snapshot.update { it.copy(mainBootPhase = ptLabel, mainBootPercent = pct) }
            if (pct != lastPhasePercentSent) {
                lastPhasePercentSent = pct
                val msg = OrchestratorPolicy.messageForBootPercent(activeLobby, pct)
                scope.launch {
                    pushLobbyProgress(label, pct, msg, "", "")
                }
            }
        } else if (line.startsWith("[MINEHOST_READY]")) {
            scope.launch {
                confirmMainReadyAndTransfer()
            }
        }
    }

    private suspend fun confirmMainReadyAndTransfer() {
        val mainPort = activeProfile.mainPort
        val probe = BedrockConnectionVerifier.probe("127.0.0.1", mainPort, timeoutMs = 2500)
        if (!probe.reachable) {
            logger.warn("orchestrator", "Main emitted READY, retrying RakNet probe: ${probe.error}")
            delay(500)
            val retry = BedrockConnectionVerifier.probe("127.0.0.1", mainPort, timeoutMs = 2500)
            if (!retry.reachable) {
                recordEvent("ERROR", "Falha na verificação do Servidor Principal", retry.error ?: "Sem resposta RakNet", isWarning = true)
                return
            }
        }

        _snapshot.update {
            it.copy(
                mainState = ProcessState.ONLINE,
                mainBootPhase = "Online",
                mainBootPercent = 100
            )
        }
        pushLobbyProgress("READY", 100, "Servidor pronto! Transferindo você agora...", "Tudo pronto!", "Entrando no mundo...")
        delay(350)

        postLocalJson("http://$PROXY_CTRL_ADDR/route", """{"target":"main"}""")
        _snapshot.update { it.copy(proxyTarget = ProxyTarget.MAIN) }

        val fbHost = NetworkUtils.detectLocalAddresses().preferredIp
        val transferBody = """{"fallback_host":"$fbHost","fallback_port":${activeProfile.externalPort},"message":"§aConectando ao servidor principal!"}"""
        postLocalJson("http://$LOBBY_CTRL_ADDR/transfer-all", transferBody)

        recordEvent("MAIN", "Servidor Principal Online", "Verificado em ${probe.latencyMs}ms. Jogadores transferidos do Lobby.")
    }

    suspend fun stopMainServer(reason: String = "Desligado pelo usuário") = lifecycleMutex.withLock {
        stopMainInternal(reason)
    }

    private suspend fun stopMainInternal(reason: String) {
        if (_snapshot.value.mainState == ProcessState.STOPPED) return
        explicitMainStop.set(true)
        _snapshot.update { it.copy(mainState = ProcessState.STOPPING, mainBootPhase = "Salvando mundo...") }
        postLocalJson("http://$PROXY_CTRL_ADDR/route", """{"target":"lobby"}""")
        _snapshot.update { it.copy(proxyTarget = ProxyTarget.LOBBY) }
        postLocalJson("http://$MAIN_CTRL_ADDR/graceful-stop", "{}")
        delay(1200)
        mainProcess.stopSync(timeoutSeconds = 6)
        if (activePolicy.autoBackupOnStop) {
            val bm = backupManager
            val wDir = layout.resolveWorldDir(activeProfile.activeWorldFolder)
            if (bm != null && wDir.exists() && (wDir.listFiles()?.isNotEmpty() == true)) {
                runCatching {
                    val rec = bm.createBackup(activeProfile.activeWorldFolder, isAutomatic = true)
                    recordEvent("BACKUP", "Backup Automático ao Desligar", "${rec.fileName} (${rec.sizeBytes / 1024} KB)")
                }
            }
        }
        _snapshot.update {
            it.copy(
                mainState = ProcessState.STOPPED,
                mainPlayers = emptyList(),
                mainBootPhase = "Desligado",
                mainBootPercent = 0
            )
        }
        recordEvent("MAIN", "Servidor Principal Desligado", reason)
    }

    suspend fun restartMainServer() = lifecycleMutex.withLock {
        stopMainInternal("Reinicialização solicitada")
        delay(400)
        startMainInternal("Reinício")
    }

    suspend fun stopAllHosting() = lifecycleMutex.withLock {
        explicitHostingStop.set(true)
        explicitMainStop.set(true)
        governanceJob?.cancel()
        stopMainInternal("Encerramento total da hospedagem")
        tunnelController.stop()
        proxyProcess.stopSync(4)
        lobbyProcess.stopSync(4)
        runCatching { ipcSocket?.close() }
        ipcSocket = null
        _snapshot.value = HostingSnapshot()
        recordEvent("HOSTING", "Hospedagem Encerrada", "Proxy, Lobby e Servidor Principal desligados.")
    }

    suspend fun restartLobby() = lifecycleMutex.withLock {
        val bin = locator.engineBinary() ?: return@withLock
        lobbyProcess.stopSync(4)
        startLobbyInternal(bin, activeProfile, activeLobby)
        waitForLocalHttp("http://$LOBBY_CTRL_ADDR/players", 8_000)
        _snapshot.update { it.copy(lobbyState = ProcessState.ONLINE) }
        recordEvent("LOBBY", "Lobby Reiniciado", "Configurações de mensagens atualizadas.")
    }

    suspend fun sendTestProgressToLobby() {
        val lobby = activeLobby
        for ((index, msg) in lobby.waitingMessages.withIndex()) {
            val pct = ((index + 1) * 100 / lobby.waitingMessages.size.coerceAtLeast(1)).coerceIn(10, 98)
            pushLobbyProgress("TEST", pct, msg, lobby.welcomeTitle, msg)
            delay(900)
        }
    }

    suspend fun sendConsoleCommand(target: String, command: String): Boolean {
        return when (target) {
            "main" -> mainProcess.sendCommand(command)
            "lobby" -> lobbyProcess.sendCommand(command)
            "proxy" -> proxyProcess.sendCommand(command)
            else -> false
        }
    }

    private fun startLobbyInternal(bin: File, profile: ServerProfile, lobby: LobbyConfig) {
        layout.ensureDirectories()
        _snapshot.update { it.copy(lobbyState = ProcessState.STARTING) }
        val cfgFile = File(layout.serverDir, "lobby_runtime.json")
        val fbHost = NetworkUtils.detectLocalAddresses().preferredIp
        val netherEnabled = profile.transportMode != TransportMode.RAKNET
        val netherAddr = if (netherEnabled) "127.0.0.1:${profile.lobbyPort}" else ""
        val netherUdp = if (netherEnabled) profile.lobbyPort + 100 else 0
        val discAddr = "127.0.0.1:${profile.lobbyPort + 200}"
        val wire = LobbyWireConfig(
            server_name = lobby.serverName,
            listen_addr = "127.0.0.1:${profile.lobbyPort}",
            nethernet_addr = netherAddr,
            nethernet_udp_port = netherUdp,
            discovery_addr = discAddr,
            identity_key_path = File(layout.keysDir, "server_identity_key.pem").absolutePath,
            control_addr = LOBBY_CTRL_ADDR,
            ipc_token = ipcToken,
            xbox_auth = profile.xboxAuthRequired,
            max_players = 16,
            fallback_transfer_host = fbHost,
            fallback_transfer_port = profile.externalPort,
            welcome_title = lobby.welcomeTitle,
            welcome_subtitle = lobby.welcomeSubtitle,
            initial_bossbar_text = lobby.initialBossBarText,
            show_bossbar = lobby.showBossBar,
            waiting_messages = lobby.waitingMessages,
            max_ram_mb = 44,
            minecraft_version = profile.minecraftVersion.wireValue
        )
        cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)
        lobbyProcess.start(
            binary = bin,
            args = listOf("lobby", "--config", cfgFile.absolutePath),
            workDir = layout.rootDir,
            maxRamMb = 44,
            logFile = File(layout.logsDir, "lobby.log"),
            onExit = { code ->
                if (!explicitHostingStop.get() && code != 0) {
                    _snapshot.update { it.copy(lobbyState = ProcessState.ERROR) }
                    scope.launch {
                        recordEvent("CRASH", "Lobby caiu (código $code)", "Tentando reiniciar automaticamente...", isWarning = true)
                        if (activePolicy.autoRestartOnCrash && _snapshot.value.hostingActive) {
                            delay(2000)
                            startLobbyInternal(bin, activeProfile, activeLobby)
                        }
                    }
                } else {
                    _snapshot.update { it.copy(lobbyState = ProcessState.STOPPED, lobbyPlayers = emptyList()) }
                }
            }
        )
    }

    private fun startProxyInternal(bin: File, profile: ServerProfile, policy: AutomationPolicy, initialTarget: String) {
        layout.ensureDirectories()
        _snapshot.update { it.copy(proxyState = ProcessState.STARTING) }
        val cfgFile = File(layout.serverDir, "proxy_runtime.json")
        val netherEnabled = profile.transportMode != TransportMode.RAKNET
        val wire = ProxyWireConfig(
            listen_host = "0.0.0.0",
            external_port = profile.externalPort,
            lobby_addr = "127.0.0.1:${profile.lobbyPort}",
            main_addr = "127.0.0.1:${profile.mainPort}",
            lobby_webrtc_addr = if (netherEnabled) "127.0.0.1:${profile.lobbyPort + 100}" else "",
            main_webrtc_addr = if (netherEnabled) "127.0.0.1:${profile.mainPort + 100}" else "",
            enable_lan_discovery = true,
            discovery_port = 7551,
            lobby_discovery_addr = "127.0.0.1:${profile.lobbyPort + 200}",
            main_discovery_addr = "127.0.0.1:${profile.mainPort + 200}",
            control_addr = PROXY_CTRL_ADDR,
            orchestrator_wake_url = "http://127.0.0.1:$ORCH_HTTP_PORT/api/v1/wake",
            ipc_token = ipcToken,
            initial_target = initialTarget,
            wake_on_ping = policy.wakeOnPing,
            enable_tcp = netherEnabled,
            advertised_protocol = profile.minecraftVersion.protocolId,
            advertised_version = profile.minecraftVersion.advertisedVersion,
            max_ram_mb = 28
        )
        cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)
        proxyProcess.start(
            binary = bin,
            args = listOf("proxy", "--config", cfgFile.absolutePath),
            workDir = layout.rootDir,
            maxRamMb = 28,
            logFile = File(layout.logsDir, "proxy.log"),
            onExit = { code ->
                if (!explicitHostingStop.get() && code != 0) {
                    _snapshot.update { it.copy(proxyState = ProcessState.ERROR) }
                    scope.launch {
                        recordEvent("CRASH", "Proxy caiu (código $code)", "Reiniciando Proxy...", isWarning = true)
                        if (activePolicy.autoRestartOnCrash && _snapshot.value.hostingActive) {
                            delay(2000)
                            val tgt = if (_snapshot.value.mainState == ProcessState.ONLINE) "main" else "lobby"
                            startProxyInternal(bin, activeProfile, activePolicy, tgt)
                        }
                    }
                } else {
                    _snapshot.update { it.copy(proxyState = ProcessState.STOPPED) }
                }
            }
        )
    }

    private fun startLocalIpcServer() {
        runCatching { ipcSocket?.close() }
        val ss = ServerSocket(ORCH_HTTP_PORT, 16, InetAddress.getByName("127.0.0.1"))
        ipcSocket = ss
        scope.launch(Dispatchers.IO) {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch {
                    client.use { sock ->
                        sock.soTimeout = 2500
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine() ?: return@use
                        var tokenHeader = ""
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isBlank()) break
                            val idx = h.indexOf(':')
                            if (idx > 0) {
                                val k = h.substring(0, idx).trim()
                                val v = h.substring(idx + 1).trim()
                                if (k.equals("X-MineHost-Token", ignoreCase = true)) tokenHeader = v
                            }
                        }
                        val resp = if (tokenHeader != ipcToken) {
                            "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n"
                        } else if (requestLine.startsWith("POST /api/v1/wake")) {
                            scope.launch { startMainServer("Auto-Wake (Jogador entrou no Lobby)") }
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"ok\":true}"
                        } else {
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"ok\":true}"
                        }
                        sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        sock.getOutputStream().flush()
                    }
                }
            }
        }
    }

    private fun startGovernanceLoop() {
        governanceJob?.cancel()
        governanceJob = scope.launch(Dispatchers.IO) {
            while (isActive && !explicitHostingStop.get()) {
                delay(4000)
                telemetryMonitor.updateProcessRss(
                    proxyMb = proxyProcess.metrics.value.rss_mb,
                    lobbyMb = lobbyProcess.metrics.value.rss_mb,
                    mainMb = mainProcess.metrics.value.rss_mb
                )

                val lobbyPlayers = fetchPlayersList("http://$LOBBY_CTRL_ADDR/players", "players")
                val snap = _snapshot.value
                val mainPlayers = if (snap.mainState == ProcessState.ONLINE) {
                    fetchPlayersList("http://$MAIN_CTRL_ADDR/status", "players")
                } else {
                    emptyList()
                }

                val now = System.currentTimeMillis()
                val uptimeSec = if (hostingStartedAtMs > 0) (now - hostingStartedAtMs) / 1000L else 0L

                var idleSec = 0L
                if (snap.mainState == ProcessState.ONLINE) {
                    if (mainPlayers.isEmpty()) {
                        if (lastIdleStartMs == 0L) lastIdleStartMs = now
                        idleSec = (now - lastIdleStartMs) / 1000L
                    } else {
                        lastIdleStartMs = 0L
                    }
                } else {
                    lastIdleStartMs = 0L
                }

                _snapshot.update {
                    it.copy(
                        lobbyPlayers = lobbyPlayers,
                        mainPlayers = mainPlayers,
                        uptimeSeconds = uptimeSec,
                        emptyIdleSeconds = idleSec
                    )
                }

                val policy = activePolicy
                val temp = telemetryMonitor.telemetry.value.batteryTempCelsius
                if (snap.mainState == ProcessState.ONLINE) {
                    if (OrchestratorPolicy.shouldPauseForThermal(policy, temp)) {
                        recordEvent("THERMAL", "Proteção Térmica Acionada (${temp}°C)", "Salvando mundo e hibernando Servidor Principal.", isWarning = true)
                        stopMainServer("Proteção térmica (${temp}°C)")
                    } else if (OrchestratorPolicy.shouldAutoStopForIdle(policy, mainPlayers.size, idleSec)) {
                        recordEvent("POWER", "Desligamento Automático por Ociosidade", "Sem jogadores por ${policy.autoStopIdleMinutes} min. Lobby mantido ativo.")
                        stopMainServer("Ociosidade (${policy.autoStopIdleMinutes} min sem jogadores)")
                    } else if (policy.scheduledRestartMinutes > 0 &&
                        (now - lastScheduledRestartAtMs) >= policy.scheduledRestartMinutes * 60_000L
                    ) {
                        recordEvent("SCHEDULE", "Reinicialização Programada", "Reiniciando Servidor Principal conforme agenda.")
                        restartMainServer()
                    }
                }
            }
        }
    }

    private suspend fun pushLobbyProgress(phase: String, percent: Int, chatMsg: String, title: String, subtitle: String) {
        val payload = json.encodeToString(
            mapOf(
                "phase" to phase,
                "percent" to percent.toString(),
                "chat_message" to chatMsg,
                "title" to title,
                "subtitle" to subtitle,
                "action_bar" to chatMsg
            )
        )
        // Build numeric percent JSON cleanly
        val properJson = """{"phase":${json.encodeToString(phase)},"percent":$percent,"chat_message":${json.encodeToString(chatMsg)},"title":${json.encodeToString(title)},"subtitle":${json.encodeToString(subtitle)},"action_bar":${json.encodeToString(chatMsg)}}"""
        postLocalJson("http://$LOBBY_CTRL_ADDR/progress", properJson)
    }

    private suspend fun fetchPlayersList(urlStr: String, arrayKey: String): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000
                readTimeout = 1000
                setRequestProperty("X-MineHost-Token", ipcToken)
            }
            if (conn.responseCode !in 200..299) return@runCatching emptyList()
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val obj = json.parseToJsonElement(text).jsonObject
            obj[arrayKey]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private suspend fun postLocalJson(urlStr: String, body: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 1500
                readTimeout = 1500
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-MineHost-Token", ipcToken)
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299
        }.getOrDefault(false)
    }

    suspend fun initializeWorldOnDisk(profile: ServerProfile, targetWorldFolder: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bin = locator.engineBinary()
                    ?: error("Motor nativo libminehost_engine.so não encontrado.")
                layout.ensureDirectories()
                val cfgFile = File(layout.serverDir, "world_init.json")
                val wire = ServerWireConfig(
                    server_name = profile.motd.ifBlank { profile.name },
                    listen_addr = "127.0.0.1:${profile.mainPort}",
                    control_addr = MAIN_CTRL_ADDR,
                    ipc_token = ipcToken,
                    world_dir = layout.resolveWorldDir(targetWorldFolder).absolutePath,
                    players_dir = layout.playersDir.absolutePath,
                    config_dir = layout.configDir.absolutePath,
                    plugins_dir = layout.pluginsDir.absolutePath,
                    addons_dir = layout.addonsDir.absolutePath,
                    max_players = profile.maxPlayers,
                    chunk_radius = profile.chunkRadius,
                    xbox_auth = false,
                    gamemode = profile.gamemode.wireValue,
                    difficulty = profile.difficulty.wireValue,
                    world_type = profile.worldType.wireValue,
                    seed = profile.seed,
                    generate_structures = profile.generateStructures,
                    gamerules = GamerulesWire(
                        pvp = profile.gamerules.pvp,
                        keep_inventory = profile.gamerules.keepInventory,
                        do_daylight_cycle = profile.gamerules.doDaylightCycle,
                        do_weather_cycle = profile.gamerules.doWeatherCycle,
                        mob_griefing = profile.gamerules.mobGriefing,
                        natural_regeneration = profile.gamerules.naturalRegeneration,
                        show_coordinates = profile.gamerules.showCoordinates
                    ),
                    max_ram_mb = 256,
                    minecraft_version = profile.minecraftVersion.wireValue
                )
                cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)
                val proc = ProcessBuilder(bin.absolutePath, "init-world", "--config", cfgFile.absolutePath).apply {
                    directory(layout.rootDir)
                    redirectErrorStream(true)
                    environment()["HOME"] = layout.rootDir.absolutePath
                    environment()["MINEHOST_MAX_RAM_MB"] = "256"
                    environment()["GOGC"] = "75"
                }.start()
                val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val finished = proc.waitFor(25, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    error("Tempo esgotado ao gerar mundo LevelDB.")
                }
                if (proc.exitValue() != 0) {
                    error("init-world falhou (${proc.exitValue()}): ${out.takeLast(300)}")
                }
            }
        }

    suspend fun restartProxyOnPortChange(profile: ServerProfile) = lifecycleMutex.withLock {
        if (!_snapshot.value.hostingActive) return@withLock
        val bin = locator.engineBinary() ?: return@withLock
        activeProfile = profile
        val tgt = if (_snapshot.value.mainState == ProcessState.ONLINE) "main" else "lobby"
        proxyProcess.stopSync(4)
        startProxyInternal(bin, profile, activePolicy, tgt)
        waitForLocalHttp("http://$PROXY_CTRL_ADDR/status", 8_000)
        tunnelController.start(preferences.currentTunnel(), profile.externalPort)
        recordEvent("PORT", "Porta Fixa Atualizada (${profile.externalPort})", "Proxy e túnel atualizados para porta ${profile.externalPort}.")
    }

    private suspend fun waitForLocalHttp(urlStr: String, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 500
                    readTimeout = 500
                    setRequestProperty("X-MineHost-Token", ipcToken)
                }
                conn.responseCode in 200..299
            }.getOrDefault(false)
            if (ok) return@withContext true
            delay(150)
        }
        false
    }

    private suspend fun recordEvent(category: String, title: String, detail: String, isWarning: Boolean = false) {
        runCatching {
            activityDao.insert(
                ActivityEventEntity(
                    timestampMs = System.currentTimeMillis(),
                    category = category,
                    title = title,
                    detail = detail,
                    isWarning = isWarning
                )
            )
        }
    }
}
