package com.minehost.bedrock.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.ActivityEvent
import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.BackupRecord
import com.minehost.bedrock.core.model.ConnectionProbeResult
import com.minehost.bedrock.core.model.DeviceTelemetry
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TunnelConfig
import com.minehost.bedrock.core.model.TunnelRuntimeState
import com.minehost.bedrock.core.model.TunnelType
import com.minehost.bedrock.core.network.LocalAddresses
import com.minehost.bedrock.core.network.NetworkUtils
import com.minehost.bedrock.core.network.UpnpResult
import com.minehost.bedrock.ui.components.CompactButton
import com.minehost.bedrock.ui.components.CompactOutlinedButton
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.TutorialAccordionCard
import com.minehost.bedrock.ui.components.copyToClipboard
import com.minehost.bedrock.ui.components.formatBedrockMotd
import com.minehost.bedrock.ui.components.formatBytes
import com.minehost.bedrock.ui.components.openUrl
import com.minehost.bedrock.ui.components.shareText
import com.minehost.bedrock.ui.components.stripMinecraftCodes
import com.minehost.bedrock.ui.theme.AmberWarn
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import com.minehost.bedrock.ui.theme.SkyAccent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkScreen(
    profile: ServerProfile,
    snapshot: HostingSnapshot,
    localAddresses: LocalAddresses,
    tunnelConfig: TunnelConfig,
    tunnelState: TunnelRuntimeState,
    probeResult: ConnectionProbeResult?,
    upnpResult: UpnpResult?,
    isPlayitSupported: Boolean,
    onRefreshNetwork: () -> Unit,
    onSavePorts: (ServerProfile) -> Unit,
    onTestConnection: (String, Int) -> Unit,
    onRunUpnp: () -> Unit,
    onStartTunnel: (TunnelConfig) -> Unit,
    onStopTunnel: () -> Unit
) {
    val context = LocalContext.current
    val activePort = if (snapshot.hostingActive) snapshot.activeExternalPort else profile.externalPort
    var extPortText by remember(profile.externalPort) { mutableStateOf(profile.externalPort.toString()) }
    var portLocked by remember(profile.id, profile.fixedPortLocked) { mutableStateOf(profile.fixedPortLocked) }
    var tunnelType by remember(tunnelConfig.type) { mutableStateOf(tunnelConfig.type) }
    var frpAddr by remember(tunnelConfig.frpServerAddr) { mutableStateOf(tunnelConfig.frpServerAddr) }
    var frpPort by remember(tunnelConfig.frpServerPort) { mutableStateOf(tunnelConfig.frpServerPort.toString()) }
    var frpToken by remember(tunnelConfig.frpAuthToken) { mutableStateOf(tunnelConfig.frpAuthToken) }
    var frpRemotePort by remember(tunnelConfig.frpRemotePort) { mutableStateOf(tunnelConfig.frpRemotePort.toString()) }
    var playitSecret by remember(tunnelConfig.playitSecretKey) { mutableStateOf(tunnelConfig.playitSecretKey) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TutorialAccordionCard(
            title = "Tutorial: Descoberta LAN 1.26, Porta Fixa e Estilo BoraGG",
            steps = listOf(
                "Visibilidade Automática na Rede Local (UDP 7551): na versão 1.26+, qualquer celular no mesmo Wi-Fi/Hotspot enxerga o servidor sozinho na aba Mundos / Amigos (LAN), sem precisar digitar IP!",
                "Porta Fixa Travada: o Proxy Dual (NetherNet 1.26 + RakNet) fica sempre na porta ${profile.externalPort} (padrão 19132) enquanto Lobby (${profile.lobbyPort}) e Principal (${profile.mainPort}) rodam em portas internas separadas.",
                "Convite 1-Toque (WhatsApp / Abrir no Minecraft): copie ou toque em Abrir no Minecraft para adicionar automaticamente sem erro de digitação.",
                "Amigos de outra internet (Estilo BoraGG sem abrir porta): em aparelhos 64-bit use o Playit.gg abaixo com 1 toque; em aparelhos 32-bit como o LG K40S, use o Túnel FRP nativo incluso ou Hotspot Wi-Fi local."
            )
        )

        SectionCard(title = "Endereços Locais e Porta Fixa") {
            Text("IP Wi-Fi (LAN): ${localAddresses.wifiIp ?: "Não conectado"}", fontWeight = FontWeight.SemiBold)
            Text("IP Roteador Hotspot: ${localAddresses.hotspotIp ?: "Desativado"}")
            Text(
                "Porta Externa Ativa: $activePort (UDP/TCP) • Internas: Lobby=${profile.lobbyPort}, Principal=${profile.mainPort}",
                style = MaterialTheme.typography.bodySmall
            )
            snapshot.portFallbackNotice?.let { notice ->
                Text(notice, color = AmberWarn, style = MaterialTheme.typography.bodySmall)
            }

            SwitchRow("Travar Porta Fixa (não alterar ao reiniciar)", portLocked) { portLocked = it }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = extPortText,
                    onValueChange = { extPortText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Porta Externa Fixa") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                CompactButton(onClick = {
                    val p = extPortText.toIntOrNull()?.coerceIn(1024, 65535) ?: 19132
                    onSavePorts(profile.copy(externalPort = p, fixedPortLocked = portLocked))
                }) { Text("Aplicar", maxLines = 1, softWrap = false) }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("19132 (Padrão)" to 19132, "19135" to 19135, "25565" to 25565).forEach { (lbl, presetPort) ->
                    CompactOutlinedButton(onClick = {
                        extPortText = presetPort.toString()
                        onSavePorts(profile.copy(externalPort = presetPort, fixedPortLocked = portLocked))
                    }) { Text(lbl, maxLines = 1, softWrap = false) }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactOutlinedButton(onClick = onRefreshNetwork, modifier = Modifier.weight(1f)) {
                    Text("Atualizar", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
                CompactOutlinedButton(
                    onClick = { copyToClipboard(context, "IP Local", "${localAddresses.preferredIp}:$activePort") },
                    modifier = Modifier.weight(1f)
                ) { Text("Copiar IP", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                CompactOutlinedButton(
                    onClick = { shareText(context, "Servidor Bedrock: ${localAddresses.preferredIp}:$activePort") },
                    modifier = Modifier.weight(1f)
                ) { Text("Enviar", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            }
        }

        SectionCard(title = "Verificador Real (NetherNet 1.26 + RakNet UDP)") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactButton(onClick = { onTestConnection("127.0.0.1", activePort) }, modifier = Modifier.weight(1f)) {
                    Text("Testar Proxy Local", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                CompactOutlinedButton(onClick = { onTestConnection(localAddresses.preferredIp, activePort) }, modifier = Modifier.weight(1f)) {
                    Text("Testar IP LAN", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            probeResult?.let { res ->
                Text(
                    text = if (res.reachable) {
                        val protoTag = "RakNet=${if (res.raknetOk) "OK" else "FALHOU"} • NetherNet 1.26=${if (res.nethernetOk) "OK" else "FALHOU"}"
                        "CONEXÃO OK (${res.latencyMs} ms) -> ${res.target}\n$protoTag\nServidor: ${formatBedrockMotd(res.motd)}"
                    } else {
                        "SEM RESPOSTA em ${res.target}: ${res.error}"
                    },
                    color = if (res.reachable) EmeraldPrimary else CrimsonError,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            CompactButton(
                onClick = { openUrl(context, NetworkUtils.buildBedrockDeepLink(stripMinecraftCodes(profile.name), localAddresses.preferredIp, activePort)) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Adicionar Servidor Direto no Minecraft", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }

        SectionCard(title = "Modo Conexão Rápida (Estilo BoraGG / Sem Abrir Porta)") {
            Text(
                "Para jogar com amigos de outra rede sem abrir porta no roteador (estilo BoraGG), ligue um túnel abaixo: Playit.gg (1 toque em aparelhos 64-bit) ou FRP nativo (incluso e compatível também com LG K40S 32-bit).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TunnelType.entries.forEach { t ->
                    FilterChip(selected = tunnelType == t, onClick = { tunnelType = t }, label = { Text(t.name) })
                }
            }

            if (tunnelType == TunnelType.FRP) {
                OutlinedTextField(value = frpAddr, onValueChange = { frpAddr = it }, label = { Text("Servidor FRP (IP/Domínio)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = frpPort, onValueChange = { frpPort = it.filter(Char::isDigit) }, label = { Text("Porta FRP") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = frpRemotePort, onValueChange = { frpRemotePort = it.filter(Char::isDigit) }, label = { Text("Porta Remota") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedTextField(value = frpToken, onValueChange = { frpToken = it }, label = { Text("Token FRP (opcional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            } else if (tunnelType == TunnelType.PLAYIT) {
                if (!isPlayitSupported) {
                    Text(
                        "Aviso honesto: Este dispositivo está em Android 32-bit (armeabi-v7a). O agente oficial Playit.gg exige glibc/ARM64. Use o Túnel FRP (nativo 32-bit incluso) ou Hotspot Wi-Fi local.",
                        color = AmberWarn,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedTextField(value = playitSecret, onValueChange = { playitSecret = it }, label = { Text("Secret Key Playit (opcional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactButton(
                    onClick = {
                        onStartTunnel(
                            TunnelConfig(
                                type = tunnelType,
                                frpServerAddr = frpAddr,
                                frpServerPort = frpPort.toIntOrNull() ?: 7000,
                                frpAuthToken = frpToken,
                                frpRemotePort = frpRemotePort.toIntOrNull() ?: profile.externalPort,
                                frpUseUdp = true,
                                playitSecretKey = playitSecret
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Ligar Túnel", maxLines = 1, softWrap = false) }
                CompactOutlinedButton(onClick = onStopTunnel, modifier = Modifier.weight(1f)) {
                    Text("Desligar", maxLines = 1, softWrap = false)
                }
            }

            Text("Estado do Túnel: ${tunnelState.status} — ${tunnelState.detail}", style = MaterialTheme.typography.bodySmall)
            tunnelState.claimUrl?.let { url ->
                Button(onClick = { openUrl(context, url) }) { Text("Vincular Conta Playit.gg") }
            }
            tunnelState.publicAddress?.let { pub ->
                Text("Endereço Público Estilo BoraGG: $pub", color = SkyAccent, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactOutlinedButton(
                        onClick = { shareText(context, "Entre no meu servidor Minecraft Bedrock (${stripMinecraftCodes(profile.name)})!\nEndereço: $pub") },
                        modifier = Modifier.weight(1f)
                    ) { Text("Convite WhatsApp", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    CompactButton(
                        onClick = {
                            val parts = pub.split(":")
                            val h = parts.firstOrNull() ?: pub
                            val p = parts.getOrNull(1)?.toIntOrNull() ?: profile.externalPort
                            openUrl(context, NetworkUtils.buildBedrockDeepLink(stripMinecraftCodes(profile.name), h, p))
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Abrir no MC", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }

            OutlinedButton(onClick = onRunUpnp, modifier = Modifier.fillMaxWidth()) {
                Text("Testar Abertura no Roteador (UPnP + CGNAT)")
            }
            upnpResult?.let { u ->
                Text(u.message, style = MaterialTheme.typography.bodySmall, color = if (u.success && !u.isCgnatOrDoubleNat) EmeraldPrimary else AmberWarn)
            }
        }
    }
}

@Composable
fun PerformanceScreen(
    telemetry: DeviceTelemetry,
    policy: AutomationPolicy,
    isTermuxInstalled: Boolean,
    onSavePolicy: (AutomationPolicy) -> Unit,
    onApplyK40sPreset: () -> Unit,
    onOpenTermux: () -> Unit
) {
    val context = LocalContext.current
    var autoWake by remember(policy) { mutableStateOf(policy.autoWakeOnJoin) }
    var wakePing by remember(policy) { mutableStateOf(policy.wakeOnPing) }
    var autoStop by remember(policy) { mutableStateOf(policy.autoStopEmptyEnabled) }
    var idleMin by remember(policy) { mutableFloatStateOf(policy.autoStopIdleMinutes.toFloat()) }
    var requireCharger by remember(policy) { mutableStateOf(policy.requireChargerForAutoWake) }
    var restartMin by remember(policy) { mutableFloatStateOf(policy.scheduledRestartMinutes.toFloat()) }
    var thermalLimit by remember(policy) { mutableFloatStateOf(policy.thermalPauseCelsius.coerceIn(40f, 55f)) }
    var autoCrash by remember(policy) { mutableStateOf(policy.autoRestartOnCrash) }
    var autoBackup by remember(policy) { mutableStateOf(policy.autoBackupOnStop) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "Saúde do Hardware em Tempo Real") {
            Text("Modelo: ${telemetry.deviceModel} (${telemetry.androidVersion})")
            Text("ABI Ativa: ${telemetry.primaryAbi} (OS 32-bit: ${if (telemetry.is32BitOs) "Sim" else "Não"})")
            Text("CPU: ${telemetry.cpuLoadPercent.roundToInt()}% • Bateria: ${telemetry.batteryTempCelsius}°C (${telemetry.chargerType})")
            Text("RAM Android: ${telemetry.availableRamMb} MB livres de ${telemetry.totalRamMb} MB")
            Text("RAM Motores Go: Proxy=${telemetry.proxyRssMb} MB | Lobby=${telemetry.lobbyRssMb} MB | Principal=${telemetry.mainRssMb} MB", style = MaterialTheme.typography.bodySmall)
            Text("Armazenamento livre: ${telemetry.freeStorageMb} MB de ${telemetry.totalStorageMb} MB", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onApplyK40sPreset, modifier = Modifier.fillMaxWidth()) {
                Text("Aplicar Preset Otimizado LG K40S")
            }
        }

        SectionCard(title = "Automação, Backup e Proteção Térmica") {
            SwitchRow("Ligar Servidor Principal ao Entrar no Lobby", autoWake) { autoWake = it }
            SwitchRow("Ligar também ao receber Ping na lista", wakePing) { wakePing = it }
            SwitchRow("Exigir carregador conectado para Auto-Wake", requireCharger) { requireCharger = it }
            SwitchRow("Desligar Principal se ficar vazio (mantém Lobby)", autoStop) { autoStop = it }
            if (autoStop) {
                Text("Tempo sem jogadores antes de hibernar: ${idleMin.roundToInt()} min")
                Slider(value = idleMin, onValueChange = { idleMin = it }, valueRange = 2f..60f)
            }
            Text("Reinício programado: ${if (restartMin.roundToInt() == 0) "Desativado" else "a cada ${restartMin.roundToInt()} min"}")
            Slider(value = restartMin, onValueChange = { restartMin = it }, valueRange = 0f..720f)

            Text("Limite térmico de segurança: ${thermalLimit.roundToInt()}°C")
            Slider(value = thermalLimit, onValueChange = { thermalLimit = it }, valueRange = 40f..55f)

            SwitchRow("Recuperação automática após falha/crash", autoCrash) { autoCrash = it }
            SwitchRow("Backup automático ao desligar o mundo (Estilo Aternos)", autoBackup) { autoBackup = it }

            Button(
                onClick = {
                    onSavePolicy(
                        AutomationPolicy(
                            autoWakeOnJoin = autoWake,
                            wakeOnPing = wakePing,
                            autoStopEmptyEnabled = autoStop,
                            autoStopIdleMinutes = idleMin.roundToInt(),
                            requireChargerForAutoWake = requireCharger,
                            scheduledRestartMinutes = restartMin.roundToInt(),
                            thermalPauseCelsius = thermalLimit,
                            autoRestartOnCrash = autoCrash,
                            autoBackupOnStop = autoBackup
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Salvar Regras de Automação") }
        }

        SectionCard(title = "Motor Posix Estilo Termux & Escudo Android 12–16") {
            Text(
                "Tecnologias integradas em clean-room (MIT) inspiradas no Termux sem precisar abrir o Termux manualmente:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("• Standby Unificado: Lobby + Proxy rodando juntos em 1 único processo Go (reduz RAM e evita o Phantom Process Killer).", style = MaterialTheme.typography.bodySmall)
            Text("• Ambiente POSIX embutido: HOME, TMPDIR, PREFIX, SSL_CERT_DIR, blindagem SIGHUP/SIGPIPE e Terminal na aba Console.", style = MaterialTheme.typography.bodySmall)
            Text("• Travas de Rede: WakeLock + WifiLock Low-Latency + MulticastLock (UDP 7551 LAN sempre ativo).", style = MaterialTheme.typography.bodySmall)
            Text(
                "App Termux externo: ${if (isTermuxInstalled) "Instalado (ponte RUN_COMMAND habilitada)" else "Não instalado (usando motor POSIX embutido do MineHost)"}",
                style = MaterialTheme.typography.bodySmall,
                color = if (isTermuxInstalled) EmeraldPrimary else SkyAccent
            )
            if (isTermuxInstalled) {
                CompactOutlinedButton(onClick = onOpenTermux, modifier = Modifier.fillMaxWidth()) {
                    Text("Abrir Termux Externo", maxLines = 1, softWrap = false)
                }
            }
            Text(
                "Dica para Android 14/15/16 (Xiaomi/HyperOS/Pixel): em Opções do Desenvolvedor, ative 'Desativar restrições de processos filhos' (o mesmo ajuste recomendado pelo Termux para não fechar o servidor em segundo plano).",
                style = MaterialTheme.typography.bodySmall,
                color = AmberWarn
            )
            OutlinedButton(
                onClick = {
                    val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    val fallbackIntent = Intent(Settings.ACTION_SETTINGS)
                    runCatching { context.startActivity(devIntent) }
                        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Abrir Opções do Desenvolvedor (Android 14–16)")
            }
        }

        SectionCard(title = "Proteção contra Encerramento (LG K40S / OEMs)") {
            Text(
                "No Android 9/10 da LG (e Xiaomi/Samsung/Motorola), o sistema pode encerrar apps em segundo plano mesmo com serviço em primeiro plano.\n" +
                    "1. Toque abaixo para liberar otimização de bateria para o MineHost.\n" +
                    "2. No LG K40S: Ajustes > Geral > Bateria > Exclusões de economia de energia > marque MineHost Bedrock.\n" +
                    "3. Deixe o celular no carregador sem capa térmica e mantenha o aplicativo fixado nos Recentes.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Desativar Otimização de Bateria para o MineHost")
            }
        }
    }
}

@Composable
fun BackupsScreen(
    backups: List<BackupRecord>,
    onCreateBackup: () -> Unit,
    onRestoreBackup: (BackupRecord) -> Unit,
    onDeleteBackup: (BackupRecord) -> Unit,
    onExportBackup: (BackupRecord, Uri) -> Unit
) {
    var exportRecord by remember { mutableStateOf<BackupRecord?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val rec = exportRecord
        if (uri != null && rec != null) onExportBackup(rec, uri)
    }
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "Gerenciamento de Backups") {
            Button(onClick = onCreateBackup, modifier = Modifier.fillMaxWidth()) {
                Text("Criar Backup Completo do Mundo Agora")
            }
        }

        SectionCard(title = "Backups Salvos (${backups.size})") {
            if (backups.isEmpty()) {
                Text("Nenhum backup criado ainda.", style = MaterialTheme.typography.bodySmall)
            } else {
                backups.forEach { b ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(b.fileName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${fmt.format(Date(b.createdAtMs))} • Mundo: ${b.worldName} • ${formatBytes(b.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CompactOutlinedButton(onClick = { onRestoreBackup(b) }, modifier = Modifier.weight(1f)) {
                                Text("Restaurar", maxLines = 1, softWrap = false)
                            }
                            CompactOutlinedButton(onClick = {
                                exportRecord = b
                                exportLauncher.launch(b.fileName)
                            }, modifier = Modifier.weight(1f)) {
                                Text("Exportar", maxLines = 1, softWrap = false)
                            }
                            CompactOutlinedButton(onClick = { onDeleteBackup(b) }, modifier = Modifier.weight(1f)) {
                                Text("Excluir", color = CrimsonError, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ActivityHistoryScreen(
    events: List<ActivityEvent>,
    onClearHistory: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Eventos Registrados (${events.size})", fontWeight = FontWeight.Bold)
            CompactOutlinedButton(onClick = onClearHistory) { Text("Limpar", maxLines = 1, softWrap = false) }
        }
        if (events.isEmpty()) {
            SectionCard { Text("Nenhuma atividade registrada ainda.") }
        } else {
            events.forEach { ev ->
                SectionCard {
                    Text(
                        "[${ev.category}] ${ev.title}",
                        fontWeight = FontWeight.Bold,
                        color = if (ev.isWarning) AmberWarn else EmeraldPrimary
                    )
                    Text(ev.detail, style = MaterialTheme.typography.bodySmall)
                    Text(fmt.format(Date(ev.timestampMs)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
