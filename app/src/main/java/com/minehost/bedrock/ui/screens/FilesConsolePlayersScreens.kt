package com.minehost.bedrock.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minehost.bedrock.core.model.HostingSnapshot
import com.minehost.bedrock.core.server.FileEntryInfo
import com.minehost.bedrock.core.server.PlayerAdminLists
import com.minehost.bedrock.ui.components.SectionCard
import com.minehost.bedrock.ui.components.formatBytes
import com.minehost.bedrock.ui.theme.AmberWarn
import com.minehost.bedrock.ui.theme.CrimsonError
import com.minehost.bedrock.ui.theme.EmeraldPrimary
import com.minehost.bedrock.ui.theme.ObsidianBg
import kotlinx.coroutines.launch

@Composable
fun FileManagerScreen(
    currentPath: String,
    entries: List<FileEntryInfo>,
    onOpenDir: (String) -> Unit,
    onUpDir: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onCreateFile: (String) -> Unit,
    onReadText: suspend (String) -> Result<String>,
    onWriteText: (String, String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onImportFile: (Uri, String) -> Unit,
    onExportFile: (String, Uri) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showNewFolder by remember { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileEntryInfo?>(null) }
    var editingPath by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf("") }
    var exportRelPath by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onImportFile(uri, "arquivo_${System.currentTimeMillis() % 10000}.dat")
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val path = exportRelPath
        if (uri != null && path != null) onExportFile(path, uri)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SectionCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "/${currentPath}",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Row {
                    if (currentPath.isNotEmpty()) {
                        IconButton(onClick = onUpDir) { Icon(Icons.Default.ArrowUpward, "Acima") }
                    }
                    IconButton(onClick = { showNewFolder = true }) { Icon(Icons.Default.CreateNewFolder, "Nova Pasta") }
                    IconButton(onClick = { showNewFile = true }) { Icon(Icons.Default.NoteAdd, "Novo Arquivo") }
                }
            }
            OutlinedButton(onClick = { importLauncher.launch("*/*") }, modifier = Modifier.fillMaxWidth()) {
                Text("Importar Arquivo nesta Pasta")
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(entries, key = { it.relativePath }) { entry ->
                SectionCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (entry.isDirectory) {
                                    onOpenDir(entry.relativePath)
                                } else {
                                    scope.launch {
                                        onReadText(entry.relativePath).onSuccess { txt ->
                                            editingPath = entry.relativePath
                                            editingText = txt
                                        }
                                    }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (entry.isDirectory) AmberWarn else EmeraldPrimary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                if (entry.isDirectory) "Pasta" else formatBytes(entry.sizeBytes),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (!entry.isDirectory) {
                            TextButton(onClick = {
                                exportRelPath = entry.relativePath
                                exportLauncher.launch(entry.name)
                            }) { Text("Exportar") }
                        }
                        IconButton(onClick = { renameTarget = entry }) {
                            Icon(Icons.Default.DriveFileRenameOutline, "Renomear")
                        }
                        IconButton(onClick = { onDelete(entry.relativePath) }) {
                            Icon(Icons.Default.Delete, "Excluir", tint = CrimsonError)
                        }
                    }
                }
            }
        }
    }

    if (showNewFolder) {
        PromptInputDialog("Nova Pasta", "Nome da pasta", onDismiss = { showNewFolder = false }) { name ->
            onCreateFolder(name)
            showNewFolder = false
        }
    }
    if (showNewFile) {
        PromptInputDialog("Novo Arquivo", "Ex.: config.json", onDismiss = { showNewFile = false }) { name ->
            onCreateFile(name)
            showNewFile = false
        }
    }
    renameTarget?.let { target ->
        PromptInputDialog("Renomear", target.name, initial = target.name, onDismiss = { renameTarget = null }) { newName ->
            onRename(target.relativePath, newName)
            renameTarget = null
        }
    }
    editingPath?.let { path ->
        AlertDialog(
            onDismissRequest = { editingPath = null },
            title = { Text(path, fontFamily = FontFamily.Monospace, fontSize = 14.sp) },
            text = {
                OutlinedTextField(
                    value = editingText,
                    onValueChange = { editingText = it },
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            },
            confirmButton = {
                Button(onClick = {
                    onWriteText(path, editingText)
                    editingPath = null
                }) { Text("Salvar") }
            },
            dismissButton = {
                TextButton(onClick = { editingPath = null }) { Text("Fechar") }
            }
        )
    }
}

