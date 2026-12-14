package com.minehost.bedrock.core.server

import com.minehost.bedrock.core.common.SafeZipUtils
import com.minehost.bedrock.core.model.WorldSummary
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class WorldManager(private val layout: ServerStorageLayout) {

    fun listWorlds(activeWorldFolder: String): List<WorldSummary> {
        layout.ensureDirectories()
        val candidates = mutableListOf<File>()
        candidates += layout.worldDir
        layout.extraWorldsDir.listFiles()?.filter { it.isDirectory }?.forEach { candidates += it }

        return candidates.map { dir ->
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val nameFile = File(dir, "levelname.txt")
            val display = if (nameFile.exists()) nameFile.readText().trim().ifEmpty { dir.name } else dir.name
            WorldSummary(
                folderName = dir.name,
                displayName = display,
                sizeBytes = size,
                isActive = dir.name == activeWorldFolder,
                lastModifiedMs = dir.lastModified()
            )
        }.sortedByDescending { it.isActive }
    }

    fun createWorld(folderRaw: String, displayName: String): WorldSummary {
        layout.ensureDirectories()
        val base = sanitizeWorldFolder(folderRaw)
        var clean = base
        var dir = layout.resolveWorldDir(clean)
        var idx = 2
        while (dir.exists() && (dir.listFiles()?.isNotEmpty() == true)) {
            clean = "${base}_$idx"
            dir = layout.resolveWorldDir(clean)
            idx++
        }
        dir.mkdirs()
        val label = displayName.trim().ifEmpty { clean }
        File(dir, "levelname.txt").writeText(label, Charsets.UTF_8)
        return WorldSummary(
            folderName = dir.name,
            displayName = label,
            sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            isActive = false,
            lastModifiedMs = System.currentTimeMillis()
        )
    }

    fun importMcWorld(worldName: String, input: InputStream): WorldSummary {
        layout.ensureDirectories()
        val folder = sanitizeWorldFolder(worldName)
        val targetDir = layout.resolveWorldDir(folder)
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        SafeZipUtils.unzipSafely(input, targetDir)

        // If archive had a single top-level directory containing level.dat or db/, flatten it
        val children = targetDir.listFiles()?.toList().orEmpty()
        if (children.size == 1 && children[0].isDirectory && !File(targetDir, "db").exists()) {
            val nested = children[0]
            nested.listFiles()?.forEach { f ->
                f.renameTo(File(targetDir, f.name))
            }
            nested.deleteRecursively()
        }
        val dbDir = File(targetDir, "db").apply { mkdirs() }
        File(dbDir, "LOCK").takeIf { it.exists() }?.delete()
        val label = File(targetDir, "levelname.txt").takeIf { it.exists() }?.readText()?.trim()
            ?.ifEmpty { worldName } ?: worldName
        return WorldSummary(
            folderName = targetDir.name,
            displayName = label,
            sizeBytes = targetDir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            isActive = false,
            lastModifiedMs = System.currentTimeMillis()
        )
    }

    fun exportMcWorld(folderName: String, output: OutputStream) {
        val dir = layout.resolveWorldDir(folderName)
        val tmpZip = File(layout.backupsDir, "export_${dir.name}_${System.currentTimeMillis()}.mcworld")
        try {
            SafeZipUtils.zipDirectory(dir, tmpZip)
            tmpZip.inputStream().use { it.copyTo(output, 8192) }
        } finally {
            tmpZip.delete()
        }
    }

    fun deleteWorld(folderName: String, activeWorldFolder: String): Boolean {
        if (folderName == activeWorldFolder || folderName == "world") {
            return false
        }
        val dir = layout.resolveWorldDir(folderName)
        return dir.deleteRecursively()
    }

    private fun sanitizeWorldFolder(raw: String): String {
        val clean = raw.lowercase().replace(Regex("[^a-z0-9_-]"), "_").trim('_')
        return if (clean.isEmpty() || clean == "world") "mundo_${System.currentTimeMillis() % 10000}" else clean
    }
}
