package com.minehost.bedrock

import android.app.Application
import com.minehost.bedrock.core.common.FileLogger
import com.minehost.bedrock.core.database.MineHostDatabase
import com.minehost.bedrock.core.database.MineHostPreferences
import com.minehost.bedrock.core.network.TunnelController
import com.minehost.bedrock.core.orchestrator.DualServerOrchestrator
import com.minehost.bedrock.core.runtime.HardwareTelemetryMonitor
import com.minehost.bedrock.core.runtime.NativeBinaryLocator
import com.minehost.bedrock.core.server.AddonAndPluginManager
import com.minehost.bedrock.core.server.BackupManager
import com.minehost.bedrock.core.server.OnlineAddonCatalogClient
import com.minehost.bedrock.core.server.PlayerAdminManager
import com.minehost.bedrock.core.server.ScopedFileExplorer
import com.minehost.bedrock.core.server.ServerStorageLayout
import com.minehost.bedrock.core.server.WorldManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class MineHostApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var storageLayout: ServerStorageLayout
        private set
    lateinit var fileLogger: FileLogger
        private set
    lateinit var database: MineHostDatabase
        private set
    lateinit var preferences: MineHostPreferences
        private set
    lateinit var binaryLocator: NativeBinaryLocator
        private set
    lateinit var telemetryMonitor: HardwareTelemetryMonitor
        private set
    lateinit var tunnelController: TunnelController
        private set
    lateinit var worldManager: WorldManager
        private set
    lateinit var backupManager: BackupManager
        private set
    lateinit var addonManager: AddonAndPluginManager
        private set
    lateinit var catalogClient: OnlineAddonCatalogClient
        private set
    lateinit var fileExplorer: ScopedFileExplorer
        private set
    lateinit var playerAdminManager: PlayerAdminManager
        private set
    lateinit var orchestrator: DualServerOrchestrator
        private set

    override fun onCreate() {
        super.onCreate()
        storageLayout = ServerStorageLayout(this).apply { ensureDirectories() }
        fileLogger = FileLogger(File(storageLayout.appLogsDir, "minehost.log"))
        database = MineHostDatabase.getInstance(this)
        preferences = MineHostPreferences(this)
        binaryLocator = NativeBinaryLocator(this)
        telemetryMonitor = HardwareTelemetryMonitor(this, appScope).apply { start() }
        tunnelController = TunnelController(
            context = this,
            locator = binaryLocator,
            workDir = File(storageLayout.serverDir, "tunnel"),
            logger = fileLogger,
            scope = appScope
        )
        worldManager = WorldManager(storageLayout)
        backupManager = BackupManager(storageLayout, database.backupDao())
        addonManager = AddonAndPluginManager(storageLayout)
        catalogClient = OnlineAddonCatalogClient()
        fileExplorer = ScopedFileExplorer(storageLayout.rootDir)
        playerAdminManager = PlayerAdminManager(storageLayout)
        orchestrator = DualServerOrchestrator(
            context = this,
            scope = appScope,
            layout = storageLayout,
            preferences = preferences,
            locator = binaryLocator,
            telemetryMonitor = telemetryMonitor,
            tunnelController = tunnelController,
            addonManager = addonManager,
            backupManager = backupManager,
            activityDao = database.activityEventDao(),
            logger = fileLogger
        )
    }
}
