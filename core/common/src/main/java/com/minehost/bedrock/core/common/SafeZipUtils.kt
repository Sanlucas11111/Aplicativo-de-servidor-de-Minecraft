package com.minehost.bedrock.core.common

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object SafeZipUtils {

    fun zipDirectory(sourceDir: File, targetZip: File, excludeDirNames: Set<String> = emptySet()) {
        targetZip.parentFile?.mkdirs()
        val baseCanonical = sourceDir.canonicalPath
        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZip))).use { zos ->
            if (!sourceDir.exists()) return
            sourceDir.walkTopDown()
                .onEnter { dir -> dir.name !in excludeDirNames }
                .forEach { file ->
                    if (file.canonicalPath == baseCanonical) return@forEach
                    val rel = file.canonicalPath.removePrefix(baseCanonical).trimStart(File.separatorChar)
                        .replace(File.separatorChar, '/')
                    if (rel.isEmpty()) return@forEach
                    if (file.isDirectory) {
                        zos.putNextEntry(ZipEntry("$rel/"))
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(ZipEntry(rel))
                        FileInputStream(file).use { fis -> fis.copyTo(zos, 8192) }
                        zos.closeEntry()
                    }
                }
        }
    }

    fun unzipSafely(zipFile: File, destDir: File) {
        FileInputStream(zipFile).use { fis -> unzipSafely(fis, destDir) }
    }

    fun unzipSafely(inputStream: InputStream, destDir: File) {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("/") || name.contains("..")) {
                    throw IOException("Blocked unsafe zip entry: $name")
                }
                val outFile = File(destDir, name)
                val outCanonical = outFile.canonicalPath
                if (outCanonical != canonicalDest && !outCanonical.startsWith("$canonicalDest${File.separator}")) {
                    throw IOException("Blocked zip slip entry: $name")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos, 8192) }
                }
                zis.closeEntry()
            }
        }
    }
}
