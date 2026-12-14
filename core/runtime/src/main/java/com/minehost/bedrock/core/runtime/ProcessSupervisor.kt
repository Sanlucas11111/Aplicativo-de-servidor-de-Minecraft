package com.minehost.bedrock.core.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import com.minehost.bedrock.core.common.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

@Serializable
data class EngineMetricsLine(
    val role: String = "",
    val rss_mb: Float = 0f,
    val heap_mb: Float = 0f,
    val sys_mb: Float = 0f,
    val players: Int = 0,
    val max_players: Int = 0,
    val target: String = ""
)

class ManagedProcess(
    val role: String,
    private val context: Context,
    private val logger: FileLogger,
    private val scope: CoroutineScope,
    private val maxLines: Int = 1200,
    private val onMetricsUpdate: (EngineMetricsLine) -> Unit = {}
) {
    companion object {
        private val ENGINE_MARKERS = listOf("libminehost_engine.so", "libfrpc.so", "libplayit.so")

        /**
         * Prepares a Termux-compatible POSIX environment directory tree inside app storage
         * (HOME, TMPDIR, PREFIX, PATH, SSL_CERT_DIR, UTF-8) without needing root or external Termux.
         */
        fun populatePosixEnvironment(env: MutableMap<String, String>, context: Context, workDir: File) {
            val usrDir = File(workDir, "usr").apply { mkdirs() }
            val tmpDir = File(usrDir, "tmp").apply { mkdirs() }
            val homeDir = File(workDir, "home").apply { mkdirs() }
            val xdgCfg = File(homeDir, ".config").apply { mkdirs() }
            val xdgData = File(homeDir, ".local/share").apply { mkdirs() }
            val nativeDir = context.applicationInfo.nativeLibraryDir
            env["HOME"] = homeDir.absolutePath
            env["XDG_CONFIG_HOME"] = xdgCfg.absolutePath
            env["XDG_DATA_HOME"] = xdgData.absolutePath
            env["TMPDIR"] = tmpDir.absolutePath
            env["TEMP"] = tmpDir.absolutePath
            env["TMP"] = tmpDir.absolutePath
            env["PREFIX"] = usrDir.absolutePath
            env["PATH"] = "$nativeDir:/system/bin:/system/xbin"
            env["LANG"] = "C.UTF-8"
            env["TERM"] = "xterm-256color"
            env["SSL_CERT_DIR"] = "/system/etc/security/cacerts:/apex/com.android.conscrypt/cacerts"
        }

        fun killOrphanedEngineProcesses(logger: FileLogger): Int {
            val myPid = android.os.Process.myPid()
            var killed = 0
            val procDir = File("/proc")
            val entries = runCatching { procDir.listFiles() }.getOrNull() ?: return 0
            for (entry in entries) {
                val pid = entry.name.toIntOrNull() ?: continue
                if (pid <= 1 || pid == myPid) continue
                val cmdFile = File(entry, "cmdline")
                val cmdLine = runCatching {
                    cmdFile.readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ').trim()
                }.getOrNull() ?: continue
                if (cmdLine.isEmpty()) continue
                if (ENGINE_MARKERS.any { cmdLine.contains(it) }) {
                    runCatching {
                        android.os.Process.killProcess(pid)
                        killed++
                        logger.info("cleanup", "Encerrado processo órfão pid=$pid ($cmdLine)")
                    }
                }
            }
            return killed
        }
    }
    private val json = Json { ignoreUnknownKeys = true }

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _metrics = MutableStateFlow(EngineMetricsLine(role = role))
    val metrics: StateFlow<EngineMetricsLine> = _metrics.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private var readerJob: Job? = null

    fun start(
        binary: File,
        args: List<String>,
        workDir: File,
        maxRamMb: Int,
        logFile: File? = null,
        onLine: (String) -> Unit = {},
        onExit: (Int) -> Unit = {}
    ) {
        stopSync()
        workDir.mkdirs()
        logFile?.parentFile?.mkdirs()

        val cmd = listOf(binary.absolutePath) + args
        val pb = ProcessBuilder(cmd)
        pb.directory(workDir)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            populatePosixEnvironment(this, context, workDir)
            put("MINEHOST_MAX_RAM_MB", maxRamMb.toString())
            put("MINEHOST_DNS", resolveActiveDnsList())
            put("MINEHOST_LOCAL_IPS", resolveLocalIpv4List())
            put("MINEHOST_WATCH_STDIN", "1")
            put("MINEHOST_PARENT_PID", android.os.Process.myPid().toString())
            put("GOGC", "75")
        }

        val proc = try {
            pb.start()
        } catch (t: Throwable) {
            val fatalMsg = "[MINEHOST_FATAL] Falha ao executar ${binary.name}: ${t.message ?: t.javaClass.simpleName}"
            _isRunning.value = false
            _metrics.value = EngineMetricsLine(role = role)
            onMetricsUpdate(_metrics.value)
            process = null
            stdinWriter = null
            appendLog(fatalMsg)
            logFile?.let { f -> runCatching { f.appendText("$fatalMsg\n", Charsets.UTF_8) } }
            logger.warn(role, fatalMsg)
            onLine(fatalMsg)
            onExit(-1)
            return
        }
        process = proc
        stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        _isRunning.value = true
        appendLog("[minehost] Iniciado processo $role (${binary.name} ${args.joinToString(" ")})")
        logger.info(role, "Process started: ${cmd.joinToString(" ")}")

        readerJob = scope.launch(Dispatchers.IO) {
            try {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("[MINEHOST_METRICS] ")) {
                            val raw = line.removePrefix("[MINEHOST_METRICS] ").trim()
                            runCatching { json.decodeFromString<EngineMetricsLine>(raw) }
                                .onSuccess {
                                    _metrics.value = it
                                    onMetricsUpdate(it)
                                }
                        } else {
                            appendLog(line)
                            logFile?.let { f -> runCatching { f.appendText("$line\n", Charsets.UTF_8) } }
                        }
                        onLine(line)
                    }
                }
            } catch (t: Throwable) {
                logger.warn(role, "Log reader interrupted: ${t.message}")
            } finally {
                val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                _isRunning.value = false
                _metrics.value = EngineMetricsLine(role = role)
                onMetricsUpdate(_metrics.value)
                stdinWriter = null
                process = null
                appendLog("[minehost] Processo $role encerrado (código $exit)")
                if (exit == 137 || exit == 9) {
                    appendLog("[minehost] [AVISO TERMUX/ANDROID] Processo $role encerrado pelo Android (SIGKILL / código $exit - Phantom Process Killer ou Economia de Bateria). Veja a tela Desempenho para liberar processos filhos!")
                }
                logger.info(role, "Process exited with code $exit")
                onExit(exit)
            }
        }
    }

    suspend fun sendCommand(command: String): Boolean = withContext(Dispatchers.IO) {
        val writer = stdinWriter ?: return@withContext false
        runCatching {
            writer.write(command.trim())
            writer.newLine()
            writer.flush()
            appendLog("> $command")
            true
        }.getOrDefault(false)
    }

    fun appendExternalLog(line: String, logFile: File? = null) {
        appendLog(line)
        logFile?.let { f -> runCatching { f.parentFile?.mkdirs(); f.appendText("$line\n", Charsets.UTF_8) } }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun stopSync(timeoutSeconds: Long = 6) {
        val proc = process ?: return
        runCatching {
            stdinWriter?.close()
            proc.destroy()
            if (!proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                proc.waitFor(2, TimeUnit.SECONDS)
            }
        }
        readerJob?.cancel()
        _isRunning.value = false
        _metrics.value = EngineMetricsLine(role = role)
        onMetricsUpdate(_metrics.value)
        process = null
        stdinWriter = null
    }

    private fun appendLog(line: String) {
        val current = _logs.value
        val next = if (current.size >= maxLines) {
            current.drop(current.size - maxLines + 1) + line
        } else {
            current + line
        }
        _logs.value = next
    }

    private fun resolveActiveDnsList(): String {
        val servers = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val props = cm?.getLinkProperties(network)
            props?.dnsServers?.mapNotNull { it.hostAddress }?.filter { it.isNotBlank() }
        }.getOrNull().orEmpty()
        return if (servers.isNotEmpty()) {
            (servers + listOf("1.1.1.1", "8.8.8.8")).distinct().joinToString(",")
        } else {
            "1.1.1.1,8.8.8.8"
        }
    }

    private fun resolveLocalIpv4List(): String {
        val ips = mutableListOf("127.0.0.1")
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val collectFromLink: (LinkProperties?) -> Unit = { props ->
                    props?.linkAddresses?.forEach { la ->
                        val addr = la.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            addr.hostAddress?.let { ips += it }
                        }
                    }
                }
                collectFromLink(cm.getLinkProperties(cm.activeNetwork))
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { net ->
                    collectFromLink(cm.getLinkProperties(net))
                }
            }
        }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.let { ips += it }
                    }
                }
            }
        }
        return ips.distinct().joinToString(",")
    }
}
