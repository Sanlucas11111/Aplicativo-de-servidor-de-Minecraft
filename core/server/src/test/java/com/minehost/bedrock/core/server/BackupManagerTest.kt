package com.minehost.bedrock.core.server

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createAndRestoreBackupPreservesWorldFiles() = runBlocking {
        val layout = ServerStorageLayout(tempFolder.newFolder("minehost_root"))
        layout.ensureDirectories()
        File(layout.worldDir, "levelname.txt").writeText("Mundo Principal")
        File(layout.worldDir, "db").apply { mkdirs() }.let { db ->
            File(db, "CURRENT").writeText("MANIFEST-000001")
        }

        val mgr = BackupManager(layout)
        val record = mgr.createBackup("world", isAutomatic = false)
        assertTrue(record.sizeBytes > 0)
        assertTrue(record.sha256.length == 64)

        // Mutate world and restore
        File(layout.worldDir, "levelname.txt").writeText("Mundo Corrompido")
        assertTrue(mgr.restoreBackup(record, "world"))
        assertEquals("Mundo Principal", File(layout.worldDir, "levelname.txt").readText())
    }
}
