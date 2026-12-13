package com.minehost.bedrock.core.common

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileLogger(private val logFile: File) {
    private val lock = Any()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    init {
        logFile.parentFile?.mkdirs()
    }

    fun info(tag: String, msg: String) = write("INFO", tag, msg)
    fun warn(tag: String, msg: String) = write("WARN", tag, msg)
    fun error(tag: String, msg: String, t: Throwable? = null) {
        val full = if (t != null) "$msg | ${t.javaClass.simpleName}: ${t.message}" else msg
        write("ERROR", tag, full)
    }

    private fun write(level: String, tag: String, msg: String) {
        synchronized(lock) {
            rotateIfNeeded()
            val line = "${fmt.format(Date())} [$level][$tag] $msg\n"
            runCatching { logFile.appendText(line) }
        }
    }

    fun readTail(maxLines: Int = 200): List<String> = synchronized(lock) {
        if (!logFile.exists()) return emptyList()
        runCatching { logFile.readLines().takeLast(maxLines) }.getOrDefault(emptyList())
    }

    private fun rotateIfNeeded() {
        if (logFile.exists() && logFile.length() > 2 * 1024 * 1024) {
            val prev = File(logFile.parentFile, "${logFile.name}.1")
            if (prev.exists()) prev.delete()
            logFile.renameTo(prev)
        }
    }
}
