package com.minehost.bedrock.core.orchestrator

import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.LobbyConfig

object OrchestratorPolicy {

    fun canAutoWake(
        policy: AutomationPolicy,
        isCharging: Boolean,
        batteryTempCelsius: Float
    ): Pair<Boolean, String?> {
        if (!policy.autoWakeOnJoin) {
            return false to "Inicialização automática desativada nas configurações."
        }
        if (policy.requireChargerForAutoWake && !isCharging) {
            return false to "Aguardando celular ser conectado ao carregador para ligar o servidor."
        }
        if (batteryTempCelsius >= policy.thermalPauseCelsius) {
            return false to "Proteção térmica ativa (${batteryTempCelsius}°C >= ${policy.thermalPauseCelsius}°C)."
        }
        return true to null
    }

    fun shouldAutoStopForIdle(
        policy: AutomationPolicy,
        mainPlayerCount: Int,
        idleSeconds: Long
    ): Boolean {
        if (!policy.autoStopEmptyEnabled || policy.autoStopIdleMinutes <= 0) return false
        if (mainPlayerCount > 0) return false
        return idleSeconds >= policy.autoStopIdleMinutes * 60L
    }

    fun shouldPauseForThermal(
        policy: AutomationPolicy,
        batteryTempCelsius: Float
    ): Boolean = batteryTempCelsius >= policy.thermalPauseCelsius

    fun messageForBootPercent(lobby: LobbyConfig, percent: Int): String {
        val msgs = lobby.waitingMessages.filter { it.isNotBlank() }
        if (msgs.isEmpty()) return "Iniciando servidor principal..."
        val idx = when {
            percent < 20 -> 0
            percent < 40 -> 1
            percent < 60 -> 2
            percent < 80 -> 3
            percent < 95 -> 4
            else -> 5
        }.coerceAtMost(msgs.lastIndex)
        return msgs[idx]
    }
}