@Composable
private fun PromptInputDialog(
    title: String,
    label: String,
    initial: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
        },
        confirmButton = { Button(onClick = { if (text.isNotBlank()) onConfirm(text.trim()) }) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleScreen(
    mainLogs: List<String>,
    lobbyLogs: List<String>,
    proxyLogs: List<String>,
    tunnelLogs: List<String>,
    onSendCommand: (String, String) -> Unit
) {
    var tabIdx by remember { mutableIntStateOf(0) }
    val tabs = listOf("Principal" to "main", "Lobby" to "lobby", "Proxy" to "proxy", "Túnel" to "tunnel")
    val activeLogs = when (tabIdx) {
        0 -> mainLogs
        1 -> lobbyLogs
        2 -> proxyLogs
        else -> tunnelLogs
    }
    var cmdInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(activeLogs.size, tabIdx) {
        if (activeLogs.isNotEmpty()) {
            listState.scrollToItem(activeLogs.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tabIdx) {
            tabs.forEachIndexed { idx, (label, _) ->
                Tab(selected = tabIdx == idx, onClick = { tabIdx = idx }, text = { Text(label) })
            }
        }

        if (tabIdx == 0) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("list", "save-all", "time set day", "weather clear", "help").forEach { quick ->
                    OutlinedButton(onClick = { onSendCommand("main", quick) }) { Text(quick) }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(ObsidianBg)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            items(activeLogs) { line ->
                Text(
                    text = line,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = when {
                        line.contains("ERROR", true) || line.contains("FATAL", true) -> CrimsonError
                        line.contains("READY", true) || line.contains("JOIN", true) -> EmeraldPrimary
                        else -> Color(0xFFD1D5DB)
                    }
                )
            }
        }

        if (tabIdx == 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = cmdInput,
                    onValueChange = { cmdInput = it },
                    label = { Text("Comando (ex: say Olá, op Steve)") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = {
                    if (cmdInput.isNotBlank()) {
                        onSendCommand(tabs[tabIdx].second, cmdInput)
                        cmdInput = ""
                    }
                }) {
                    Icon(Icons.Default.Send, "Enviar", tint = EmeraldPrimary)
                }
            }
        }
    }
}

@Composable
fun PlayersScreen(
    snapshot: HostingSnapshot,
    lists: PlayerAdminLists,
    onPlayerAction: (String, String, String) -> Unit
) {
    var nameInput by remember { mutableStateOf("") }
    var reasonInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = "Conectados Agora") {
            Text("Servidor Principal (${snapshot.mainPlayers.size}): ${if (snapshot.mainPlayers.isEmpty()) "nenhum" else snapshot.mainPlayers.joinToString(", ")}")
            Text("Lobby de Espera (${snapshot.lobbyPlayers.size}): ${if (snapshot.lobbyPlayers.isEmpty()) "nenhum" else snapshot.lobbyPlayers.joinToString(", ")}")
        }

        SectionCard(title = "Ações Administrativas") {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Gamertag / Nick do jogador") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = reasonInput,
                onValueChange = { reasonInput = it },
                label = { Text("Motivo (para kick/ban opcional)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (nameInput.isNotBlank()) onPlayerAction("op", nameInput, "") }, modifier = Modifier.weight(1f)) {
                    Text("Dar OP")
                }
                OutlinedButton(onClick = { if (nameInput.isNotBlank()) onPlayerAction("wl_add", nameInput, "") }, modifier = Modifier.weight(1f)) {
                    Text("+ Whitelist")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { if (nameInput.isNotBlank()) onPlayerAction("kick", nameInput, reasonInput) }, modifier = Modifier.weight(1f)) {
                    Text("Expulsar")
                }
                Button(
                    onClick = { if (nameInput.isNotBlank()) onPlayerAction("ban", nameInput, reasonInput) },
                    modifier = Modifier.weight(1f),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = CrimsonError)
                ) { Text("Banir") }
            }
        }

        SectionCard(title = "Operadores (OPs): ${lists.ops.size}") {
            lists.ops.forEach { op ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(op)
                    TextButton(onClick = { onPlayerAction("deop", op, "") }) { Text("Remover OP", color = CrimsonError) }
                }
            }
        }

        SectionCard(title = "Whitelist: ${lists.whitelist.size}") {
            lists.whitelist.forEach { w ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(w)
                    TextButton(onClick = { onPlayerAction("wl_remove", w, "") }) { Text("Remover") }
                }
            }
        }

        SectionCard(title = "Banidos: ${lists.bans.size}") {
            lists.bans.forEach { b ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${b.name} (${b.reason})")
                    TextButton(onClick = { onPlayerAction("pardon", b.name, "") }) { Text("Desbanir") }
                }
            }
        }
    }
}
