package com.minehost.bedrock.core.server

import com.minehost.bedrock.core.common.HashUtils
import com.minehost.bedrock.core.common.SafeZipUtils
import com.minehost.bedrock.core.database.BackupDao
import com.minehost.bedrock.core.database.toEntity
import com.minehost.bedrock.core.database.toModel
import com.minehost.bedrock.core.model.BackupRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Serializable
data class BackupManifest(
    val id: String,
    val worldFolder: String,
    val createdAtMs: Long,
    val isAutomatic: Boolean
)

class BackupManager(
    private val layout: ServerStorageLayout,
    private val backupDao: BackupDao? = null
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun observeBackups(): Flow<List<BackupRecord>>? =
        backupDao?.observeAll()?.map { list -> list.map { it.toModel() } }

    fun listDiskBackups(): List<BackupRecord> {
        layout.ensureDirectories()
        return (layout.backupsDir.listFiles()?.toList() ?: emptyList())
            .filter { it.isFile && it.extension.equals("zip", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .map { f ->
                BackupRecord(
                    id = f.nameWithoutExtension,
                    fileName = f.name,
                    worldName = f.nameWithoutExtension.substringBefore('_'),
                    sha256 = "",
                    sizeBytes = f.length(),
                    createdAtMs = f.lastModified(),
                    isAutomatic = f.name.startsWith("auto_") || f.name.startsWith("pre_restore_")
                )
            }
    }

    suspend fun createBackup(worldFolder: String, isAutomatic: Boolean = false): BackupRecord {
        layout.ensureDirectories()
        val worldDir = layout.resolveWorldDir(worldFolder)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val prefix = if (isAutomatic) "auto" else "backup"
        val fileName = "${prefix}_${worldFolder}_$stamp.zip"
        val targetZip = File(layout.backupsDir, fileName)

        val staging = File(layout.backupsDir, ".staging_${System.currentTimeMillis()}")
        try {
            staging.mkdirs()
            val stagedWorld = File(staging, "world")
            if (worldDir.exists()) {
                worldDir.copyRecursively(stagedWorld, overwrite = true)
            } else {
                stagedWorld.mkdirs()
            }
            val id = UUID.randomUUID().toString()
            val manifest = BackupManifest(id = id, worldFolder = worldFolder, createdAtMs = System.currentTimeMillis(), isAutomatic = isAutomatic)
            File(staging, "minehost_backup.json").writeText(json.encodeToString(manifest))
            SafeZipUtils.zipDirectory(staging, targetZip)
            val sha = HashUtils.sha256(targetZip)
            val record = BackupRecord(
                id = id,
                fileName = fileName,
                worldName = worldFolder,
                sha256 = sha,
                sizeBytes = targetZip.length(),
                createdAtMs = manifest.createdAtMs,
                isAutomatic = isAutomatic
            )
            backupDao?.upsert(record.toEntity())
            if (isAutomatic) {
                pruneAutoBackups(keep = 5)
            }
            return record
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun pruneAutoBackups(keep: Int = 5) {
        val autos = listDiskBackups().filter { it.fileName.startsWith("auto_") }
        if (autos.size <= keep) return
        autos.drop(keep).forEach { old ->
            File(layout.backupsDir, old.fileName).delete()
            backupDao?.deleteById(old.id)
        }
    }

    suspend fun restoreBackup(record: BackupRecord, targetWorldFolder: String): Boolean {
        val zipFile = File(layout.backupsDir, record.fileName)
        if (!zipFile.exists()) return false
        if (record.sha256.isNotBlank()) {
            val actual = HashUtils.sha256(zipFile)
            if (!actual.equals(record.sha256, ignoreCase = true)) {
                throw IllegalStateException("Falha na verificação SHA-256 do backup ${record.fileName}")
            }
        }
        // Safety backup before overwriting world
        val targetDir = layout.resolveWorldDir(targetWorldFolder)
        if (targetDir.exists() && (targetDir.listFiles()?.isNotEmpty() == true)) {
            createBackup(targetWorldFolder, isAutomatic = true)
        }

        val tempExtract = File(layout.backupsDir, ".restore_${System.currentTimeMillis()}")
        try {
            SafeZipUtils.unzipSafely(zipFile, tempExtract)
            val sourceWorld = File(tempExtract, "world").takeIf { it.exists() } ?: tempExtract
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.mkdirs()
            sourceWorld.copyRecursively(targetDir, overwrite = true)
            return true
        } finally {
            tempExtract.deleteRecursively()
        }
    }

    suspend fun deleteBackup(record: BackupRecord): Boolean {
        val f = File(layout.backupsDir, record.fileName)
        val deleted = if (f.exists()) f.delete() else true
        backupDao?.deleteById(record.id)
        return deleted
    }

    fun exportBackup(record: BackupRecord, output: OutputStream) {
        val f = File(layout.backupsDir, record.fileName)
        f.inputStream().use { it.copyTo(output, 8192) }
    }
}
