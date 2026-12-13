package com.minehost.bedrock.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.ActivityEvent
import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.BackupRecord
import com.minehost.bedrock.core.model.ConnectionProbeResult
import com.minehost.bedrock.core.model.DeviceTelemetry
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TunnelConfig
import com.minehost.bedrock.core.model.TunnelRuntimeState
import com.minehost.bedrock.core.model.TunnelStatus
import com.minehost.bedrock.core.model.TunnelType
import com.minehost.bedrock.core.network.LocalAddresses
import com.minehost.bedrock.core.network.NetworkUtils
import com.minehost.bedrock.core.network.UpnpResult
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.copyToClipboard
import com.minehost.bedrock.ui.components.formatBytes
import com.minehost.bedrock.ui.components.openUrl
import com.minehost.bedrock.ui.components.shareText
import com.minehost.bedrock.ui.theme.AmberWarn
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import com.minehost.bedrock.ui.theme.SkyAccent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun NetworkScreen(
    profile: ServerProfile,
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
    var extPortText by remember(profile.externalPort) { mutableStateOf(profile.externalPort.toString()) }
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
        SectionCard(title = "Endereços Locais e Portas Internas") {
            Text("IP Wi-Fi (LAN): ${localAddresses.wifiIp ?: "Não conectado"}", fontWeight = FontWeight.SemiBold)
            Text("IP Roteador Hotspot: ${localAddresses.hotspotIp ?: "Desativado"}")
            Text("Portas internas: Proxy=${profile.externalPort} (UDP/TCP) • Lobby=${profile.lobbyPort} • Principal=${profile.mainPort}", style = MaterialTheme.typography.bodySmall)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = extPortText,
                    onValueChange = { extPortText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Porta Externa Bedrock") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val p = extPortText.toIntOrNull()?.coerceIn(1024, 65535) ?: 19132
                    onSavePorts(profile.copy(externalPort = p))
                }) { Text("Aplicar") }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRefreshNetwork, modifier = Modifier.weight(1f)) { Text("Atualizar IPs") }
                OutlinedButton(
                    onClick = { copyToClipboard(context, "IP Local", "${localAddresses.preferredIp}:${profile.externalPort}") },
                    modifier = Modifier.weight(1f)
                ) { Text("Copiar IP") }
                OutlinedButton(
                    onClick = { shareText(context, "Servidor Bedrock: ${localAddresses.preferredIp}:${profile.externalPort}") },
                    modifier = Modifier.weight(1f)
                ) { Text("Enviar") }
            }
        }

        SectionCard(title = "Verificador Real de Conexão (Ping RakNet UDP)") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onTestConnection("127.0.0.1", profile.externalPort) }, modifier = Modifier.weight(1f)) {
                    Text("Testar Proxy Local")
                }
                OutlinedButton(onClick = { onTestConnection(localAddresses.preferredIp, profile.externalPort) }, modifier = Modifier.weight(1f)) {
                    Text("Testar IP LAN")
                }
            }
            probeResult?.let { res ->
                Text(
                    text = if (res.reachable) {
                        "CONEXÃO OK (${res.latencyMs} ms) -> ${res.target}\nMOTD: ${res.motd}"
                    } else {
                        "SEM RESPOSTA em ${res.target}: ${res.error}"
                    },
                    color = if (res.reachable) EmeraldPrimary else CrimsonError,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        SectionCard(title = "Acesso Externo (Amigos de Outra Rede / CGNAT)") {
            Text(
                "Nota técnica: Operadoras móveis e fibra residenciais costumam usar CGNAT (abrir porta no roteador não basta). Cloudflare Tunnel gratuito não suporta UDP Bedrock sem cliente WARP/cloudflared nos amigos. Para jogar à distância sem configurar roteador, use FRP ou Playit.gg.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                Button(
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
                ) { Text("Salvar & Ligar Túnel") }
                OutlinedButton(onClick = onStopTunnel, modifier = Modifier.weight(1f)) { Text("Desligar Túnel") }
            }

            Text("Estado do Túnel: ${tunnelState.status} — ${tunnelState.detail}", style = MaterialTheme.typography.bodySmall)
            tunnelState.claimUrl?.let { url ->
                Button(onClick = { openUrl(context, url) }) { Text("Vincular Conta Playit.gg") }
            }
            tunnelState.publicAddress?.let { pub ->
                Text("Endereço Público Real: $pub", color = SkyAccent, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(onClick = onRunUpnp, modifier = Modifier.fillMaxWidth()) {
                Text("Tentar Abertura Automática no Roteador (UPnP + Detector CGNAT)")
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
    onSavePolicy: (AutomationPolicy) -> Unit,
    onApplyK40sPreset: () -> Unit
) {
    val context = LocalContext.current
    var autoWake by remember(policy) { mutableStateOf(policy.autoWakeOnJoin) }
    var wakePing by remember(policy) { mutableStateOf(policy.wakeOnPing) }
    var autoStop by remember(policy) { mutableStateOf(policy.autoStopEmptyEnabled) }
    var idleMin by remember(policy) { mutableFloatStateOf(policy.autoStopIdleMinutes.toFloat()) }
    var requireCharger by remember(policy) { mutableStateOf(policy.requireChargerForAutoWake) }
    var restartMin by remember(policy) { mutableFloatStateOf(policy.scheduledRestartMinutes.toFloat()) }
    var thermalLimit by remember(policy) { mutableFloatStateOf(policy.thermalPauseCelsius) }
    var autoCrash by remember(policy) { mutableStateOf(policy.autoRestartOnCrash) }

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

        SectionCard(title = "Automação de Energia, Ociosidade e Proteção Térmica") {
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
            Slider(value = thermalLimit, onValueChange = { thermalLimit = it }, valueRange = 40f..52f)

            SwitchRow("Recuperação automática após falha/crash", autoCrash) { autoCrash = it }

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
                            autoRestartOnCrash = autoCrash
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Salvar Regras de Automação") }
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
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(b.fileName, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${fmt.format(Date(b.createdAtMs))} • Mundo: ${b.worldName} • ${formatBytes(b.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onRestoreBackup(b) }) { Text("Restaurar") }
                            OutlinedButton(onClick = {
                                exportRecord = b
                                exportLauncher.launch(b.fileName)
                            }) { Text("Exportar") }
                            OutlinedButton(onClick = { onDeleteBackup(b) }) { Text("Excluir", color = CrimsonError) }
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
            OutlinedButton(onClick = onClearHistory) { Text("Limpar") }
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
