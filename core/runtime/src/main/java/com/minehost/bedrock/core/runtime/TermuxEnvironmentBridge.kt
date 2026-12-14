package com.minehost.bedrock.core.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class ShellExecutionResult(
    val exitCode: Int,
    val lines: List<String>
)

/**
 * Clean-room MIT bridge inspired by Termux execution internals:
 * 1. Embedded rootless POSIX shell inside the app sandbox (no Termux required).
 * 2. Optional official com.termux.RUN_COMMAND bridge if the user chooses to install Termux.
 */
object TermuxEnvironmentBridge {

    const val TERMUX_PACKAGE = "com.termux"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"

    fun isTermuxInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun hasRunCommandPermission(context: Context): Boolean = runCatching {
        context.checkSelfPermission(PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun openTermuxApp(context: Context): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun exportHelperScript(workDir: File): File {
        workDir.mkdirs()
        val script = File(workDir, "termux-minehost-info.sh")
        script.writeText(
            """
            #!/data/data/com.termux/files/usr/bin/sh
            echo "=== MineHost Bedrock Environment ==="
            echo "Diretorio de dados: ${workDir.absolutePath}"
            uname -a
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
        runCatching { script.setExecutable(true, false) }
        return script
    }

    fun runInExternalTermux(
        context: Context,
        executablePath: String,
        arguments: Array<String> = emptyArray(),
        workDirPath: String = "/data/data/com.termux/files/home",
        background: Boolean = false
    ): Boolean = runCatching {
        if (!isTermuxInstalled(context) || !hasRunCommandPermission(context)) return false
        val intent = Intent().apply {
            setClassName(TERMUX_PACKAGE, "com.termux.app.RunCommandService")
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", executablePath)
            if (arguments.isNotEmpty()) {
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arguments)
            }
            putExtra("com.termux.RUN_COMMAND_WORKDIR", workDirPath)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
        }
        context.startService(intent)
        true
    }.getOrDefault(false)

    suspend fun executeEmbeddedShell(
        context: Context,
        workDir: File,
        rawCommand: String,
        timeoutSeconds: Long = 8
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) {
            return@withContext ShellExecutionResult(0, listOf("[Terminal] Digite um comando (ex: uname -a, ip addr, ps, df -h)."))
        }

        val effectiveCmd = when (cmd.lowercase()) {
            "help", "ajuda" -> return@withContext ShellExecutionResult(
                0,
                listOf(
                    "[Terminal Nativo MineHost (POSIX sem root)]",
                    "Exemplos: uname -a | ip addr | ps | df -h | cat /proc/meminfo | netstat -tuln | ping -c 2 1.1.1.1 | env",
                    "Dica: o motor Bedrock (libminehost_engine.so) está no PATH."
                )
            )
            "meminfo" -> "cat /proc/meminfo | head -n 12"
            "portas", "ports" -> "cat /proc/net/tcp /proc/net/udp 2>/dev/null | head -n 30"
            else -> cmd
        }

        runCatching {
            workDir.mkdirs()
            val pb = ProcessBuilder("/system/bin/sh", "-c", effectiveCmd)
            pb.directory(workDir)
            pb.redirectErrorStream(true)
            ManagedProcess.populatePosixEnvironment(pb.environment(), context, workDir)

            val proc = pb.start()
            proc.outputStream.close()
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val collected = mutableListOf<String>()
                var line = reader.readLine()
                while (line != null && collected.size < 250) {
                    collected += line
                    line = reader.readLine()
                }
                collected
            }
            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@withContext ShellExecutionResult(
                    124,
                    output + "[Terminal] Tempo limite de ${timeoutSeconds}s atingido."
                )
            }
            val code = proc.exitValue()
            val finalLines = if (output.isEmpty()) {
                listOf("[Terminal] Comando finalizado (código $code).")
            } else {
                output
            }
            ShellExecutionResult(code, finalLines)
        }.getOrElse { err ->
            ShellExecutionResult(1, listOf("[Terminal] Erro ao executar: ${err.message}"))
        }
    }
}
