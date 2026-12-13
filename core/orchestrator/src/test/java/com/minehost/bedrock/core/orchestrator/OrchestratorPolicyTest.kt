package com.minehost.bedrock.core.orchestrator

import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.LobbyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestratorPolicyTest {

    @Test
    fun autoWakeRespectsChargerAndThermalGuard() {
        val policy = AutomationPolicy(
            autoWakeOnJoin = true,
            requireChargerForAutoWake = true,
            thermalPauseCelsius = 45.0f
        )
        assertFalse(OrchestratorPolicy.canAutoWake(policy, isCharging = false, batteryTempCelsius = 35.0f).first)
        assertFalse(OrchestratorPolicy.canAutoWake(policy, isCharging = true, batteryTempCelsius = 46.0f).first)
        assertTrue(OrchestratorPolicy.canAutoWake(policy, isCharging = true, batteryTempCelsius = 38.0f).first)
    }

    @Test
    fun idleAutoStopTriggersOnlyWhenEmptyForConfiguredMinutes() {
        val policy = AutomationPolicy(autoStopEmptyEnabled = true, autoStopIdleMinutes = 10)
        assertFalse(OrchestratorPolicy.shouldAutoStopForIdle(policy, mainPlayerCount = 1, idleSeconds = 999))
        assertFalse(OrchestratorPolicy.shouldAutoStopForIdle(policy, mainPlayerCount = 0, idleSeconds = 599))
        assertTrue(OrchestratorPolicy.shouldAutoStopForIdle(policy, mainPlayerCount = 0, idleSeconds = 600))
    }

    @Test
    fun progressiveLobbyMessageMapsToPhases() {
        val lobby = LobbyConfig()
        assertTrue(OrchestratorPolicy.messageForBootPercent(lobby, 10).contains("Bem-vindo"))
        assertTrue(OrchestratorPolicy.messageForBootPercent(lobby, 98).contains("Quase tudo pronto"))
        assertEquals(6, lobby.waitingMessages.size)
    }
}
