package com.minehost.bedrock.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.minehost.bedrock.MineHostApplication
import com.minehost.bedrock.core.database.ProfileMapper
import com.minehost.bedrock.core.model.ActivityEvent
import com.minehost.bedrock.core.model.AddonPackInfo
import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.BackupRecord
import com.minehost.bedrock.core.model.ConnectionProbeResult
import com.minehost.bedrock.core.model.DeviceTelemetry
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.LobbyConfig
import com.minehost.bedrock.core.model.NativePluginsConfig
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TunnelConfig
import com.minehost.bedrock.core.model.TunnelRuntimeState
import com.minehost.bedrock.core.model.WorldSummary
import com.minehost.bedrock.core.network.BedrockConnectionVerifier
import com.minehost.bedrock.core.network.LocalAddresses
import com.minehost.bedrock.core.network.NetworkUtils
import com.minehost.bedrock.core.network.UpnpPortMapper
import com.minehost.bedrock.core.network.UpnpResult
import com.minehost.bedrock.core.runtime.TermuxEnvironmentBridge
import com.minehost.bedrock.core.server.FileEntryInfo
import com.minehost.bedrock.core.server.OnlineAddonHit
import com.minehost.bedrock.core.server.PlayerAdminLists
import com.minehost.bedrock.service.MineHostForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MineHostApplication
    private val dao = app.database.serverProfileDao()
    private val prefs = app.preferences

    val snapshot: StateFlow<HostingSnapshot> = app.orchestrator.snapshot
    val telemetry: StateFlow<DeviceTelemetry> = app.telemetryMonitor.telemetry
    val tunnelState: StateFlow<TunnelRuntimeState> = app.tunnelController.state

    val mainLogs: StateFlow<List<String>> = app.orchestrator.mainProcess.logs
    val lobbyLogs: StateFlow<List<String>> = app.orchestrator.lobbyProcess.logs
    val proxyLogs: StateFlow<List<String>> = app.orchestrator.proxyProcess.logs
    val tunnelLogs: StateFlow<List<String>> = app.tunnelController.logs
    private val _shellLogs = MutableStateFlow(
        listOf(
            "[Terminal POSIX MineHost] Pronto (sem root e sem precisar instalar Termux).",
            "[Terminal POSIX MineHost] Toque em um atalho acima ou digite um comando (ex: uname -a, ip addr, ps, df -h, help)."
        )
    )
    val shellLogs: StateFlow<List<String>> = _shellLogs.asStateFlow()

    val isTermuxInstalled: Boolean
        get() = TermuxEnvironmentBridge.isTermuxInstalled(app)

    val lobbyConfig: StateFlow<LobbyConfig> = prefs.lobbyConfig
        .stateIn(viewModelScope, SharingStarted.Eagerly, LobbyConfig())
    val automationPolicy: StateFlow<AutomationPolicy> = prefs.automationPolicy
        .stateIn(viewModelScope, SharingStarted.Eagerly, AutomationPolicy())
    val tunnelConfig: StateFlow<TunnelConfig> = prefs.tunnelConfig
        .stateIn(viewModelScope, SharingStarted.Eagerly, TunnelConfig())
    val pluginsConfig: StateFlow<NativePluginsConfig> = prefs.nativePluginsConfig
        .stateIn(viewModelScope, SharingStarted.Eagerly, NativePluginsConfig())
    val curseForgeKey: StateFlow<String> = prefs.curseForgeApiKey
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val profiles: StateFlow<List<ServerProfile>> = dao.observeAll()
        .map { list -> list.map { ProfileMapper.fromEntity(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _activeProfile = MutableStateFlow(ServerProfile())
    val activeProfile: StateFlow<ServerProfile> = _activeProfile.asStateFlow()

    val backups: StateFlow<List<BackupRecord>> = (app.backupManager.observeBackups()
        ?: MutableStateFlow(emptyList()))
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activityEvents: StateFlow<List<ActivityEvent>> = app.database.activityEventDao()
        .observeRecent()
        .map { list -> list.map { it.let { e -> ActivityEvent(e.id, e.timestampMs, e.category, e.title, e.detail, e.isWarning) } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _worlds = MutableStateFlow<List<WorldSummary>>(emptyList())
    val worlds: StateFlow<List<WorldSummary>> = _worlds.asStateFlow()

    private val _addons = MutableStateFlow<List<AddonPackInfo>>(emptyList())
    val addons: StateFlow<List<AddonPackInfo>> = _addons.asStateFlow()

    private val _onlineHits = MutableStateFlow<List<OnlineAddonHit>>(emptyList())
    val onlineHits: StateFlow<List<OnlineAddonHit>> = _onlineHits.asStateFlow()

    private val _playerLists = MutableStateFlow(PlayerAdminLists())
    val playerLists: StateFlow<PlayerAdminLists> = _playerLists.asStateFlow()

    private val _currentRelPath = MutableStateFlow("")
    val currentRelPath: StateFlow<String> = _currentRelPath.asStateFlow()

    private val _fileEntries = MutableStateFlow<List<FileEntryInfo>>(emptyList())
    val fileEntries: StateFlow<List<FileEntryInfo>> = _fileEntries.asStateFlow()

    private val _localAddresses = MutableStateFlow(NetworkUtils.detectLocalAddresses(app))
    val localAddresses: StateFlow<LocalAddresses> = _localAddresses.asStateFlow()

    private val _probeResult = MutableStateFlow<ConnectionProbeResult?>(null)
    val probeResult: StateFlow<ConnectionProbeResult?> = _probeResult.asStateFlow()

    private val _upnpResult = MutableStateFlow<UpnpResult?>(null)
    val upnpResult: StateFlow<UpnpResult?> = _upnpResult.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    val isPlayitSupported: Boolean
        get() = app.binaryLocator.isPlayitSupportedOnThisDevice()

    init {
        viewModelScope.launch {
            val activeId = prefs.activeServerId.first()
            val existing = dao.getById(activeId)
            val initial = if (existing != null) {
                ProfileMapper.fromEntity(existing)
            } else {
                val preset = buildRecommendedProfileForDevice()
                dao.upsert(ProfileMapper.toEntity(preset))
                prefs.saveActiveServerId(preset.id)
                preset
            }
            _activeProfile.value = initial
            app.orchestrator.updateActiveSettings(initial, lobbyConfig.value, automationPolicy.value, pluginsConfig.value)
            refreshAllLocalData()
        }
    }

    private fun buildRecommendedProfileForDevice(): ServerProfile {
        val t = app.telemetryMonitor.sampleOnce(0f, 0f, 0f)
        return if (t.isLgK40sPresetRecommended) {
            ServerProfile(
                name = "Amigos LG K40S",
                ramLimitMb = 360,
                maxPlayers = 6,
                chunkRadius = 6
            )
        } else {
            ServerProfile(
                name = "Mundo dos Amigos",
                ramLimitMb = 512,
                maxPlayers = 8,
                chunkRadius = 8
            )
        }
    }

    fun refreshAllLocalData() {
        viewModelScope.launch(Dispatchers.IO) {
            _worlds.value = app.worldManager.listWorlds(_activeProfile.value.activeWorldFolder)
            _addons.value = app.addonManager.listInstalledAddons()
            _playerLists.value = app.playerAdminManager.loadAll()
            _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
            _localAddresses.value = NetworkUtils.detectLocalAddresses(app)
        }
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    private fun showMsg(msg: String) {
        _toastMessage.value = msg
    }

    private suspend fun persistProfileInternal(profile: ServerProfile): ServerProfile {
        val updated = profile.copy(updatedAtMs = System.currentTimeMillis())
        dao.upsert(ProfileMapper.toEntity(updated))
        prefs.saveActiveServerId(updated.id)
        _activeProfile.value = updated
        app.orchestrator.updateActiveSettings(updated, lobbyConfig.value, automationPolicy.value, pluginsConfig.value)
        return updated
    }

    fun saveProfile(profile: ServerProfile) {
        viewModelScope.launch {
            val prev = _activeProfile.value
            val updated = persistProfileInternal(profile)
            if (snapshot.value.hostingActive &&
                (prev.externalPort != updated.externalPort ||
                    prev.minecraftVersion != updated.minecraftVersion ||
                    prev.transportMode != updated.transportMode)
            ) {
                app.orchestrator.restartProxyOnPortChange(updated)
            }
            showMsg("Configurações do servidor salvas.")
        }
    }

    fun createNewServerProfile(name: String) {
        viewModelScope.launch {
            val id = "srv-${System.currentTimeMillis()}"
            val created = buildRecommendedProfileForDevice().copy(
                id = id,
                name = name.ifBlank { "Novo Servidor" },
                externalPort = 19132,
                fixedPortLocked = true
            )
            persistProfileInternal(created)
            showMsg("Servidor '${created.name}' criado com porta fixa 19132.")
        }
    }

    fun selectProfile(profile: ServerProfile) {
        viewModelScope.launch {
            prefs.saveActiveServerId(profile.id)
            _activeProfile.value = profile
            app.orchestrator.updateActiveSettings(profile, lobbyConfig.value, automationPolicy.value, pluginsConfig.value)
            refreshAllLocalData()
        }
    }

    fun applyLgK40sUltraPreset() {
        val cur = _activeProfile.value
        saveProfile(
            cur.copy(
                ramLimitMb = 340,
                maxPlayers = 5,
                chunkRadius = 5,
                generateStructures = true
            )
        )
        saveAutomationPolicy(
            automationPolicy.value.copy(
                autoWakeOnJoin = true,
                autoStopEmptyEnabled = true,
                autoStopIdleMinutes = 8,
                thermalPauseCelsius = 48.5f
            )
        )
        showMsg("Preset Ultra-Leve LG K40S aplicado (340 MB RAM, 5 chunks, auto-sleep 8 min)!")
    }

    fun startHostingMode() {
        MineHostForegroundService.startHosting(app)
    }

    fun stopHostingMode() {
        MineHostForegroundService.sendAction(app, MineHostForegroundService.ACTION_STOP_ALL)
    }

    fun startMainServer() {
        viewModelScope.launch {
            if (!snapshot.value.hostingActive) {
                MineHostForegroundService.sendAction(app, MineHostForegroundService.ACTION_START_HOSTING_AND_MAIN)
            } else {
                app.orchestrator.startMainServer("Manual")
            }
        }
    }

    fun stopMainServer() {
        viewModelScope.launch { app.orchestrator.stopMainServer("Desligado no painel") }
    }

    fun restartMainServer() {
        viewModelScope.launch { app.orchestrator.restartMainServer() }
    }

    fun saveLobbyConfig(cfg: LobbyConfig) {
        viewModelScope.launch {
            prefs.saveLobbyConfig(cfg)
            app.orchestrator.updateActiveSettings(_activeProfile.value, cfg, automationPolicy.value, pluginsConfig.value)
            showMsg("Configurações do Lobby salvas.")
        }
    }

    fun restartLobby() {
        viewModelScope.launch {
            app.orchestrator.restartLobby()
            showMsg("Lobby reiniciado.")
        }
    }

    fun testLobbyMessages() {
        viewModelScope.launch {
            app.orchestrator.sendTestProgressToLobby()
            showMsg("Sequência de teste enviada ao Lobby.")
        }
    }

    fun saveAutomationPolicy(policy: AutomationPolicy) {
        viewModelScope.launch {
            prefs.saveAutomationPolicy(policy)
            app.orchestrator.updateActiveSettings(_activeProfile.value, lobbyConfig.value, policy, pluginsConfig.value)
            showMsg("Regras de energia e automação salvas.")
        }
    }

    fun savePluginsConfig(cfg: NativePluginsConfig) {
        viewModelScope.launch {
            prefs.saveNativePluginsConfig(cfg)
            app.orchestrator.updateActiveSettings(_activeProfile.value, lobbyConfig.value, automationPolicy.value, cfg)
            showMsg("Plugins nativos atualizados (reinicie o servidor principal se já estiver ligado).")
        }
    }

    fun sendConsoleCommand(tab: String, cmd: String) {
        val trimmed = cmd.trim()
        if (trimmed.isBlank()) return
        val lower = trimmed.removePrefix("/").lowercase()
        if ((lower == "start" || lower == "ligar") && !snapshot.value.hostingActive) {
            app.orchestrator.mainProcess.appendExternalLog("> $trimmed")
            app.orchestrator.mainProcess.appendExternalLog("[Console] Ligando Hospedagem (Proxy + Lobby) e iniciando Servidor Principal...")
            MineHostForegroundService.sendAction(app, MineHostForegroundService.ACTION_START_HOSTING_AND_MAIN)
            return
        }
        viewModelScope.launch {
            val ok = app.orchestrator.sendConsoleCommand(tab, trimmed)
            if (!ok) showMsg("Processo '$tab' não está ativo para receber comandos.")
        }
    }

    fun runEmbeddedShellCommand(cmd: String) {
        val trimmed = cmd.trim()
        if (trimmed.isBlank()) return
        _shellLogs.value = (_shellLogs.value + "$ $trimmed").takeLast(400)
        viewModelScope.launch {
            val res = TermuxEnvironmentBridge.executeEmbeddedShell(app, app.storageLayout.rootDir, trimmed)
            _shellLogs.value = (_shellLogs.value + res.lines).takeLast(400)
        }
    }

    fun openExternalTermux() {
        if (!TermuxEnvironmentBridge.openTermuxApp(app)) {
            showMsg("Aplicativo Termux não encontrado; o MineHost já inclui terminal POSIX nativo.")
        }
    }

    fun clearLogs(tab: String) {
        when (tab) {
            "all" -> {
                app.orchestrator.mainProcess.clearLogs()
                app.orchestrator.lobbyProcess.clearLogs()
                app.orchestrator.proxyProcess.clearLogs()
            }
            "main" -> app.orchestrator.mainProcess.clearLogs()
            "lobby" -> app.orchestrator.lobbyProcess.clearLogs()
            "proxy" -> app.orchestrator.proxyProcess.clearLogs()
            "shell" -> _shellLogs.value = listOf("[Terminal POSIX MineHost] Histórico limpo.")
        }
    }

    // Worlds
    fun createWorld(draftProfile: ServerProfile, newWorldName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val w = app.worldManager.createWorld(newWorldName, newWorldName)
            val updated = persistProfileInternal(draftProfile.copy(activeWorldFolder = w.folderName))
            val initRes = app.orchestrator.initializeWorldOnDisk(updated, w.folderName)
            _worlds.value = app.worldManager.listWorlds(updated.activeWorldFolder)
            if (initRes.isFailure) {
                showMsg("Pasta '${w.displayName}' criada (${initRes.exceptionOrNull()?.message}).")
            } else {
                showMsg("Mundo '${w.displayName}' criado e pronto para jogar!")
            }
            if (snapshot.value.mainState == ProcessState.ONLINE) {
                app.orchestrator.restartMainServer()
            }
        }
    }

    fun activateWorld(folderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = persistProfileInternal(_activeProfile.value.copy(activeWorldFolder = folderName))
            _worlds.value = app.worldManager.listWorlds(updated.activeWorldFolder)
            if (snapshot.value.mainState == ProcessState.ONLINE) {
                app.orchestrator.restartMainServer()
            }
            showMsg("Mundo '${updated.activeWorldFolder}' ativado.")
        }
    }

    fun deleteWorld(folderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = app.worldManager.deleteWorld(folderName, _activeProfile.value.activeWorldFolder)
            _worlds.value = app.worldManager.listWorlds(_activeProfile.value.activeWorldFolder)
            showMsg(if (ok) "Mundo excluído." else "Não é possível excluir o mundo ativo ou padrão.")
        }
    }

    fun importWorldUri(uri: Uri, label: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openInputStream(uri)?.use { inp ->
                    val w = app.worldManager.importMcWorld(label, inp)
                    _worlds.value = app.worldManager.listWorlds(_activeProfile.value.activeWorldFolder)
                    showMsg("Mundo '${w.displayName}' importado!")
                } ?: showMsg("Não foi possível abrir o arquivo selecionado.")
            }.onFailure { showMsg("Erro ao importar mundo: ${it.message}") }
        }
    }

    fun exportWorldUri(folderName: String, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    app.worldManager.exportMcWorld(folderName, out)
                    showMsg("Mundo exportado em .mcworld com sucesso!")
                }
            }.onFailure { showMsg("Erro ao exportar mundo: ${it.message}") }
        }
    }

    // Addons & Online Catalog
    fun importAddonUri(uri: Uri, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openInputStream(uri)?.use { inp ->
                    val installed = app.addonManager.importPack(name, inp)
                    _addons.value = app.addonManager.listInstalledAddons()
                    showMsg("${installed.size} pacote(s) instalado(s)!")
                }
            }.onFailure { showMsg("Erro ao importar addon: ${it.message}") }
        }
    }

    fun toggleAddon(addon: AddonPackInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            app.addonManager.toggleAddon(addon)
            _addons.value = app.addonManager.listInstalledAddons()
        }
    }

    fun deleteAddon(addon: AddonPackInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            app.addonManager.deleteAddon(addon)
            _addons.value = app.addonManager.listInstalledAddons()
        }
    }

    fun searchOnlineAddons(query: String, source: String) {
        viewModelScope.launch {
            runCatching {
                val hits = if (source == "CurseForge") {
                    app.catalogClient.searchCurseForgeBedrock(query, curseForgeKey.value)
                } else {
                    app.catalogClient.searchModrinthResourcePacks(query)
                }
                _onlineHits.value = hits
                if (hits.isEmpty()) showMsg("Nenhum pacote encontrado para '$query'.")
            }.onFailure { showMsg("Erro na busca: ${it.message}") }
        }
    }

    fun installModrinthHit(hit: OnlineAddonHit) {
        viewModelScope.launch {
            runCatching {
                val res = app.catalogClient.resolveAndDownloadModrinth(hit.id, app.addonManager)
                _addons.value = app.addonManager.listInstalledAddons()
                showMsg("Instalado '${hit.title}' (${res.size} pacote).")
            }.onFailure { showMsg("Falha ao baixar '${hit.title}': ${it.message}") }
        }
    }

    fun saveCurseForgeKey(key: String) {
        viewModelScope.launch {
            prefs.saveCurseForgeApiKey(key)
            showMsg("Chave CurseForge salva.")
        }
    }

    // Files
    fun openDirectory(relPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _currentRelPath.value = relPath
            _fileEntries.value = app.fileExplorer.list(relPath)
        }
    }

    fun navigateUpDirectory() {
        val cur = _currentRelPath.value
        val parent = if (cur.contains('/')) cur.substringBeforeLast('/') else ""
        openDirectory(parent)
    }

    fun createFolder(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val rel = if (_currentRelPath.value.isBlank()) name else "${_currentRelPath.value}/$name"
            app.fileExplorer.createDirectory(rel)
            _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
        }
    }

    fun createFile(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val rel = if (_currentRelPath.value.isBlank()) name else "${_currentRelPath.value}/$name"
            app.fileExplorer.writeText(rel, "")
            _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
        }
    }

    suspend fun readFileText(relPath: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching { app.fileExplorer.readText(relPath) }
    }

    fun writeFileText(relPath: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.fileExplorer.writeText(relPath, content)
                _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
                showMsg("Arquivo salvo.")
            }.onFailure { showMsg("Erro ao salvar: ${it.message}") }
        }
    }

    fun renameFile(relPath: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.fileExplorer.rename(relPath, newName)
                _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
            }.onFailure { showMsg("Erro ao renomear: ${it.message}") }
        }
    }

    fun deleteFile(relPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.fileExplorer.delete(relPath)
                _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
            }.onFailure { showMsg("Erro ao excluir: ${it.message}") }
        }
    }

    fun importFileUri(uri: Uri, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openInputStream(uri)?.use { inp ->
                    app.fileExplorer.importFile(_currentRelPath.value, name, inp)
                    _fileEntries.value = app.fileExplorer.list(_currentRelPath.value)
                    showMsg("Arquivo '$name' importado.")
                }
            }.onFailure { showMsg("Erro ao importar: ${it.message}") }
        }
    }

    fun exportFileUri(relPath: String, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    app.fileExplorer.exportFile(relPath, out)
                    showMsg("Arquivo exportado.")
                }
            }.onFailure { showMsg("Erro ao exportar: ${it.message}") }
        }
    }

    // Players
    fun playerAction(action: String, playerName: String, reason: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            when (action) {
                "op" -> {
                    _playerLists.value = app.playerAdminManager.addOp(playerName)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "op $playerName")
                    }
                }
                "deop" -> {
                    _playerLists.value = app.playerAdminManager.removeOp(playerName)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "deop $playerName")
                    }
                }
                "kick" -> app.orchestrator.sendConsoleCommand("main", "kick $playerName ${reason.ifBlank { "Expulso pelo painel" }}")
                "ban" -> {
                    _playerLists.value = app.playerAdminManager.ban(playerName, reason)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "ban $playerName ${reason.ifBlank { "Banido" }}")
                    }
                }
                "pardon" -> {
                    _playerLists.value = app.playerAdminManager.pardon(playerName)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "pardon $playerName")
                    }
                }
                "wl_add" -> {
                    _playerLists.value = app.playerAdminManager.addWhitelist(playerName)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "whitelist add $playerName")
                    }
                }
                "wl_remove" -> {
                    _playerLists.value = app.playerAdminManager.removeWhitelist(playerName)
                    if (snapshot.value.mainState == ProcessState.ONLINE) {
                        app.orchestrator.sendConsoleCommand("main", "whitelist remove $playerName")
                    }
                }
            }
            showMsg("Ação '$action' aplicada para $playerName.")
        }
    }

    // Network & Tunnels
    fun refreshNetwork() {
        _localAddresses.value = NetworkUtils.detectLocalAddresses(app)
    }

    fun testRealConnection(host: String, port: Int) {
        viewModelScope.launch {
            _probeResult.value = BedrockConnectionVerifier.probe(host, port)
        }
    }

    fun runUpnpMapping() {
        viewModelScope.launch {
            val lanIp = NetworkUtils.detectLocalAddresses(app).preferredIp
            _upnpResult.value = UpnpPortMapper.mapBedrockPort(lanIp, _activeProfile.value.externalPort)
        }
    }

    fun saveAndStartTunnel(cfg: TunnelConfig) {
        viewModelScope.launch {
            prefs.saveTunnelConfig(cfg)
            app.tunnelController.start(cfg, _activeProfile.value.externalPort)
        }
    }

    fun stopTunnel() {
        app.tunnelController.stop()
    }

    // Backups
    fun createBackupNow() {
        viewModelScope.launch(Dispatchers.IO) {
            if (snapshot.value.mainState == ProcessState.ONLINE) {
                app.orchestrator.sendConsoleCommand("main", "save-all")
            }
            val rec = app.backupManager.createBackup(_activeProfile.value.activeWorldFolder, isAutomatic = false)
            showMsg("Backup '${rec.fileName}' criado (${rec.sizeBytes / 1024} KB).")
        }
    }

    fun restoreBackup(record: BackupRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            if (snapshot.value.mainState == ProcessState.ONLINE) {
                app.orchestrator.stopMainServer("Restauração de backup")
            }
            val ok = app.backupManager.restoreBackup(record, _activeProfile.value.activeWorldFolder)
            showMsg(if (ok) "Backup restaurado (cópia prévia de segurança salva)." else "Falha ao restaurar backup.")
        }
    }

    fun deleteBackup(record: BackupRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            app.backupManager.deleteBackup(record)
            showMsg("Backup excluído.")
        }
    }

    fun exportBackupUri(record: BackupRecord, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    app.backupManager.exportBackup(record, out)
                    showMsg("Backup exportado.")
                }
            }.onFailure { showMsg("Erro ao exportar backup: ${it.message}") }
        }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            app.database.activityEventDao().clearAll()
        }
    }
}
