package com.minehost.bedrock

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.minehost.bedrock.ui.MainViewModel
import com.minehost.bedrock.ui.components.MineHostTopBar
import com.minehost.bedrock.ui.screens.ActivityHistoryScreen
import com.minehost.bedrock.ui.screens.AddonsPluginsScreen
import com.minehost.bedrock.ui.screens.BackupsScreen
import com.minehost.bedrock.ui.screens.ConsoleScreen
import com.minehost.bedrock.ui.screens.DashboardHubScreen
import com.minehost.bedrock.ui.screens.FileManagerScreen
import com.minehost.bedrock.ui.screens.HomeScreen
import com.minehost.bedrock.ui.screens.LobbyScreen
import com.minehost.bedrock.ui.screens.MainServerScreen
import com.minehost.bedrock.ui.screens.NetworkScreen
import com.minehost.bedrock.ui.screens.PerformanceScreen
import com.minehost.bedrock.ui.screens.PlayersScreen
import com.minehost.bedrock.ui.screens.WorldsScreen
import com.minehost.bedrock.ui.theme.MineHostTheme
import com.minehost.bedrock.ui.theme.ObsidianBg

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            MineHostTheme {
                val navController = rememberNavController()
                val backStack by navController.currentBackStackEntryAsState()
                val currentRoute = backStack?.destination?.route ?: "home"
                val context = LocalContext.current

                val profile by viewModel.activeProfile.collectAsState()
                val profiles by viewModel.profiles.collectAsState()
                val snapshot by viewModel.snapshot.collectAsState()
                val telemetry by viewModel.telemetry.collectAsState()
                val localAddresses by viewModel.localAddresses.collectAsState()
                val tunnelConfig by viewModel.tunnelConfig.collectAsState()
                val tunnelState by viewModel.tunnelState.collectAsState()
                val lobbyConfig by viewModel.lobbyConfig.collectAsState()
                val policy by viewModel.automationPolicy.collectAsState()
                val pluginsConfig by viewModel.pluginsConfig.collectAsState()
                val worlds by viewModel.worlds.collectAsState()
                val addons by viewModel.addons.collectAsState()
                val onlineHits by viewModel.onlineHits.collectAsState()
                val curseForgeKey by viewModel.curseForgeKey.collectAsState()
                val currentRelPath by viewModel.currentRelPath.collectAsState()
                val fileEntries by viewModel.fileEntries.collectAsState()
                val mainLogs by viewModel.mainLogs.collectAsState()
                val lobbyLogs by viewModel.lobbyLogs.collectAsState()
                val proxyLogs by viewModel.proxyLogs.collectAsState()
                val tunnelLogs by viewModel.tunnelLogs.collectAsState()
                val shellLogs by viewModel.shellLogs.collectAsState()
                val playerLists by viewModel.playerLists.collectAsState()
                val probeResult by viewModel.probeResult.collectAsState()
                val upnpResult by viewModel.upnpResult.collectAsState()
                val backups by viewModel.backups.collectAsState()
                val events by viewModel.activityEvents.collectAsState()
                val toastMsg by viewModel.toastMessage.collectAsState()

                LaunchedEffect(toastMsg) {
                    toastMsg?.let { m ->
                        Toast.makeText(context, m, Toast.LENGTH_SHORT).show()
                        viewModel.consumeToast()
                    }
                }

                val screenTitle = when (currentRoute) {
                    "home" -> "MineHost Bedrock"
                    "hub" -> "Painel Principal"
                    "main_server" -> "Servidor Principal"
                    "lobby" -> "Lobby de Espera"
                    "worlds" -> "Mundos e Regras"
                    "addons" -> "Addons e Plugins"
                    "files" -> "Arquivos do Servidor"
                    "console" -> "Console ao Vivo"
                    "players" -> "Jogadores"
                    "network" -> "Rede, Portas e Túnel"
                    "performance" -> "Desempenho e Energia"
                    "backups" -> "Backups"
                    "history" -> "Histórico de Atividades"
                    else -> "MineHost"
                }

                val topLevelRoutes = setOf("home", "hub", "main_server", "console", "network")
                val navigateTo: (String) -> Unit = { route ->
                    navController.navigate(route) {
                        launchSingleTop = true
                    }
                }

                Scaffold(
                    containerColor = ObsidianBg,
                    topBar = {
                        MineHostTopBar(
                            title = screenTitle,
                            canNavigateBack = currentRoute !in topLevelRoutes,
                            onBack = { navController.popBackStack() }
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentRoute == "home",
                                onClick = { navigateTo("home") },
                                icon = { Icon(Icons.Default.Home, null) },
                                label = { Text("Início", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = currentRoute == "main_server",
                                onClick = { navigateTo("main_server") },
                                icon = { Icon(Icons.Default.Dns, null) },
                                label = { Text("Servidor", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = currentRoute == "console",
                                onClick = { navigateTo("console") },
                                icon = { Icon(Icons.Default.Terminal, null) },
                                label = { Text("Console", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = currentRoute == "network",
                                onClick = { navigateTo("network") },
                                icon = { Icon(Icons.Default.Lan, null) },
                                label = { Text("Rede", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = currentRoute == "hub",
                                onClick = { navigateTo("hub") },
                                icon = { Icon(Icons.Default.Dashboard, null) },
                                label = { Text("Painel", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = navController,
                        startDestination = "home",
                        modifier = Modifier.padding(innerPadding)
                    ) {
                        composable("home") {
                            HomeScreen(
                                profile = profile,
                                snapshot = snapshot,
                                telemetry = telemetry,
                                localAddresses = localAddresses,
                                tunnelState = tunnelState,
                                onStartHosting = { viewModel.startHostingMode() },
                                onStopHosting = { viewModel.stopHostingMode() },
                                onStartMain = { viewModel.startMainServer() },
                                onStopMain = { viewModel.stopMainServer() },
                                onApplyK40sPreset = { viewModel.applyLgK40sUltraPreset() },
                                onNavigate = navigateTo
                            )
                        }
                        composable("hub") {
                            DashboardHubScreen(onNavigate = navigateTo)
                        }
                        composable("main_server") {
                            MainServerScreen(
                                profile = profile,
                                profiles = profiles,
                                snapshot = snapshot,
                                onSelectProfile = { viewModel.selectProfile(it) },
                                onCreateProfile = { viewModel.createNewServerProfile(it) },
                                onSaveProfile = { viewModel.saveProfile(it) },
                                onStartMain = { viewModel.startMainServer() },
                                onStopMain = { viewModel.stopMainServer() },
                                onRestartMain = { viewModel.restartMainServer() }
                            )
                        }
                        composable("lobby") {
                            LobbyScreen(
                                lobbyConfig = lobbyConfig,
                                snapshot = snapshot,
                                onSaveLobby = { viewModel.saveLobbyConfig(it) },
                                onRestartLobby = { viewModel.restartLobby() },
                                onTestMessages = { viewModel.testLobbyMessages() }
                            )
                        }
                        composable("worlds") {
                            WorldsScreen(
                                profile = profile,
                                worlds = worlds,
                                onSaveProfile = { viewModel.saveProfile(it) },
                                onCreateWorld = { draft, name -> viewModel.createWorld(draft, name) },
                                onActivateWorld = { viewModel.activateWorld(it) },
                                onDeleteWorld = { viewModel.deleteWorld(it) },
                                onImportWorld = { uri, lbl -> viewModel.importWorldUri(uri, lbl) },
                                onExportWorld = { f, uri -> viewModel.exportWorldUri(f, uri) }
                            )
                        }
                        composable("addons") {
                            AddonsPluginsScreen(
                                pluginsConfig = pluginsConfig,
                                addons = addons,
                                onlineHits = onlineHits,
                                curseForgeKey = curseForgeKey,
                                onSavePlugins = { viewModel.savePluginsConfig(it) },
                                onImportAddon = { uri, n -> viewModel.importAddonUri(uri, n) },
                                onToggleAddon = { viewModel.toggleAddon(it) },
                                onDeleteAddon = { viewModel.deleteAddon(it) },
                                onSearchOnline = { q, s -> viewModel.searchOnlineAddons(q, s) },
                                onInstallModrinth = { viewModel.installModrinthHit(it) },
                                onSaveCurseForgeKey = { viewModel.saveCurseForgeKey(it) }
                            )
                        }
                        composable("files") {
                            FileManagerScreen(
                                currentPath = currentRelPath,
                                entries = fileEntries,
                                onOpenDir = { viewModel.openDirectory(it) },
                                onUpDir = { viewModel.navigateUpDirectory() },
                                onCreateFolder = { viewModel.createFolder(it) },
                                onCreateFile = { viewModel.createFile(it) },
                                onReadText = { viewModel.readFileText(it) },
                                onWriteText = { p, t -> viewModel.writeFileText(p, t) },
                                onRename = { p, n -> viewModel.renameFile(p, n) },
                                onDelete = { viewModel.deleteFile(it) },
                                onImportFile = { uri, n -> viewModel.importFileUri(uri, n) },
                                onExportFile = { p, uri -> viewModel.exportFileUri(p, uri) }
                            )
                        }
                        composable("console") {
                            ConsoleScreen(
                                snapshot = snapshot,
                                telemetry = telemetry,
                                mainLogs = mainLogs,
                                lobbyLogs = lobbyLogs,
                                proxyLogs = proxyLogs,
                                tunnelLogs = tunnelLogs,
                                shellLogs = shellLogs,
                                onStartMain = { viewModel.startMainServer() },
                                onSendCommand = { t, c -> viewModel.sendConsoleCommand(t, c) },
                                onRunShellCommand = { c -> viewModel.runEmbeddedShellCommand(c) },
                                onClearLogs = { t -> viewModel.clearLogs(t) }
                            )
                        }
                        composable("players") {
                            PlayersScreen(
                                snapshot = snapshot,
                                lists = playerLists,
                                onPlayerAction = { a, p, r -> viewModel.playerAction(a, p, r) },
                                onSendServerCommand = { cmd -> viewModel.sendConsoleCommand("main", cmd) }
                            )
                        }
                        composable("network") {
                            NetworkScreen(
                                profile = profile,
                                snapshot = snapshot,
                                localAddresses = localAddresses,
                                tunnelConfig = tunnelConfig,
                                tunnelState = tunnelState,
                                probeResult = probeResult,
                                upnpResult = upnpResult,
                                isPlayitSupported = viewModel.isPlayitSupported,
                                onRefreshNetwork = { viewModel.refreshNetwork() },
                                onSavePorts = { viewModel.saveProfile(it) },
                                onTestConnection = { h, p -> viewModel.testRealConnection(h, p) },
                                onRunUpnp = { viewModel.runUpnpMapping() },
                                onStartTunnel = { viewModel.saveAndStartTunnel(it) },
                                onStopTunnel = { viewModel.stopTunnel() }
                            )
                        }
                        composable("performance") {
                            PerformanceScreen(
                                telemetry = telemetry,
                                policy = policy,
                                isTermuxInstalled = viewModel.isTermuxInstalled,
                                onSavePolicy = { viewModel.saveAutomationPolicy(it) },
                                onApplyK40sPreset = { viewModel.applyLgK40sUltraPreset() },
                                onOpenTermux = { viewModel.openExternalTermux() }
                            )
                        }
                        composable("backups") {
                            BackupsScreen(
                                backups = backups,
                                onCreateBackup = { viewModel.createBackupNow() },
                                onRestoreBackup = { viewModel.restoreBackup(it) },
                                onDeleteBackup = { viewModel.deleteBackup(it) },
                                onExportBackup = { rec, uri -> viewModel.exportBackupUri(rec, uri) }
                            )
                        }
                        composable("history") {
                            ActivityHistoryScreen(
                                events = events,
                                onClearHistory = { viewModel.clearHistory() }
                            )
                        }
                    }
                }
            }
        }
    }
}
