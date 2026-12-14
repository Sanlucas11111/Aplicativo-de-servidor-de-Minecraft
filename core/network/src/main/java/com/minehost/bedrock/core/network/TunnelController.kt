package com.minehost.bedrock.core.network

import android.content.Context
import com.minehost.bedrock.core.common.FileLogger
import com.minehost.bedrock.core.model.TunnelConfig
import com.minehost.bedrock.core.model.TunnelRuntimeState
import com.minehost.bedrock.core.model.TunnelStatus
import com.minehost.bedrock.core.model.TunnelType
import com.minehost.bedrock.core.runtime.ManagedProcess
import com.minehost.bedrock.core.runtime.NativeBinaryLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class TunnelController(
    context: Context,
    private val locator: NativeBinaryLocator,
    private val workDir: File,
    private val logger: FileLogger,
    scope: CoroutineScope
) {
    private val tunnelProcess = ManagedProcess("tunnel", context, logger, scope, maxLines = 400)
    val logs: StateFlow<List<String>> = tunnelProcess.logs

    private val _state = MutableStateFlow(TunnelRuntimeState())
    val state: StateFlow<TunnelRuntimeState> = _state.asStateFlow()

    private val ansiRegex = Regex("\u001B\\[[0-9;]*[a-zA-Z]")
    private val claimRegex = Regex("""https://playit\.gg/claim/[a-zA-Z0-9_-]+""")
    private val playitAddrRegex = Regex("""([a-zA-Z0-9_.-]+(?:\.(?:ply\.gg|joinmc\.link|playit\.gg)|(?:\.[0-9]+){3}):[0-9]{2,5})\s*(?:=>|->)""")

    fun start(cfg: TunnelConfig, localBedrockPort: Int) {
        stop()
        when (cfg.type) {
            TunnelType.NONE -> {
                _state.value = TunnelRuntimeState(TunnelType.NONE, TunnelStatus.OFFLINE, detail = "Túnel externo desativado")
            }
            TunnelType.FRP -> startFrp(cfg, localBedrockPort)
            TunnelType.PLAYIT -> startPlayit(cfg, localBedrockPort)
        }
    }

    private fun startFrp(cfg: TunnelConfig, localPort: Int) {
        val bin = locator.frpcBinary()
        if (bin == null) {
            _state.value = TunnelRuntimeState(
                type = TunnelType.FRP,
                status = TunnelStatus.ERROR,
                detail = "Binário nativo libfrpc.so não encontrado no aparelho."
            )
            return
        }
        if (cfg.frpServerAddr.isBlank()) {
            _state.value = TunnelRuntimeState(
                type = TunnelType.FRP,
                status = TunnelStatus.ERROR,
                detail = "Informe o endereço do servidor FRP (serverAddr)."
            )
            return
        }
        workDir.mkdirs()
        val tomlFile = File(workDir, "frpc.toml")
        val remotePort = cfg.frpRemotePort.takeIf { it in 1..65535 } ?: localPort
        val toml = buildString {
            appendLine("""serverAddr = "${cfg.frpServerAddr.trim()}"""")
            appendLine("""serverPort = ${cfg.frpServerPort}""")
            if (cfg.frpAuthToken.isNotBlank()) {
                appendLine("""auth.method = "token"""")
                appendLine("""auth.token = "${cfg.frpAuthToken.trim()}"""")
            }
            appendLine()
            if (cfg.frpUseUdp) {
                appendLine("[[proxies]]")
                appendLine("""name = "minehost-bedrock-udp"""")
                appendLine("""type = "udp"""")
                appendLine("""localIP = "127.0.0.1"""")
                appendLine("localPort = $localPort")
                appendLine("remotePort = $remotePort")
                appendLine()
            }
            appendLine("[[proxies]]")
            appendLine("""name = "minehost-bedrock-tcp"""")
            appendLine("""type = "tcp"""")
            appendLine("""localIP = "127.0.0.1"""")
            appendLine("localPort = $localPort")
            appendLine("remotePort = $remotePort")
        }
        tomlFile.writeText(toml)

        val expectedPublic = "${cfg.frpServerAddr.trim()}:$remotePort"
        _state.value = TunnelRuntimeState(
            type = TunnelType.FRP,
            status = TunnelStatus.STARTING,
            detail = "Conectando túnel FRP em $expectedPublic..."
        )

        tunnelProcess.start(
            binary = bin,
            args = listOf("-c", tomlFile.absolutePath),
            workDir = workDir,
            maxRamMb = 24,
            onLine = { raw ->
                val line = ansiRegex.replace(raw, "")
                if (line.contains("start proxy success", ignoreCase = true)) {
                    _state.value = TunnelRuntimeState(
                        type = TunnelType.FRP,
                        status = TunnelStatus.CONNECTED,
                        publicAddress = expectedPublic,
                        detail = "Túnel FRP ativo e encaminhando UDP/TCP."
                    )
                } else if (line.contains("login to server failed", ignoreCase = true) ||
                    line.contains("connect to server error", ignoreCase = true)
                ) {
                    _state.value = _state.value.copy(
                        status = TunnelStatus.ERROR,
                        detail = "Falha ao conectar no servidor FRP: $line"
                    )
                }
            },
            onExit = { code ->
                if (_state.value.type == TunnelType.FRP && _state.value.status != TunnelStatus.OFFLINE) {
                    _state.value = _state.value.copy(
                        status = TunnelStatus.OFFLINE,
                        detail = "Túnel FRP encerrado (código $code)"
                    )
                }
            }
        )
    }

    private fun startPlayit(cfg: TunnelConfig, localPort: Int) {
        if (!locator.isPlayitSupportedOnThisDevice()) {
            _state.value = TunnelRuntimeState(
                type = TunnelType.PLAYIT,
                status = TunnelStatus.UNSUPPORTED_ABI,
                detail = "Este aparelho usa Android 32-bit (armeabi-v7a, comum no LG K40S) e o agente oficial Playit.gg exige glibc/ARM64. Use o Túnel FRP (nativo 32-bit incluso) ou Rede Wi-Fi/Hotspot local."
            )
            return
        }
        val bin = locator.playitBinary() ?: return
        workDir.mkdirs()
        val secretFile = File(workDir, "playit.toml")
        if (cfg.playitSecretKey.isNotBlank()) {
            secretFile.writeText("""secret_key = "${cfg.playitSecretKey.trim()}"""")
        }

        _state.value = TunnelRuntimeState(
            type = TunnelType.PLAYIT,
            status = TunnelStatus.STARTING,
            detail = "Iniciando agente Playit.gg (porta local $localPort)..."
        )

        val args = mutableListOf<String>()
        if (secretFile.exists()) {
            args += listOf("--secret_path", secretFile.absolutePath)
        }
        args += "--stdout"

        tunnelProcess.start(
            binary = bin,
            args = args,
            workDir = workDir,
            maxRamMb = 32,
            onLine = { raw ->
                val line = ansiRegex.replace(raw, "")
                claimRegex.find(line)?.let { m ->
                    _state.value = _state.value.copy(
                        status = TunnelStatus.CLAIM_REQUIRED,
                        claimUrl = m.value,
                        detail = "Vincule este aparelho abrindo o link do Playit e crie um túnel Minecraft Bedrock (UDP porta $localPort)."
                    )
                }
                playitAddrRegex.find(line)?.let { m ->
                    _state.value = _state.value.copy(
                        status = TunnelStatus.CONNECTED,
                        publicAddress = m.groupValues[1],
                        detail = "Playit.gg conectado!"
                    )
                }
            },
            onExit = { code ->
                if (_state.value.type == TunnelType.PLAYIT && _state.value.status != TunnelStatus.OFFLINE) {
                    _state.value = _state.value.copy(
                        status = TunnelStatus.OFFLINE,
                        detail = "Playit.gg encerrado (código $code)"
                    )
                }
            }
        )
    }

    fun stop() {
        tunnelProcess.stopSync()
        _state.value = TunnelRuntimeState(TunnelType.NONE, TunnelStatus.OFFLINE, detail = "Túnel externo desligado")
    }
}
