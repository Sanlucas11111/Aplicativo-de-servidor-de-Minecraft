package com.minehost.bedrock.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.BedrockVersionOption
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.LobbyConfig
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TransportMode
import com.minehost.bedrock.ui.components.CompactButton
import com.minehost.bedrock.ui.components.CompactOutlinedButton
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.StatusPill
import com.minehost.bedrock.ui.components.stripMinecraftCodes
import com.minehost.bedrock.ui.theme.AmberWarn
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainServerScreen(
    profile: ServerProfile,
    profiles: List<ServerProfile>,
    snapshot: HostingSnapshot,
    onSelectProfile: (ServerProfile) -> Unit,
    onCreateProfile: (String) -> Unit,
    onSaveProfile: (ServerProfile) -> Unit,
    onStartMain: () -> Unit,
    onStopMain: () -> Unit,
    onRestartMain: () -> Unit
) {
    var name by remember(profile.id) { mutableStateOf(stripMinecraftCodes(profile.name)) }
    var motd by remember(profile.id) { mutableStateOf(stripMinecraftCodes(profile.motd)) }
    var ramMb by remember(profile.id) { mutableFloatStateOf(profile.ramLimitMb.toFloat()) }
    var maxPlayers by remember(profile.id) { mutableFloatStateOf(profile.maxPlayers.toFloat()) }
    var chunkRadius by remember(profile.id) { mutableFloatStateOf(profile.chunkRadius.toFloat()) }
    var xboxAuth by remember(profile.id) { mutableStateOf(profile.xboxAuthRequired) }
    var whitelist by remember(profile.id) { mutableStateOf(profile.whitelistEnabled) }
    var transport by remember(profile.id) { mutableStateOf(profile.transportMode) }
    var mcVersion by remember(profile.id) { mutableStateOf(profile.minecraftVersion) }
    var showVersionPicker by remember { mutableStateOf(false) }
    var newSrvName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "Controle do Servidor Principal (Servidor 1)") {
            StatusPill("Servidor Principal", snapshot.mainState)
            Text(
                "Motor Nativo ARM: Bedrock ${mcVersion.advertisedVersion} (Protocolo ${mcVersion.protocolId} • Zero JVM)",
                style = MaterialTheme.typography.bodySmall
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactButton(
                    onClick = onStartMain,
                    enabled = snapshot.mainState == ProcessState.STOPPED || snapshot.mainState == ProcessState.ERROR,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) { Text("Iniciar", maxLines = 1, softWrap = false) }
                CompactButton(
                    onClick = onStopMain,
                    enabled = snapshot.mainState == ProcessState.ONLINE || snapshot.mainState == ProcessState.STARTING,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonError)
                ) { Text("Desligar", maxLines = 1, softWrap = false) }
                CompactOutlinedButton(
                    onClick = onRestartMain,
                    enabled = snapshot.mainState == ProcessState.ONLINE,
                    modifier = Modifier.weight(1f)
                ) { Text("Reiniciar", maxLines = 1, softWrap = false) }
            }
        }

        SectionCard(title = "Versão do Minecraft Bedrock") {
            Text(
                "Escolha desde a mais recente (1.26.70) até versões antigas (1.21.40), ou ative Multi-Versão.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(mcVersion.displayName, fontWeight = FontWeight.Bold)
                    Text(
                        "Protocolo ${mcVersion.protocolId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                CompactOutlinedButton(onClick = { showVersionPicker = true }) {
                    Text("Trocar Versão", maxLines = 1, softWrap = false)
                }
            }
            if (mcVersion == BedrockVersionOption.AUTO_ALL || mcVersion == BedrockVersionOption.AUTO_1_26) {
                Text(
                    "Nota LG K40S: o modo Multi-Versão usa mais RAM para carregar tabelas de vários protocolos. Para máxima leveza, prefira escolher apenas a versão exata do seu Minecraft.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmberWarn
                )
            }
        }

        SectionCard(title = "Parâmetros de Desempenho (Otimizados p/ LG K40S)") {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome do Servidor") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = motd,
                onValueChange = { motd = it },
                label = { Text("MOTD (lista de servidores)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Text("Limite de Memória RAM: ${ramMb.roundToInt()} MB (Recomendado LG K40S: 320–420 MB)")
            Slider(value = ramMb, onValueChange = { ramMb = it }, valueRange = 192f..1024f)

            Text("Máximo de Jogadores: ${maxPlayers.roundToInt()}")
            Slider(value = maxPlayers, onValueChange = { maxPlayers = it }, valueRange = 2f..20f)

            Text("Distância de Renderização (Chunks): ${chunkRadius.roundToInt()} (Recomendado: 5–6)")
            Slider(value = chunkRadius, onValueChange = { chunkRadius = it }, valueRange = 4f..12f)

            Text("Transporte Bedrock")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val labels = mapOf(
                    TransportMode.DUAL to "Dual: NetherNet 1.26 + RakNet (Recomendado)",
                    TransportMode.RAKNET to "RakNet UDP (Legado)",
                    TransportMode.NETHERNET to "Somente NetherNet 1.26"
                )
                TransportMode.entries.forEach { mode ->
                    FilterChip(
                        selected = transport == mode,
                        onClick = { transport = mode },
                        label = { Text(labels[mode] ?: mode.name, maxLines = 1, softWrap = false) }
                    )
                }
            }

            SwitchRow("Exigir Conta Xbox Live (Online Mode)", xboxAuth) { xboxAuth = it }
            SwitchRow("Ativar Whitelist", whitelist) { whitelist = it }

            Button(
                onClick = {
                    onSaveProfile(
                        profile.copy(
                            name = name.ifBlank { profile.name },
                            motd = motd,
                            ramLimitMb = ramMb.roundToInt(),
                            maxPlayers = maxPlayers.roundToInt(),
                            chunkRadius = chunkRadius.roundToInt(),
                            xboxAuthRequired = xboxAuth,
                            whitelistEnabled = whitelist,
                            transportMode = transport,
                            minecraftVersion = mcVersion
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Salvar Configurações do Servidor")
            }
        }

        SectionCard(title = "Perfis de Servidor (${profiles.size})") {
            profiles.forEach { p ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stripMinecraftCodes(p.name),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Porta Fixa ${p.externalPort} • ${p.minecraftVersion.advertisedVersion} • ${p.ramLimitMb} MB",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (p.id == profile.id) {
                        Text("Ativo", color = EmeraldPrimary, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    } else {
                        CompactOutlinedButton(onClick = { onSelectProfile(p) }) { Text("Usar", maxLines = 1, softWrap = false) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newSrvName,
                    onValueChange = { newSrvName = it },
                    label = { Text("Novo perfil") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                CompactButton(onClick = {
                    onCreateProfile(newSrvName)
                    newSrvName = ""
                }) { Text("Criar", maxLines = 1, softWrap = false) }
            }
        }
    }

    if (showVersionPicker) {
        AlertDialog(
            onDismissRequest = { showVersionPicker = false },
            title = { Text("Escolher Versão Bedrock") },
            text = {
                LazyColumn(modifier = Modifier.height(380.dp)) {
                    items(BedrockVersionOption.entries) { ver ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    mcVersion = ver
                                    showVersionPicker = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = mcVersion == ver,
                                onClick = {
                                    mcVersion = ver
                                    showVersionPicker = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ver.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text("Protocolo ${ver.protocolId}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVersionPicker = false }) { Text("Fechar") }
            }
        )
    }
}

@Composable
fun LobbyScreen(
    lobbyConfig: LobbyConfig,
    snapshot: HostingSnapshot,
    onSaveLobby: (LobbyConfig) -> Unit,
    onRestartLobby: () -> Unit,
    onTestMessages: () -> Unit
) {
    var serverName by remember(lobbyConfig) { mutableStateOf(stripMinecraftCodes(lobbyConfig.serverName)) }
    var welcomeTitle by remember(lobbyConfig) { mutableStateOf(stripMinecraftCodes(lobbyConfig.welcomeTitle)) }
    var welcomeSub by remember(lobbyConfig) { mutableStateOf(stripMinecraftCodes(lobbyConfig.welcomeSubtitle)) }
    var bossText by remember(lobbyConfig) { mutableStateOf(stripMinecraftCodes(lobbyConfig.initialBossBarText)) }
    var showBoss by remember(lobbyConfig) { mutableStateOf(lobbyConfig.showBossBar) }
    var messagesRaw by remember(lobbyConfig) {
        mutableStateOf(lobbyConfig.waitingMessages.joinToString("\n") { stripMinecraftCodes(it) })
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "Servidor 2 — Lobby / Sala de Espera") {
            StatusPill("Lobby", snapshot.lobbyState)
            Text(
                "Jogadores esperando no Lobby agora: ${if (snapshot.lobbyPlayers.isEmpty()) "nenhum" else snapshot.lobbyPlayers.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Enquanto o Servidor Principal está desligado (0 MB RAM), o Lobby consome ~22–40 MB e recebe seus amigos instantaneamente sem tela de erro, acionando o mundo principal automaticamente.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactOutlinedButton(onClick = onRestartLobby, modifier = Modifier.weight(1f)) {
                    Text("Reiniciar Lobby", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                CompactOutlinedButton(onClick = onTestMessages, modifier = Modifier.weight(1f)) {
                    Text("Testar Mensagens", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        SectionCard(title = "Mensagens de Boas-vindas e Progresso") {
            OutlinedTextField(
                value = serverName,
                onValueChange = { serverName = it },
                label = { Text("Nome do Lobby no Ping") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = welcomeTitle,
                onValueChange = { welcomeTitle = it },
                label = { Text("Título na Tela") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = welcomeSub,
                onValueChange = { welcomeSub = it },
                label = { Text("Subtítulo na Tela") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = bossText,
                onValueChange = { bossText = it },
                label = { Text("Texto Inicial da BossBar") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            SwitchRow("Exibir Barra de Progresso (BossBar)", showBoss) { showBoss = it }
            OutlinedTextField(
                value = messagesRaw,
                onValueChange = { messagesRaw = it },
                label = { Text("Mensagens Sequenciais (uma por linha)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 6
            )
            Button(
                onClick = {
                    val list = messagesRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    onSaveLobby(
                        lobbyConfig.copy(
                            serverName = serverName,
                            welcomeTitle = welcomeTitle,
                            welcomeSubtitle = welcomeSub,
                            initialBossBarText = bossText,
                            showBossBar = showBoss,
                            waitingMessages = list.ifEmpty { lobbyConfig.waitingMessages }
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Salvar Configurações do Lobby")
            }
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
