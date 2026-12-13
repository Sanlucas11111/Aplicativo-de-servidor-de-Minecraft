package com.minehost.bedrock.core.server

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class FileEntryInfo(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

class ScopedFileExplorer(private val rootDir: File) {

    init {
        rootDir.mkdirs()
    }

    fun resolveSafe(relativePath: String): File {
        val cleaned = relativePath.replace('\\', '/').trim('/')
        val candidate = if (cleaned.isEmpty()) rootDir else File(rootDir, cleaned)
        val rootCanon = rootDir.canonicalPath
        val candCanon = candidate.canonicalPath
        if (candCanon != rootCanon && !candCanon.startsWith("$rootCanon${File.separator}")) {
            throw SecurityException("Acesso negado fora da pasta do servidor: $relativePath")
        }
        return candidate
    }

    fun list(relativePath: String = ""): List<FileEntryInfo> {
        val dir = resolveSafe(relativePath)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val rootCanon = rootDir.canonicalPath
        return (dir.listFiles()?.toList() ?: emptyList())
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .map { file ->
                val rel = file.canonicalPath.removePrefix(rootCanon)
                    .trimStart(File.separatorChar)
                    .replace(File.separatorChar, '/')
                FileEntryInfo(
                    name = file.name,
                    relativePath = rel,
                    isDirectory = file.isDirectory,
                    sizeBytes = if (file.isDirectory) 0L else file.length(),
                    lastModifiedMs = file.lastModified()
                )
            }
    }

    fun readText(relativePath: String, maxBytes: Int = 512 * 1024): String {
        val f = resolveSafe(relativePath)
        if (!f.exists() || !f.isFile) throw IOException("Arquivo não encontrado: $relativePath")
        if (f.length() > maxBytes) {
            throw IOException("Arquivo muito grande para edição (${f.length() / 1024} KB). Máximo: ${maxBytes / 1024} KB.")
        }
        return f.readText()
    }

    fun writeText(relativePath: String, content: String) {
        val f = resolveSafe(relativePath)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    fun createDirectory(relativePath: String): Boolean {
        val dir = resolveSafe(relativePath)
        return dir.mkdirs()
    }

    fun rename(relativePath: String, newName: String): Boolean {
        if (newName.contains('/') || newName.contains('\\') || newName.contains("..") || newName.isBlank()) {
            throw IllegalArgumentException("Nome inválido: $newName")
        }
        val src = resolveSafe(relativePath)
        if (!src.exists()) return false
        val dst = File(src.parentFile ?: rootDir, newName.trim())
        val dstCanon = dst.canonicalPath
        val rootCanon = rootDir.canonicalPath
        if (!dstCanon.startsWith("$rootCanon${File.separator}")) {
            throw SecurityException("Destino fora do escopo")
        }
        return src.renameTo(dst)
    }

    fun delete(relativePath: String): Boolean {
        val target = resolveSafe(relativePath)
        if (target.canonicalPath == rootDir.canonicalPath) {
            throw SecurityException("Não é permitido excluir a pasta raiz")
        }
        return target.deleteRecursively()
    }

    fun importFile(parentRelPath: String, fileName: String, input: InputStream) {
        val cleanName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "importado.bin" }
        val targetRel = if (parentRelPath.isBlank()) cleanName else "$parentRelPath/$cleanName"
        val target = resolveSafe(targetRel)
        target.parentFile?.mkdirs()
        target.outputStream().use { out -> input.copyTo(out, 8192) }
    }

    fun exportFile(relativePath: String, output: OutputStream) {
        val f = resolveSafe(relativePath)
        if (!f.exists() || !f.isFile) throw IOException("Arquivo não encontrado")
        f.inputStream().use { inp -> inp.copyTo(output, 8192) }
    }
}
