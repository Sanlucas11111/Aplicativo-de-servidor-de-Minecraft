package com.minehost.bedrock.core.server

import android.content.Context
import java.io.File

/**
 * Manages persistent server files on disk.
 * Stored under app external files dir (preserved across APK updates) with internal fallback.
 */
class ServerStorageLayout(val rootDir: File) {

    constructor(context: Context) : this(
        File(context.getExternalFilesDir(null) ?: context.filesDir, "MineHost")
    )

    val serverDir: File get() = File(rootDir, "server")
    val worldDir: File get() = File(rootDir, "world")
    val extraWorldsDir: File get() = File(rootDir, "worlds")
    val playersDir: File get() = File(rootDir, "players")
    val addonsDir: File get() = File(rootDir, "addons")
    val resourcePacksDir: File get() = File(addonsDir, "resource_packs")
    val behaviorPacksDir: File get() = File(addonsDir, "behavior_packs")
    val pluginsDir: File get() = File(rootDir, "plugins")
    val configDir: File get() = File(rootDir, "config")
    val logsDir: File get() = File(rootDir, "logs")
    val backupsDir: File get() = File(rootDir, "backups")
    val keysDir: File get() = File(rootDir, "keys")
    val appLogsDir: File get() = File(rootDir, "app-logs")

    fun ensureDirectories() {
        listOf(
            rootDir, serverDir, worldDir, extraWorldsDir, playersDir,
            addonsDir, resourcePacksDir, behaviorPacksDir,
            pluginsDir, configDir, logsDir, backupsDir, keysDir, appLogsDir
        ).forEach { it.mkdirs() }
    }

    fun resolveWorldDir(folderName: String): File {
        val clean = folderName.trim().ifEmpty { "world" }
        return if (clean == "world") worldDir else File(extraWorldsDir, clean)
    }

    fun topLevelFolders(): List<File> = listOf(
        worldDir, addonsDir, pluginsDir, configDir, logsDir, backupsDir, serverDir, keysDir
    )
}
