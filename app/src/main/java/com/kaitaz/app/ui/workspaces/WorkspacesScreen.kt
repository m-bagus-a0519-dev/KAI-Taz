package com.kaitaz.app.ui.workspaces

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.WorkspaceEntity
import com.kaitaz.app.ui.components.BackScaffold
import kotlinx.coroutines.launch

@Composable
fun WorkspacesScreen(container: AppContainer, onBack: () -> Unit, onOpenWorkspaceChat: (String) -> Unit) {
    val list by container.workspaces.all.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<WorkspaceEntity?>(null) }

    BackScaffold(
        "Ruang Kerja (Proyek)", onBack,
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = WorkspaceEntity(container.workspaces.newId(), "") }) { Icon(Icons.Outlined.Add, "Proyek baru") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Setiap ruang kerja punya instruksi, model bawaan, dokumen acuan, catatan, memori, dan chat sendiri.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (list.isEmpty()) Text("Belum ada Ruang Kerja. Ketuk + untuk membuat proyek baru.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list, key = { it.id }) { ws ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onOpenWorkspaceChat(ws.id) }) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.FolderSpecial, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ws.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                if (ws.description.isNotBlank()) Text(ws.description, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (ws.systemPrompt.isNotBlank()) Text("Instruksi: ${ws.systemPrompt.take(70)}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { editing = ws }) { Icon(Icons.Outlined.Edit, "Edit") }
                        }
                    }
                }
            }
        }
    }

    editing?.let { w ->
        var name by remember(w.id) { mutableStateOf(w.name) }
        var desc by remember(w.id) { mutableStateOf(w.description) }
        var prompt by remember(w.id) { mutableStateOf(w.systemPrompt) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (w.name.isBlank()) "Ruang Kerja Baru" else "Edit Ruang Kerja") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nama Proyek") }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text("Deskripsi singkat") }, singleLine = true)
                    OutlinedTextField(prompt, { prompt = it }, label = { Text("System Prompt Khusus") }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    scope.launch { container.workspaces.save(w.copy(name = name.trim(), description = desc.trim(), systemPrompt = prompt.trim())); editing = null }
                }) { Text("Simpan") }
            },
            dismissButton = {
                Row {
                    if (w.name.isNotBlank()) TextButton(onClick = { scope.launch { container.workspaces.delete(w.id); editing = null } }) { Text("Hapus", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { editing = null }) { Text("Batal") }
                }
            }
        )
    }
}
