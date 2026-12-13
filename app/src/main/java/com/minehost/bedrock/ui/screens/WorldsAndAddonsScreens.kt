package com.minehost.bedrock.ui.screens

import android.net.Uri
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minehost.bedrock.core.model.AddonPackInfo
import com.minehost.bedrock.core.model.DifficultyOption
import com.minehost.bedrock.core.model.GameModeOption
import com.minehost.bedrock.core.model.NativePluginsConfig
import com.minehost.bedrock.core.model.ServerProfile
import com.minehost.bedrock.core.model.WorldSummary
import com.minehost.bedrock.core.model.WorldType
import com.minehost.bedrock.core.server.OnlineAddonHit
import com.minehost.bedrock.ui.components.CompactButton
import com.minehost.bedrock.ui.components.CompactOutlinedButton
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.TutorialAccordionCard
import com.minehost.bedrock.ui.components.formatBytes
import com.minehost.bedrock.ui.components.stripMinecraftCodes
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import kotlin.random.Random

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorldsScreen(
    profile: ServerProfile,
    worlds: List<WorldSummary>,
    onSaveProfile: (ServerProfile) -> Unit,
    onCreateWorld: (ServerProfile, String) -> Unit,
    onActivateWorld: (String) -> Unit,
    onDeleteWorld: (String) -> Unit,
    onImportWorld: (Uri, String) -> Unit,
    onExportWorld: (String, Uri) -> Unit
) {
    var seed by remember(profile.id) { mutableStateOf(profile.seed) }
    var gamemode by remember(profile.id) { mutableStateOf(profile.gamemode) }
    var difficulty by remember(profile.id) { mutableStateOf(profile.difficulty) }
    var worldType by remember(profile.id) { mutableStateOf(profile.worldType) }
    var structures by remember(profile.id) { mutableStateOf(profile.generateStructures) }
    var rules by remember(profile.id) { mutableStateOf(profile.gamerules) }
    var newWorldName by remember { mutableStateOf("") }
    var exportFolder by remember { mutableStateOf(profile.activeWorldFolder) }

    val draftProfile = profile.copy(
        seed = seed,
        gamemode = gamemode,
        difficulty = difficulty,
        worldType = worldType,
        generateStructures = structures,
        gamerules = rules
    )

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            onImportWorld(uri, "importado_${System.currentTimeMillis() % 10000}")
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            onExportWorld(exportFolder, uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TutorialAccordionCard(
            title = "Tutorial: Como criar ou colocar seu mundo do Minecraft aqui",
            steps = listOf(
                "Para criar um mundo novo do zero: escolha a Seed, Tipo, Modo e Dificuldade abaixo, digite o nome e toque em 'Criar'. O aplicativo já gera o mapa (level.dat) pronto para jogar.",
                "Para colocar um mundo que você já tem no Minecraft do celular: no Minecraft vá em Editar Mundo -> Exportar Mundo (ou use o gerenciador de arquivos na pasta games/com.mojang/minecraftWorlds e compacte os arquivos level.dat + pasta db em .zip).",
                "Toque no botão 'Importar Mundo (.mcworld / .zip)' abaixo e selecione o arquivo. Depois toque em 'Usar' no mundo importado.",
                "Dica PC -> Celular: você também pode criar e testar mundos no computador pelo 'Rodar-MineHost-No-PC.bat', clicar em 'Baixar .mcworld' e importar aqui."
            )
        )

        SectionCard(title = "Configurações do Mundo e Gamerules") {
            Text(
                "Versão alvo do servidor: ${profile.minecraftVersion.displayName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = seed,
                onValueChange = { seed = it },
                label = { Text("Seed Personalizada (número ou texto)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "Ilha Survival" to "1029384756",
                    "Vila Costeira" to "-88442211",
                    "Picos Nevados" to "77331199",
                    "Planície" to "8675309",
                    "Aleatória" to Random.nextInt(100000, 9999999).toString()
                ).forEach { (label, valSeed) ->
                    CompactOutlinedButton(onClick = { seed = valSeed }) {
                        Text(label, maxLines = 1, softWrap = false)
                    }
                }
            }

            Text("Modo de Jogo Padrão")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GameModeOption.entries.forEach { gm ->
                    FilterChip(selected = gamemode == gm, onClick = { gamemode = gm }, label = { Text(gm.displayName) })
                }
            }
            Text("Dificuldade")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DifficultyOption.entries.forEach { df ->
                    FilterChip(selected = difficulty == df, onClick = { difficulty = df }, label = { Text(df.displayName) })
                }
            }
            Text("Tipo de Terreno")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WorldType.entries.forEach { wt ->
                    FilterChip(selected = worldType == wt, onClick = { worldType = wt }, label = { Text(wt.displayName) })
                }
            }

            SwitchRow("Gerar Estruturas (Cabanas/Ruínas)", structures) { structures = it }
            SwitchRow("PvP entre Amigos", rules.pvp) { rules = rules.copy(pvp = it) }
            SwitchRow("Manter Inventário ao Morrer (KeepInventory)", rules.keepInventory) { rules = rules.copy(keepInventory = it) }
            SwitchRow("Ciclo de Dia e Noite", rules.doDaylightCycle) { rules = rules.copy(doDaylightCycle = it) }
            SwitchRow("Ciclo de Clima", rules.doWeatherCycle) { rules = rules.copy(doWeatherCycle = it) }
            SwitchRow("Mostrar Coordenadas", rules.showCoordinates) { rules = rules.copy(showCoordinates = it) }

            Button(
                onClick = { onSaveProfile(draftProfile) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Salvar Regras do Mundo") }
        }

        SectionCard(title = "Criar ou Importar Mundo (.mcworld / .zip)") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newWorldName,
                    onValueChange = { newWorldName = it },
                    label = { Text("Nome do novo mundo") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                CompactButton(onClick = {
                    val trimmed = newWorldName.trim()
                    if (trimmed.isNotEmpty()) {
                        onCreateWorld(draftProfile, trimmed)
                        newWorldName = ""
                    }
                }) { Text("Criar", maxLines = 1, softWrap = false) }
            }
            OutlinedButton(
                onClick = { importLauncher.launch("*/*") },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Importar Mundo (.mcworld / .zip)") }
        }

        SectionCard(title = "Mundos no Aparelho (${worlds.size})") {
            worlds.forEach { w ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stripMinecraftCodes(w.displayName),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (w.isActive) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Ativo",
                                color = EmeraldPrimary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Text(
                        "Pasta: ${w.folderName} • ${formatBytes(w.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!w.isActive) {
                            CompactOutlinedButton(
                                onClick = { onActivateWorld(w.folderName) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Usar", maxLines = 1, softWrap = false) }
                        }
                        CompactOutlinedButton(
                            onClick = {
                                exportFolder = w.folderName
                                exportLauncher.launch("${w.folderName}.mcworld")
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Exportar", maxLines = 1, softWrap = false) }
                        if (!w.isActive && w.folderName != "world") {
                            CompactOutlinedButton(
                                onClick = { onDeleteWorld(w.folderName) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Excluir", color = CrimsonError, maxLines = 1, softWrap = false) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddonsPluginsScreen(
    pluginsConfig: NativePluginsConfig,
    addons: List<AddonPackInfo>,
    onlineHits: List<OnlineAddonHit>,
    curseForgeKey: String,
    onSavePlugins: (NativePluginsConfig) -> Unit,
    onImportAddon: (Uri, String) -> Unit,
    onToggleAddon: (AddonPackInfo) -> Unit,
    onDeleteAddon: (AddonPackInfo) -> Unit,
    onSearchOnline: (String, String) -> Unit,
    onInstallModrinth: (OnlineAddonHit) -> Unit,
    onSaveCurseForgeKey: (String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Plugins", "Addons", "Catálogo")

    val importPackLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            onImportAddon(uri, "addon_${System.currentTimeMillis() % 10000}.mcpack")
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(title, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                0 -> {
                    var cfg by remember(pluginsConfig) { mutableStateOf(pluginsConfig) }
                    SectionCard(title = "Plugins Nativos Leves (Zero JVM)") {
                        Text(
                            "Estes plugins rodam direto no motor nativo em Go sem gastar RAM extra no LG K40S.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SwitchRow("Comandos de Amigos (!sethome, !home, !spawn, !tpa)", cfg.friendsEssentials) {
                            cfg = cfg.copy(friendsEssentials = it)
                        }
                        SwitchRow("Kit Inicial na 1ª Entrada (Ferramentas + Pão)", cfg.starterKit) {
                            cfg = cfg.copy(starterKit = it)
                        }
                        SwitchRow("Proteção da Área de Spawn", cfg.spawnProtection) {
                            cfg = cfg.copy(spawnProtection = it)
                        }
                        SwitchRow("Mensagem Automática Periódica", cfg.autoBroadcaster) {
                            cfg = cfg.copy(autoBroadcaster = it)
                        }
                        SwitchRow("Boas-vindas Customizadas no Mundo", cfg.welcomeMotd) {
                            cfg = cfg.copy(welcomeMotd = it)
                        }
                        OutlinedTextField(
                            value = cfg.welcomeMessage,
                            onValueChange = { cfg = cfg.copy(welcomeMessage = it) },
                            label = { Text("Mensagem de Boas-vindas") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(onClick = { onSavePlugins(cfg) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Salvar Plugins Nativos")
                        }
                    }
                }
                1 -> {
                    SectionCard(title = "Importar Pacote Manual (.mcpack / .mcaddon / .zip)") {
                        Button(onClick = { importPackLauncher.launch("*/*") }, modifier = Modifier.fillMaxWidth()) {
                            Text("Importar Arquivo .mcpack / .mcaddon")
                        }
                    }
                    SectionCard(title = "Instalados (${addons.size})") {
                        if (addons.isEmpty()) {
                            Text("Nenhum addon/textura instalado.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            addons.forEach { a ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "${stripMinecraftCodes(a.name)} v${a.version}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "Tipo: ${a.type} • ${formatBytes(a.sizeBytes)} • Deps: ${a.dependencies.size}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        CompactOutlinedButton(
                                            onClick = { onToggleAddon(a) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(if (a.enabled) "Desativar" else "Ativar", maxLines = 1, softWrap = false)
                                        }
                                        CompactOutlinedButton(
                                            onClick = { onDeleteAddon(a) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Remover", color = CrimsonError, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    var query by remember { mutableStateOf("") }
                    var source by remember { mutableStateOf("Modrinth") }
                    var cfKeyInput by remember(curseForgeKey) { mutableStateOf(curseForgeKey) }

                    SectionCard(title = "Pesquisar Modrinth / CurseForge Bedrock") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = source == "Modrinth", onClick = { source = "Modrinth" }, label = { Text("Modrinth (Aberto)") })
                            FilterChip(selected = source == "CurseForge", onClick = { source = "CurseForge" }, label = { Text("CurseForge") })
                        }
                        if (source == "CurseForge") {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = cfKeyInput,
                                    onValueChange = { cfKeyInput = it },
                                    label = { Text("CurseForge API Key (x-api-key)") },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true
                                )
                                Spacer(Modifier.width(8.dp))
                                CompactOutlinedButton(onClick = { onSaveCurseForgeKey(cfKeyInput) }) {
                                    Text("Salvar", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                label = { Text("Buscar texturas / pacotes...") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            Spacer(Modifier.width(8.dp))
                            CompactButton(onClick = { onSearchOnline(query, source) }) {
                                Text("Buscar", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    onlineHits.forEach { hit ->
                        SectionCard(title = "${hit.title} (${hit.source})") {
                            Text(hit.summary, style = MaterialTheme.typography.bodySmall)
                            Text("Autor: ${hit.author} • Downloads: ${hit.downloads}", style = MaterialTheme.typography.labelSmall)
                            if (hit.source == "Modrinth") {
                                Button(onClick = { onInstallModrinth(hit) }) {
                                    Text("Instalar Resource Pack")
                                }
                            } else {
                                Text(
                                    "Para mods/addons do CurseForge que restringem download direto pela API, baixe o .mcpack e importe na aba 'Addons'.",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
