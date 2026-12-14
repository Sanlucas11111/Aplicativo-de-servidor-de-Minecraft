package com.minehost.bedrock.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.minehost.bedrock.MainActivity
import com.minehost.bedrock.MineHostApplication
import com.minehost.bedrock.core.database.ProfileMapper
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ServerProfile
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MineHostForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "minehost_hosting_channel"
        const val NOTIF_ID = 4040

        const val ACTION_START_HOSTING = "com.minehost.bedrock.ACTION_START_HOSTING"
        const val ACTION_START_HOSTING_AND_MAIN = "com.minehost.bedrock.ACTION_START_HOSTING_AND_MAIN"
        const val ACTION_START_MAIN = "com.minehost.bedrock.ACTION_START_MAIN"
        const val ACTION_STOP_MAIN = "com.minehost.bedrock.ACTION_STOP_MAIN"
        const val ACTION_STOP_ALL = "com.minehost.bedrock.ACTION_STOP_ALL"

        fun startHosting(context: Context) {
            val intent = Intent(context, MineHostForegroundService::class.java).setAction(ACTION_START_HOSTING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, MineHostForegroundService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, throwable ->
            runCatching {
                val app = application as? MineHostApplication
                app?.fileLogger?.warn("service", "Uncaught service coroutine error: ${throwable.message}")
            }
        }
    )
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var notifJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MineHostApplication
        runCatching {
            startInForeground(buildNotification("MineHost Bedrock", "Preparando hospedagem..."))
        }.onFailure { err ->
            app.fileLogger.warn("service", "startInForeground warning: ${err.message}")
        }

        when (intent?.action) {
            ACTION_START_HOSTING, ACTION_START_HOSTING_AND_MAIN -> {
                val alsoStartMain = intent.action == ACTION_START_HOSTING_AND_MAIN
                serviceScope.launch {
                    val activeId = app.preferences.activeServerId.first()
                    val profile = app.database.serverProfileDao().getById(activeId)
                        ?.let { ProfileMapper.fromEntity(it) } ?: ServerProfile()
                    val lobby = app.preferences.currentLobby()
                    val policy = app.preferences.currentAutomation()
                    val plugins = app.preferences.currentPlugins()
                    app.orchestrator.startHosting(profile, lobby, policy, plugins)
                    startNotificationUpdater(app)
                    if (alsoStartMain && app.orchestrator.snapshot.value.hostingActive) {
                        app.orchestrator.startMainServer("Manual")
                    }
                }
            }
            ACTION_START_MAIN -> {
                serviceScope.launch { app.orchestrator.startMainServer("Notificação") }
            }
            ACTION_STOP_MAIN -> {
                serviceScope.launch { app.orchestrator.stopMainServer("Parado pela notificação") }
            }
            ACTION_STOP_ALL -> {
                serviceScope.launch {
                    app.orchestrator.stopAllHosting()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    private fun startNotificationUpdater(app: MineHostApplication) {
        notifJob?.cancel()
        notifJob = serviceScope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            while (isActive) {
                val snap = app.orchestrator.snapshot.value
                val telem = app.telemetryMonitor.telemetry.value
                val mainLabel = when (snap.mainState) {
                    ProcessState.ONLINE -> "Principal: ON (${snap.mainPlayers.size}/${snap.maxPlayers})"
                    ProcessState.STARTING -> "Principal: Iniciando ${snap.mainBootPercent}%"
                    ProcessState.STOPPING -> "Principal: Salvando..."
                    ProcessState.ERROR -> "Principal: Erro"
                    ProcessState.STOPPED -> "Principal: Standby (0 MB)"
                }
                val title = "MineHost • Lobby ${if (snap.lobbyState == ProcessState.ONLINE) "ON" else "..."} | $mainLabel"
                val totalRss = (telem.proxyRssMb + telem.lobbyRssMb + telem.mainRssMb).toInt()
                val text = "Temp: ${telem.batteryTempCelsius}°C • RAM Motor: ${totalRss}MB • Lobby: ${snap.lobbyPlayers.size} jog."
                nm.notify(NOTIF_ID, buildNotification(title, text))
                delay(3000)
            }
        }
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val startMainPi = PendingIntent.getService(
            this, 1,
            Intent(this, MineHostForegroundService::class.java).setAction(ACTION_START_MAIN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopMainPi = PendingIntent.getService(
            this, 2,
            Intent(this, MineHostForegroundService::class.java).setAction(ACTION_STOP_MAIN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAllPi = PendingIntent.getService(
            this, 3,
            Intent(this, MineHostForegroundService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Ligar Mundo", startMainPi)
            .addAction(0, "Pausar Mundo", stopMainPi)
            .addAction(0, "Desligar Tudo", stopAllPi)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hospedagem MineHost Bedrock",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantém Proxy, Lobby e Servidor Principal ativos em segundo plano."
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MineHost::HostingWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "MineHost::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = wm.createMulticastLock("MineHost::LanMulticastLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onDestroy() {
        notifJob?.cancel()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        serviceScope.cancel()
        super.onDestroy()
    }
}
