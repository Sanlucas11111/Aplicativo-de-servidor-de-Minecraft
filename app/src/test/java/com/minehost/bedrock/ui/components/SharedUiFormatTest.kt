package com.minehost.bedrock.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedUiFormatTest {

    @Test
    fun stripMinecraftCodesRemovesSectionFormatting() {
        assertEquals("MineHost - Amigos", stripMinecraftCodes("§aMineHost §7- §fAmigos"))
        assertEquals("Lobby Espera", stripMinecraftCodes("§eLobby §lEspera§r"))
    }

    @Test
    fun formatBedrockMotdParsesMcpePongCleanly() {
        val raw = "MCPE;§eMineHost Lobby;2259;1.26.70;1;16;123456;Sub;Survival;1;19132;19132;"
        assertEquals("MineHost Lobby (v1.26.70 • 1/16 jog.)", formatBedrockMotd(raw))
    }
}
