package com.minehost.bedrock.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.DeviceTelemetry
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TunnelRuntimeState
import com.minehost.bedrock.core.network.LocalAddresses
import com.minehost.bedrock.core.network.NetworkUtils
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.StatusPill
import com.minehost.bedrock.ui.components.copyToClipboard
import com.minehost.bedrock.ui.components.formatDuration
import com.minehost.bedrock.ui.components.openUrl
import com.minehost.bedrock.ui.components.shareText
import com.minehost.bedrock.ui.theme.AmberWarn
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import com.minehost.bedrock.ui.theme.ObsidianCard
import com.minehost.bedrock.ui.theme.SkyAccent

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    profile: ServerProfile,
    snapshot: HostingSnapshot,
    telemetry: DeviceTelemetry,
    localAddresses: LocalAddresses,
    tunnelState: TunnelRuntimeState,
    onStartHosting: () -> Unit,
    onStopHosting: () -> Unit,
    onStartMain: () -> Unit,
    onStopMain: () -> Unit,
    onApplyK40sPreset: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val context = LocalContext.current
    val preferredAddr = tunnelState.publicAddress ?: "${localAddresses.preferredIp}:${profile.externalPort}"
    val totalEngineRam = (telemetry.proxyRssMb + telemetry.lobbyRssMb + telemetry.mainRssMb).toInt()
    val totalOnline = snapshot.mainPlayers.size + snapshot.lobbyPlayers.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (telemetry.isLgK40sPresetRecommended) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF064E3B))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Modo Otimizado LG K40S (${telemetry.primaryAbi})", fontWeight = FontWeight.Bold, color = Color(0xFFA7F3D0))
                        Text(
                            "RAM aparelho: ${telemetry.totalRamMb} MB • Alvo leve ativo (Zero JVM)",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD1FAE5)
                        )
                    }
                    OutlinedButton(onClick = onApplyK40sPreset) {
                        Text("Ajuste Turbo")
                    }
                }
            }
        }

        SectionCard(title = "${profile.name} (Minecraft Bedrock)") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill("Principal", snapshot.mainState)
                StatusPill("Lobby", snapshot.lobbyState)
                StatusPill("Proxy", snapshot.proxyState)
            }

            if (snapshot.mainState == ProcessState.STARTING) {
                Spacer(Modifier.height(4.dp))
                Text(snapshot.mainBootPhase, style = MaterialTheme.typography.bodySmall, color = AmberWarn)
                LinearProgressIndicator(
                    progress = { (snapshot.mainBootPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            snapshot.lastError?.let { err ->
                Text("Aviso: $err", color = CrimsonError, style = MaterialTheme.typography.bodySmall)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!snapshot.hostingActive) {
                    Button(
                        onClick = onStartHosting,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Ligar Hospedagem (Proxy + Lobby)")
                    }
                } else {
                    Button(
                        onClick = onStopHosting,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonError)
                    ) {
                        Icon(Icons.Default.Stop, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Desligar Tudo")
                    }
                }
            }

            if (snapshot.hostingActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (snapshot.mainState == ProcessState.STOPPED || snapshot.mainState == ProcessState.ERROR) {
                        OutlinedButton(onClick = onStartMain, modifier = Modifier.weight(1f)) {
                            Text("Ligar Principal Agora")
                        }
                    } else if (snapshot.mainState == ProcessState.ONLINE) {
                        OutlinedButton(onClick = onStopMain, modifier = Modifier.weight(1f)) {
                            Text("Pausar Principal (Manter Lobby)")
                        }
                    }
                }
            }
        }

        SectionCard(title = "Telemetria Real do Aparelho") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricTile("Jogadores", "$totalOnline / ${profile.maxPlayers}", Modifier.weight(1f))
                MetricTile("RAM Motor", "${totalEngineRam} MB", Modifier.weight(1f))
                MetricTile("Temp. Bateria", "${telemetry.batteryTempCelsius}°C", Modifier.weight(1f))
                MetricTile("Uptime", formatDuration(snapshot.uptimeSeconds), Modifier.weight(1f))
            }
            Text(
                "RAM livre no Android: ${telemetry.availableRamMb} MB de ${telemetry.totalRamMb} MB • Energia: ${telemetry.chargerType}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "Endereço de Conexão para Amigos") {
            Text(
                text = preferredAddr,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = SkyAccent
            )
            localAddresses.hotspotIp?.let { hp ->
                Text("Hotspot Roteador: $hp:${profile.externalPort}", style = MaterialTheme.typography.bodySmall)
            }
            if (tunnelState.publicAddress != null) {
                Text("Rede Local (LAN): ${localAddresses.preferredIp}:${profile.externalPort}", style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    "Modo local/Wi-Fi ativo. Para amigos de outra rede, configure FRP/Playit em Rede.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { copyToClipboard(context, "MineHost Bedrock", preferredAddr) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Copiar")
                }
                OutlinedButton(
                    onClick = {
                        val parts = preferredAddr.split(":")
                        val h = parts.firstOrNull() ?: localAddresses.preferredIp
                        val p = parts.getOrNull(1)?.toIntOrNull() ?: profile.externalPort
                        shareText(context, "Entre no meu servidor Minecraft Bedrock!\nEndereço: $h\nPorta: $p")
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Share, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Enviar")
                }
                Button(
                    onClick = {
                        val parts = preferredAddr.split(":")
                        val h = parts.firstOrNull() ?: localAddresses.preferredIp
                        val p = parts.getOrNull(1)?.toIntOrNull() ?: profile.externalPort
                        openUrl(context, NetworkUtils.buildBedrockDeepLink(profile.name, h, p))
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Abrir MC")
                }
            }
        }

        SectionCard(title = "Acesso Rápido") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickNavChip("Console", Icons.Default.Terminal) { onNavigate("console") }
                QuickNavChip("Mundos", Icons.Default.Public) { onNavigate("worlds") }
                QuickNavChip("Addons/Plugins", Icons.Default.Extension) { onNavigate("addons") }
                QuickNavChip("Arquivos", Icons.Default.Folder) { onNavigate("files") }
                QuickNavChip("Rede/Túnel", Icons.Default.Lan) { onNavigate("network") }
                QuickNavChip("Painel Completo", Icons.Default.Dns) { onNavigate("hub") }
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.Bold, color = Color.White)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun QuickNavChip(label: String, icon: ImageVector, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick) {
        Icon(icon, null)
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
fun DashboardHubScreen(onNavigate: (String) -> Unit) {
    val items = listOf(
        Triple("Servidor Principal", "Versão Bedrock, RAM, jogadores, regras", "main_server" to Icons.Default.Dns),
        Triple("Lobby de Espera (Srv 2)", "Mensagens, título, BossBar e teste", "lobby" to Icons.Default.Weekend),
        Triple("Configuração de Mundos", "Seeds, importar/exportar .mcworld", "worlds" to Icons.Default.Public),
        Triple("Addons & Plugins", "Plugins nativos, .mcpack e catálogo", "addons" to Icons.Default.Extension),
        Triple("Gerenciador de Arquivos", "Explorar pastas, editar configs", "files" to Icons.Default.Folder),
        Triple("Console ao Vivo", "Logs e comandos de admin", "console" to Icons.Default.Terminal),
        Triple("Jogadores", "Online, OP, Whitelist e Banimentos", "players" to Icons.Default.Group),
        Triple("Rede, Portas e Túneis", "IP, ping real RakNet, FRP/Playit", "network" to Icons.Default.Lan),
        Triple("Desempenho e Energia", "Auto-start, auto-stop, guia LG K40S", "performance" to Icons.Default.Speed),
        Triple("Backups", "Criar, restaurar e exportar .zip", "backups" to Icons.Default.Backup),
        Triple("Histórico de Atividades", "Auditoria real de eventos", "history" to Icons.Default.History),
        Triple("Tela Inicial", "Resumo de hospedagem e endereço", "home" to Icons.Default.AccountTree)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items.forEach { (title, sub, routeIcon) ->
            Card(
                onClick = { onNavigate(routeIcon.first) },
                colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(routeIcon.second, null, tint = EmeraldPrimary)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(title, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
