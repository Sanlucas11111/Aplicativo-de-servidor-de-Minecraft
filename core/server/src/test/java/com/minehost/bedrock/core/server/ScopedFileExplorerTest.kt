package com.minehost.bedrock.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScopedFileExplorerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun crudOperationsWorkInsideScope() {
        val explorer = ScopedFileExplorer(tempFolder.newFolder("server_root"))
        assertTrue(explorer.createDirectory("config"))
        explorer.writeText("config/ops.json", "[\"steve\"]")
        assertEquals("[\"steve\"]", explorer.readText("config/ops.json"))
        assertTrue(explorer.rename("config/ops.json", "admins.json"))
        assertEquals(1, explorer.list("config").size)
        assertTrue(explorer.delete("config/admins.json"))
        assertTrue(explorer.list("config").isEmpty())
    }

    @Test(expected = SecurityException::class)
    fun pathTraversalIsBlocked() {
        val explorer = ScopedFileExplorer(tempFolder.newFolder("scoped"))
        explorer.resolveSafe("../../etc/passwd")
    }

    @Test(expected = SecurityException::class)
    fun deleteRootIsBlocked() {
        val explorer = ScopedFileExplorer(tempFolder.newFolder("scoped2"))
        assertFalse(explorer.delete(""))
    }
}
