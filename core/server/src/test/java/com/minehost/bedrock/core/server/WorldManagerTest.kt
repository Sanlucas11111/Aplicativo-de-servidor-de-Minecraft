package com.minehost.bedrock.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorldManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createWorldDeduplicatesExistingNonEmptyFolderAndPreservesUtf8() {
        val layout = ServerStorageLayout(tempFolder.newFolder("minehost_root"))
        val wm = WorldManager(layout)

        val first = wm.createWorld("Meu Mundo", "Meu Mundo")
        assertEquals("meu_mundo", first.folderName)
        val firstDir = layout.resolveWorldDir(first.folderName)
        assertTrue(File(firstDir, "levelname.txt").exists())

        // Write a dummy level.dat to simulate an initialized world
        File(firstDir, "level.dat").writeText("stub", Charsets.UTF_8)

        val second = wm.createWorld("Meu Mundo", "Sobrevivência & Aventura")
        assertEquals("meu_mundo_2", second.folderName)
        assertEquals("Sobrevivência & Aventura", second.displayName)
        assertEquals("Sobrevivência & Aventura", File(layout.resolveWorldDir("meu_mundo_2"), "levelname.txt").readText(Charsets.UTF_8))
    }
}
