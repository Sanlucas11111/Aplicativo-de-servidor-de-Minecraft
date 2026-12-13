package com.minehost.bedrock.ui.screens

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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.model.LobbyConfig
import com.minehost.bedrock.core.model.ProcessState
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.TransportMode
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.StatusPill
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import kotlin.math.roundToInt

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
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var motd by remember(profile.id) { mutableStateOf(profile.motd) }
    var ramMb by remember(profile.id) { mutableFloatStateOf(profile.ramLimitMb.toFloat()) }
    var maxPlayers by remember(profile.id) { mutableFloatStateOf(profile.maxPlayers.toFloat()) }
    var chunkRadius by remember(profile.id) { mutableFloatStateOf(profile.chunkRadius.toFloat()) }
    var xboxAuth by remember(profile.id) { mutableStateOf(profile.xboxAuthRequired) }
    var whitelist by remember(profile.id) { mutableStateOf(profile.whitelistEnabled) }
    var transport by remember(profile.id) { mutableStateOf(profile.transportMode) }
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
            Text("Motor Nativo ARM: Bedrock Protocol 1.26.70 (Dragonfly Engine — Zero JVM)")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onStartMain,
                    enabled = snapshot.mainState == ProcessState.STOPPED || snapshot.mainState == ProcessState.ERROR,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) { Text("Iniciar") }
                Button(
                    onClick = onStopMain,
                    enabled = snapshot.mainState == ProcessState.ONLINE || snapshot.mainState == ProcessState.STARTING,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonError)
                ) { Text("Desligar") }
                OutlinedButton(
                    onClick = onRestartMain,
                    enabled = snapshot.mainState == ProcessState.ONLINE,
                    modifier = Modifier.weight(1f)
                ) { Text("Reiniciar") }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransportMode.entries.forEach { mode ->
                    FilterChip(
                        selected = transport == mode,
                        onClick = { transport = mode },
                        label = { Text(mode.name) }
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
                            transportMode = transport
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
                        Text(p.name, style = MaterialTheme.typography.titleSmall)
                        Text("Porta ${p.externalPort} • RAM ${p.ramLimitMb} MB", style = MaterialTheme.typography.bodySmall)
                    }
                    if (p.id == profile.id) {
                        Text("Ativo", color = EmeraldPrimary)
                    } else {
                        OutlinedButton(onClick = { onSelectProfile(p) }) { Text("Usar") }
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
                Button(onClick = {
                    onCreateProfile(newSrvName)
                    newSrvName = ""
                }) { Text("Criar") }
            }
        }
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
    var serverName by remember(lobbyConfig) { mutableStateOf(lobbyConfig.serverName) }
    var welcomeTitle by remember(lobbyConfig) { mutableStateOf(lobbyConfig.welcomeTitle) }
    var welcomeSub by remember(lobbyConfig) { mutableStateOf(lobbyConfig.welcomeSubtitle) }
    var bossText by remember(lobbyConfig) { mutableStateOf(lobbyConfig.initialBossBarText) }
    var showBoss by remember(lobbyConfig) { mutableStateOf(lobbyConfig.showBossBar) }
    var messagesRaw by remember(lobbyConfig) { mutableStateOf(lobbyConfig.waitingMessages.joinToString("\n")) }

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
                OutlinedButton(onClick = onRestartLobby, modifier = Modifier.weight(1f)) {
                    Text("Reiniciar Lobby")
                }
                OutlinedButton(onClick = onTestMessages, modifier = Modifier.weight(1f)) {
                    Text("Testar Mensagens")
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
