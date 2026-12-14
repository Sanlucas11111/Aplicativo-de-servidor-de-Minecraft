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
    @Volatile
    private var orchHttpPort: Int = 28991
    @Volatile
    private var proxyCtrlAddr: String = "127.0.0.1:28990"
    @Volatile
    private var lobbyCtrlAddr: String = "127.0.0.1:28992"
    @Volatile
    private var mainCtrlAddr: String = "127.0.0.1:28993"

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val lifecycleMutex = Mutex()
    private val ipcToken = HashUtils.randomToken(20)

    val proxyProcess = ManagedProcess("proxy", context, logger, scope, onMetricsUpdate = { syncTelemetryRss() })
    val lobbyProcess = ManagedProcess("lobby", context, logger, scope, onMetricsUpdate = { syncTelemetryRss() })
    val standbyProcess = ManagedProcess("standby", context, logger, scope, onMetricsUpdate = { syncTelemetryRss() })
    val mainProcess = ManagedProcess("main", context, logger, scope, onMetricsUpdate = { syncTelemetryRss() })

    private fun allocateLoopbackPort(fallback: Int): Int =
        runCatching { ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).use { it.localPort } }
            .getOrDefault(fallback)

    private fun syncTelemetryRss() {
        val standbyRss = standbyProcess.metrics.value.rss_mb
        val proxyRss = if (standbyProcess.isRunning.value) 0f else proxyProcess.metrics.value.rss_mb
        val lobbyRss = if (standbyProcess.isRunning.value) standbyRss else lobbyProcess.metrics.value.rss_mb
        telemetryMonitor.updateProcessRss(
            proxyMb = proxyRss,
            lobbyMb = lobbyRss,
            mainMb = mainProcess.metrics.value.rss_mb
        )
    }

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
        try {
            updateActiveSettings(profile, lobby, policy, plugins)
            val bin = locator.engineBinary()
            if (bin == null) {
                recordEvent("ERROR", "Motor nativo ausente", "libminehost_engine.so não encontrado em ${locator.nativeDirPath()}", isWarning = true)
                _snapshot.update { it.copy(lobbyState = ProcessState.ERROR, proxyState = ProcessState.ERROR, lastError = "Motor nativo libminehost_engine.so não encontrado.") }
                return@withLock
            }

            layout.ensureDirectories()
            explicitHostingStop.set(false)
            standbyProcess.stopSync(2)
            proxyProcess.stopSync(2)
            lobbyProcess.stopSync(2)
            val killedOrphans = ManagedProcess.killOrphanedEngineProcesses(logger)
            if (killedOrphans > 0) {
                delay(250)
            }

            lobbyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28992)}"
            proxyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28990)}"
            mainCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28993)}"
            startLocalIpcServer()

            val requestedPort = profile.externalPort.coerceIn(1024, 65535)
            val requestedFree = withContext(Dispatchers.IO) {
                NetworkUtils.isUdpPortAvailable(requestedPort) && NetworkUtils.isTcpPortAvailable(requestedPort)
            }
            var activePort = requestedPort
            var fallbackNotice: String? = null
            if (!requestedFree) {
                val alt = withContext(Dispatchers.IO) { NetworkUtils.findNextFreePort(19135) }
                if (alt != requestedPort) {
                    activePort = alt
                    fallbackNotice = "Porta $requestedPort ocupada neste celular (ex: Minecraft aberto em 2º plano). Servidor ativo automaticamente na porta $alt!"
                    recordEvent("PORT", "Fallback Automático de Porta", fallbackNotice, isWarning = true)
                }
            }

            hostingStartedAtMs = System.currentTimeMillis()
            _snapshot.update {
                it.copy(
                    hostingActive = true,
                    activeExternalPort = activePort,
                    portFallbackNotice = fallbackNotice,
                    lastError = null
                )
            }
            startGovernanceLoop()

            startStandbyInternal(bin, profile, lobby, policy, initialTarget = "lobby", externalPort = activePort)
            val lobbyUp = waitForProcessHttp(standbyProcess, "http://$lobbyCtrlAddr/players", 30_000)
            if (!lobbyUp) {
                val reason = extractFailureReason(standbyProcess, "Falha ao iniciar servidor Lobby.")
                _snapshot.update { it.copy(lobbyState = ProcessState.ERROR, proxyState = ProcessState.ERROR, lastError = reason) }
                recordEvent("ERROR", "Falha no Lobby", reason, isWarning = true)
                return@withLock
            }
            _snapshot.update { it.copy(lobbyState = ProcessState.ONLINE, hostingActive = true, lastError = null) }

            var proxyUp = waitForProcessHttp(standbyProcess, "http://$proxyCtrlAddr/status", 30_000)
            if (!proxyUp && activePort == requestedPort) {
                val retryPort = withContext(Dispatchers.IO) { NetworkUtils.findNextFreePort(19135) }
                if (retryPort != activePort) {
                    standbyProcess.stopSync(2)
                    lobbyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28992)}"
                    proxyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28990)}"
                    activePort = retryPort
                    fallbackNotice = "Porta $requestedPort não pôde ser aberta (ocupada no sistema). Proxy iniciado na porta alternativa $retryPort!"
                    _snapshot.update {
                        it.copy(
                            activeExternalPort = activePort,
                            portFallbackNotice = fallbackNotice,
                            lastError = null
                        )
                    }
                    recordEvent("PORT", "Porta Alternativa Ativada ($retryPort)", fallbackNotice, isWarning = true)
                    startStandbyInternal(bin, profile, lobby, policy, initialTarget = "lobby", externalPort = activePort)
                    if (waitForProcessHttp(standbyProcess, "http://$lobbyCtrlAddr/players", 30_000)) {
                        _snapshot.update { it.copy(lobbyState = ProcessState.ONLINE) }
                    }
                    proxyUp = waitForProcessHttp(standbyProcess, "http://$proxyCtrlAddr/status", 30_000)
                }
            }
            if (!proxyUp) {
                val reason = extractFailureReason(standbyProcess, "Falha ao iniciar Proxy Bedrock.")
                _snapshot.update { it.copy(proxyState = ProcessState.ERROR, lastError = reason) }
                recordEvent("ERROR", "Falha no Proxy", reason, isWarning = true)
                return@withLock
            }
            _snapshot.update {
                it.copy(
                    lobbyState = ProcessState.ONLINE,
                    proxyState = ProcessState.ONLINE,
                    proxyTarget = ProxyTarget.LOBBY,
                    hostingActive = true,
                    activeExternalPort = activePort,
                    portFallbackNotice = fallbackNotice,
                    lastError = null
                )
            }

            val tunnelCfg = preferences.currentTunnel()
            tunnelController.start(tunnelCfg, activePort)

            recordEvent("HOSTING", "Modo Hospedagem Ativo", "Standby Unificado Termux-Style (Proxy porta $activePort + Lobby) pronto. Servidor principal em standby (0 MB RAM).")
        } catch (t: Throwable) {
            val msg = "Erro ao iniciar hospedagem: ${t.message ?: t.javaClass.simpleName}"
            logger.warn("orchestrator", msg)
            _snapshot.update {
                it.copy(
                    lobbyState = ProcessState.ERROR,
                    proxyState = ProcessState.ERROR,
                    lastError = msg
                )
            }
            recordEvent("ERROR", "Falha na Inicialização", msg, isWarning = true)
        }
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
            control_addr = mainCtrlAddr,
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
            minecraft_version = profile.minecraftVersion.wireValue,
            imported_chunk_mode = "auto"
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
                    postLocalJson("http://$proxyCtrlAddr/route", """{"target":"lobby"}""")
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

        postLocalJson("http://$proxyCtrlAddr/route", """{"target":"main"}""")
        _snapshot.update { it.copy(proxyTarget = ProxyTarget.MAIN) }

        val fbHost = NetworkUtils.detectLocalAddresses(context).preferredIp
        val fbPort = _snapshot.value.activeExternalPort
        val pubParts = tunnelController.state.value.publicAddress?.trim()?.split(":")
        val pubHost = pubParts?.getOrNull(0).orEmpty()
        val pubPort = pubParts?.getOrNull(1)?.toIntOrNull() ?: 0
        val transferBody = """{"fallback_host":"$fbHost","fallback_port":$fbPort,"public_host":"$pubHost","public_port":$pubPort,"message":"§aConectando ao servidor principal!"}"""
        postLocalJson("http://$lobbyCtrlAddr/transfer-all", transferBody)

        recordEvent("MAIN", "Servidor Principal Online", "Verificado em ${probe.latencyMs}ms. Jogadores transferidos do Lobby.")
    }

    suspend fun stopMainServer(reason: String = "Desligado pelo usuário") = lifecycleMutex.withLock {
        stopMainInternal(reason)
    }

    private suspend fun stopMainInternal(reason: String) {
        if (_snapshot.value.mainState == ProcessState.STOPPED) return
        explicitMainStop.set(true)
        _snapshot.update { it.copy(mainState = ProcessState.STOPPING, mainBootPhase = "Salvando mundo...") }
        postLocalJson("http://$proxyCtrlAddr/route", """{"target":"lobby"}""")
        _snapshot.update { it.copy(proxyTarget = ProxyTarget.LOBBY) }
        postLocalJson("http://$mainCtrlAddr/graceful-stop", "{}")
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
        standbyProcess.stopSync(4)
        proxyProcess.stopSync(2)
        lobbyProcess.stopSync(2)
        runCatching { ipcSocket?.close() }
        ipcSocket = null
        _snapshot.value = HostingSnapshot()
        recordEvent("HOSTING", "Hospedagem Encerrada", "Proxy, Lobby e Servidor Principal desligados.")
    }

    suspend fun restartLobby() = lifecycleMutex.withLock {
        val bin = locator.engineBinary() ?: return@withLock
        standbyProcess.stopSync(4)
        lobbyProcess.stopSync(2)
        proxyProcess.stopSync(2)
        lobbyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28992)}"
        proxyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28990)}"
        val extPort = _snapshot.value.activeExternalPort
        val tgt = if (_snapshot.value.mainState == ProcessState.ONLINE) "main" else "lobby"
        startStandbyInternal(bin, activeProfile, activeLobby, activePolicy, tgt, extPort)
        val lOk = waitForProcessHttp(standbyProcess, "http://$lobbyCtrlAddr/players", 30_000)
        val pOk = waitForProcessHttp(standbyProcess, "http://$proxyCtrlAddr/status", 30_000)
        _snapshot.update {
            it.copy(
                lobbyState = if (lOk) ProcessState.ONLINE else ProcessState.ERROR,
                proxyState = if (pOk) ProcessState.ONLINE else ProcessState.ERROR
            )
        }
        recordEvent("LOBBY", "Standby (Lobby + Proxy) Reiniciado", "Configurações de mensagens atualizadas.")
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
        val cmd = command.trim()
        if (cmd.isEmpty()) return false
        val normalizedTarget = if (target == "all") "main" else target
        val destProcess = when (normalizedTarget) {
            "lobby" -> lobbyProcess
            "proxy" -> proxyProcess
            else -> mainProcess
        }
        val mainLogFile = if (normalizedTarget == "main") File(layout.logsDir, "latest.log") else null
        destProcess.appendExternalLog("> $cmd", mainLogFile)

        val lower = cmd.removePrefix("/").lowercase()
        val snap = _snapshot.value

        if (lower == "start" || lower == "ligar") {
            if (!snap.hostingActive) {
                destProcess.appendExternalLog("[Console] Ligue primeiro a Hospedagem (Proxy + Lobby) na aba Início ou aguarde o início.", mainLogFile)
                return false
            }
            if (snap.mainState == ProcessState.ONLINE || snap.mainState == ProcessState.STARTING) {
                destProcess.appendExternalLog("[Console] Servidor Principal já está ${snap.mainState}.", mainLogFile)
                return true
            }
            destProcess.appendExternalLog("[Console] Iniciando Servidor Principal...", mainLogFile)
            scope.launch { startMainServer("Console") }
            return true
        }

        if ((lower == "stop" || lower == "parar") && normalizedTarget == "main") {
            if (snap.mainState == ProcessState.ONLINE) {
                destProcess.appendExternalLog("[Console] Salvando mundo e desligando Servidor Principal...", mainLogFile)
                scope.launch { stopMainServer("Comando stop no Console") }
            } else {
                destProcess.appendExternalLog("[Console] Servidor Principal já está desligado.", mainLogFile)
            }
            return true
        }

        if (lower == "status") {
            val standbyRss = if (standbyProcess.isRunning.value) standbyProcess.metrics.value.rss_mb else (proxyProcess.metrics.value.rss_mb + lobbyProcess.metrics.value.rss_mb)
            val totalRam = (standbyRss + mainProcess.metrics.value.rss_mb).toInt()
            val summary = "[Console] Proxy=${snap.proxyState} (porta ${snap.activeExternalPort}) | Lobby=${snap.lobbyState} (${snap.lobbyPlayers.size} jog.) | Principal=${snap.mainState} (${snap.mainPlayers.size}/${snap.maxPlayers} jog.) | RAM=${totalRam}MB"
            destProcess.appendExternalLog(summary, mainLogFile)
            return true
        }

        if (normalizedTarget == "main") {
            if (snap.mainState != ProcessState.ONLINE) {
                destProcess.appendExternalLog(
                    "[Console] Servidor Principal está em Standby (${snap.mainState}). Toque em 'Ligar Principal' acima ou digite 'start'!",
                    mainLogFile
                )
                return true
            }
            val (ok, body) = postLocalJsonForBody("http://$mainCtrlAddr/command", """{"command":${json.encodeToString(cmd)}}""")
            if (ok) {
                val output = runCatching {
                    json.parseToJsonElement(body).jsonObject["output"]?.jsonPrimitive?.content
                }.getOrNull().orEmpty()
                if (output.isNotBlank()) {
                    output.lines().filter { it.isNotBlank() }.forEach { outLine ->
                        mainProcess.appendExternalLog(outLine, mainLogFile)
                    }
                } else {
                    mainProcess.appendExternalLog("[Console] Comando '$cmd' executado.", mainLogFile)
                }
                return true
            }
            return mainProcess.sendCommand(cmd)
        }

        if (normalizedTarget == "lobby") {
            if (lower == "players" || lower == "list" || lower == "jogadores") {
                val players = fetchPlayersList("http://$lobbyCtrlAddr/players", "players")
                lobbyProcess.appendExternalLog("[Lobby] Jogadores na fila (${players.size}): ${if (players.isEmpty()) "nenhum" else players.joinToString(", ")}")
                return true
            }
            if (lower == "help" || lower == "ajuda") {
                lobbyProcess.appendExternalLog("[Lobby] Comandos locais: status, players, list, start")
                return true
            }
            lobbyProcess.appendExternalLog("[Lobby] Estado: ${snap.lobbyState}. Use 'status', 'players' ou 'start'.")
            return true
        }

        if (normalizedTarget == "proxy") {
            if (lower == "help" || lower == "ajuda") {
                proxyProcess.appendExternalLog("[Proxy] Comandos locais: status, start (escutando porta ${snap.activeExternalPort})")
                return true
            }
            proxyProcess.appendExternalLog("[Proxy] Alvo atual: ${snap.proxyTarget} • Porta ativa: ${snap.activeExternalPort} • Estado: ${snap.proxyState}")
            return true
        }

        return false
    }

    private fun writeLobbyConfigFile(profile: ServerProfile, lobby: LobbyConfig, externalPort: Int): File {
        val cfgFile = File(layout.serverDir, "lobby_runtime.json")
        val fbHost = NetworkUtils.detectLocalAddresses(context).preferredIp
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
            control_addr = lobbyCtrlAddr,
            ipc_token = ipcToken,
            xbox_auth = profile.xboxAuthRequired,
            max_players = 16,
            fallback_transfer_host = fbHost,
            fallback_transfer_port = externalPort,
            welcome_title = lobby.welcomeTitle,
            welcome_subtitle = lobby.welcomeSubtitle,
            initial_bossbar_text = lobby.initialBossBarText,
            show_bossbar = lobby.showBossBar,
            waiting_messages = lobby.waitingMessages,
            max_ram_mb = 96,
            minecraft_version = profile.minecraftVersion.wireValue
        )
        cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)
        return cfgFile
    }

    private fun writeProxyConfigFile(
        profile: ServerProfile,
        policy: AutomationPolicy,
        initialTarget: String,
        externalPort: Int
    ): File {
        val cfgFile = File(layout.serverDir, "proxy_runtime.json")
        val netherEnabled = profile.transportMode != TransportMode.RAKNET
        val wire = ProxyWireConfig(
            listen_host = "0.0.0.0",
            external_port = externalPort,
            lobby_addr = "127.0.0.1:${profile.lobbyPort}",
            main_addr = "127.0.0.1:${profile.mainPort}",
            lobby_webrtc_addr = if (netherEnabled) "127.0.0.1:${profile.lobbyPort + 100}" else "",
            main_webrtc_addr = if (netherEnabled) "127.0.0.1:${profile.mainPort + 100}" else "",
            enable_lan_discovery = true,
            discovery_port = 7551,
            lobby_discovery_addr = "127.0.0.1:${profile.lobbyPort + 200}",
            main_discovery_addr = "127.0.0.1:${profile.mainPort + 200}",
            control_addr = proxyCtrlAddr,
            orchestrator_wake_url = "http://127.0.0.1:$orchHttpPort/api/v1/wake",
            ipc_token = ipcToken,
            initial_target = initialTarget,
            wake_on_ping = policy.wakeOnPing,
            enable_tcp = netherEnabled,
            advertised_protocol = profile.minecraftVersion.protocolId,
            advertised_version = profile.minecraftVersion.advertisedVersion,
            max_ram_mb = 64
        )
        cfgFile.writeText(json.encodeToString(wire), Charsets.UTF_8)
        return cfgFile
    }

    private fun startStandbyInternal(
        bin: File,
        profile: ServerProfile,
        lobby: LobbyConfig,
        policy: AutomationPolicy,
        initialTarget: String,
        externalPort: Int
    ) {
        layout.ensureDirectories()
        _snapshot.update { it.copy(lobbyState = ProcessState.STARTING, proxyState = ProcessState.STARTING) }
        val lobbyCfg = writeLobbyConfigFile(profile, lobby, externalPort)
        val proxyCfg = writeProxyConfigFile(profile, policy, initialTarget, externalPort)
        val lobbyLogFile = File(layout.logsDir, "lobby.log")
        val proxyLogFile = File(layout.logsDir, "proxy.log")

        val standbyRamMb = if (telemetryMonitor.telemetry.value.is32BitOs) 160 else 224
        standbyProcess.start(
            binary = bin,
            args = listOf(
                "standby",
                "--lobby-config", lobbyCfg.absolutePath,
                "--proxy-config", proxyCfg.absolutePath
            ),
            workDir = layout.rootDir,
            maxRamMb = standbyRamMb,
            logFile = proxyLogFile,
            onLine = { line ->
                val isProxyLine = line.contains("PROXY", ignoreCase = true) ||
                    line.contains("[MINEHOST_WAKE", ignoreCase = true)
                val isLobbyLine = line.contains("LOBBY", ignoreCase = true) ||
                    line.contains("Dragonfly", ignoreCase = true) ||
                    line.contains("dimension=", ignoreCase = true)
                if (isProxyLine) {
                    proxyProcess.appendExternalLog(line)
                } else if (isLobbyLine) {
                    lobbyProcess.appendExternalLog(line, lobbyLogFile)
                } else {
                    proxyProcess.appendExternalLog(line)
                    lobbyProcess.appendExternalLog(line, lobbyLogFile)
                }
            },
            onExit = { code ->
                if (!explicitHostingStop.get() && code != 0) {
                    val reason = extractFailureReason(standbyProcess, "Standby (Lobby+Proxy) caiu (código $code)")
                    _snapshot.update { it.copy(lobbyState = ProcessState.ERROR, proxyState = ProcessState.ERROR, lastError = reason) }
                    scope.launch {
                        recordEvent("CRASH", "Standby caiu (código $code)", reason, isWarning = true)
                        if (activePolicy.autoRestartOnCrash && _snapshot.value.hostingActive) {
                            delay(2000)
                            val tgt = if (_snapshot.value.mainState == ProcessState.ONLINE) "main" else "lobby"
                            startStandbyInternal(bin, activeProfile, activeLobby, activePolicy, tgt, _snapshot.value.activeExternalPort)
                        }
                    }
                } else {
                    _snapshot.update { it.copy(lobbyState = ProcessState.STOPPED, proxyState = ProcessState.STOPPED, lobbyPlayers = emptyList()) }
                }
            }
        )
    }

    private fun startLocalIpcServer() {
        runCatching { ipcSocket?.close() }
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        orchHttpPort = ss.localPort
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
            var tickCount = 0
            while (isActive && !explicitHostingStop.get()) {
                delay(1000)
                tickCount++
                syncTelemetryRss()

                val now = System.currentTimeMillis()
                val uptimeSec = if (hostingStartedAtMs > 0) (now - hostingStartedAtMs) / 1000L else 0L
                val snap = _snapshot.value

                if (tickCount % 3 != 1) {
                    _snapshot.update { it.copy(uptimeSeconds = uptimeSec) }
                    continue
                }

                val lobbyPlayers = if (snap.lobbyState == ProcessState.ONLINE) {
                    fetchPlayersList("http://$lobbyCtrlAddr/players", "players")
                } else {
                    emptyList()
                }
                val mainPlayers = if (snap.mainState == ProcessState.ONLINE) {
                    fetchPlayersList("http://$mainCtrlAddr/status", "players")
                } else {
                    emptyList()
                }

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
        val properJson = """{"phase":${json.encodeToString(phase)},"percent":$percent,"chat_message":${json.encodeToString(chatMsg)},"title":${json.encodeToString(title)},"subtitle":${json.encodeToString(subtitle)},"action_bar":${json.encodeToString(chatMsg)}}"""
        postLocalJson("http://$lobbyCtrlAddr/progress", properJson)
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

    private suspend fun postLocalJsonForBody(urlStr: String, body: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 1500
                readTimeout = 2000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-MineHost-Token", ipcToken)
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            (code in 200..299) to text
        }.getOrDefault(false to "")
    }

    private suspend fun postLocalJson(urlStr: String, body: String): Boolean {
        return postLocalJsonForBody(urlStr, body).first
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
                    control_addr = mainCtrlAddr,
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
        standbyProcess.stopSync(4)
        proxyProcess.stopSync(2)
        lobbyProcess.stopSync(2)
        lobbyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28992)}"
        proxyCtrlAddr = "127.0.0.1:${allocateLoopbackPort(28990)}"
        val requestedPort = profile.externalPort.coerceIn(1024, 65535)
        val free = withContext(Dispatchers.IO) {
            NetworkUtils.isUdpPortAvailable(requestedPort) && NetworkUtils.isTcpPortAvailable(requestedPort)
        }
        val chosenPort = if (free) requestedPort else withContext(Dispatchers.IO) { NetworkUtils.findNextFreePort(19135) }
        val notice = if (chosenPort != requestedPort) {
            "Porta $requestedPort ocupada neste celular. Proxy ativo na porta alternativa $chosenPort!"
        } else {
            null
        }
        _snapshot.update { it.copy(activeExternalPort = chosenPort, portFallbackNotice = notice, lastError = null) }
        startStandbyInternal(bin, profile, activeLobby, activePolicy, tgt, chosenPort)
        val lOk = waitForProcessHttp(standbyProcess, "http://$lobbyCtrlAddr/players", 30_000)
        val pOk = waitForProcessHttp(standbyProcess, "http://$proxyCtrlAddr/status", 30_000)
        if (lOk && pOk) {
            _snapshot.update { it.copy(lobbyState = ProcessState.ONLINE, proxyState = ProcessState.ONLINE, lastError = null) }
            tunnelController.start(preferences.currentTunnel(), chosenPort)
            recordEvent("PORT", "Porta Atualizada ($chosenPort)", "Standby (Proxy+Lobby) e túnel atualizados para porta $chosenPort.")
        } else {
            val reason = extractFailureReason(standbyProcess, "Falha ao reiniciar Proxy na porta $chosenPort.")
            _snapshot.update {
                it.copy(
                    lobbyState = if (lOk) ProcessState.ONLINE else ProcessState.ERROR,
                    proxyState = if (pOk) ProcessState.ONLINE else ProcessState.ERROR,
                    lastError = reason
                )
            }
            recordEvent("ERROR", "Falha ao trocar porta", reason, isWarning = true)
        }
    }

    private suspend fun waitForProcessHttp(proc: ManagedProcess, urlStr: String, timeoutMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isRunning.value && proc.logs.value.any { it.contains("Processo ${proc.role} encerrado") }) {
                    return@withContext false
                }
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

    private fun extractFailureReason(proc: ManagedProcess, fallback: String): String {
        val candidate = proc.logs.value.lastOrNull { line ->
            line.contains("[MINEHOST_FATAL]") ||
                line.contains("[ERRO]") ||
                line.contains("address already in use", ignoreCase = true) ||
                line.contains("level=ERROR", ignoreCase = true) ||
                line.contains("bind:", ignoreCase = true)
        } ?: return fallback
        return candidate
            .removePrefix("[MINEHOST_FATAL]")
            .replace("[ERRO]", "")
            .trim()
            .ifBlank { fallback }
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
