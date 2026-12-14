package com.minehost.bedrock.core.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.minehost.bedrock.core.model.DeviceTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.RandomAccessFile

class HardwareTelemetryMonitor(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val _telemetry = MutableStateFlow(sampleOnce(0f, 0f, 0f))
    val telemetry: StateFlow<DeviceTelemetry> = _telemetry.asStateFlow()

    private var prevIdle = 0L
    private var prevTotal = 0L

    @Volatile
    private var proxyRss = 0f

    @Volatile
    private var lobbyRss = 0f

    @Volatile
    private var mainRss = 0f

    fun updateProcessRss(proxyMb: Float, lobbyMb: Float, mainMb: Float) {
        proxyRss = proxyMb
        lobbyRss = lobbyMb
        mainRss = mainMb
        _telemetry.update { it.copy(proxyRssMb = proxyMb, lobbyRssMb = lobbyMb, mainRssMb = mainMb) }
    }

    fun start() {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                _telemetry.value = sampleOnce(proxyRss, lobbyRss, mainRss)
                delay(2500L)
            }
        }
    }

    fun sampleOnce(proxyMb: Float, lobbyMb: Float, mainMb: Float): DeviceTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempC = tempTenths / 10.0f
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val chargerType = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "Carregador Tomada (AC)"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Sem fio"
            else -> "Bateria"
        }

        val statPath = context.getExternalFilesDir(null) ?: Environment.getDataDirectory()
        val stat = StatFs(statPath.absolutePath)
        val freeStorageMb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        val totalStorageMb = (stat.blockCountLong * stat.blockSizeLong) / (1024L * 1024L)

        val abis = Build.SUPPORTED_ABIS.toList()
        val is32Bit = Build.SUPPORTED_64_BIT_ABIS.isEmpty()
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val isLowRamPreset = totalRamMb in 1..3600 || model.contains("K40", ignoreCase = true) || model.contains("LM-X430", ignoreCase = true)

        return DeviceTelemetry(
            deviceModel = model,
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            primaryAbi = abis.firstOrNull() ?: "armeabi-v7a",
            supportedAbis = abis,
            is32BitOs = is32Bit,
            isLgK40sPresetRecommended = isLowRamPreset,
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            proxyRssMb = proxyMb,
            lobbyRssMb = lobbyMb,
            mainRssMb = mainMb,
            cpuLoadPercent = readCpuUsagePercent(),
            batteryTempCelsius = tempC,
            isCharging = isCharging,
            chargerType = chargerType,
            freeStorageMb = freeStorageMb,
            totalStorageMb = totalStorageMb
        )
    }

    private fun readCpuUsagePercent(): Float {
        return runCatching {
            RandomAccessFile("/proc/stat", "r").use { raf ->
                val line = raf.readLine() ?: return 0f
                val parts = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                if (parts.size < 4) return 0f
                val idle = parts[3] + (parts.getOrNull(4) ?: 0L)
                val total = parts.sum()
                val diffIdle = idle - prevIdle
                val diffTotal = total - prevTotal
                prevIdle = idle
                prevTotal = total
                if (diffTotal <= 0L) return 0f
                val pct = (1.0f - diffIdle.toFloat() / diffTotal.toFloat()) * 100f
                pct.coerceIn(0f, 100f)
            }
        }.getOrDefault(0f)
    }
}
