package com.kaitaz.app.ui.notes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.NoteEntity
import com.kaitaz.app.ui.components.*
import kotlinx.coroutines.launch

@Composable
fun NotesListScreen(container: AppContainer, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val notes by container.notes.all.collectAsState(initial = emptyList())
    val memories by container.notes.memories.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=Catatan, 1=Memori Kunci
    var newMemKey by remember { mutableStateOf("") }
    var newMemVal by remember { mutableStateOf("") }

    BackScaffold(
        "Catatan & Memori Lokal", onBack,
        floatingActionButton = {
            if (tab == 0) FloatingActionButton(onClick = { onEdit("new") }) { Icon(Icons.Outlined.Add, "Catatan baru") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Catatan (${notes.size})") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Memori Kunci (${memories.size})") })
            }
            if (tab == 0) {
                if (notes.isEmpty()) Text("Belum ada catatan lokal. Buat manual atau minta AI menjalankan buat_catatan.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(notes, key = { it.id }) { n ->
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onEdit(n.id) }) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(n.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(n.content.take(140).replace('\n', ' '), fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { scope.launch { container.notes.save(n.copy(pinnedToContext = !n.pinnedToContext)) } }) {
                                    Icon(Icons.Outlined.PushPin, "Pin ke konteks", tint = if (n.pinnedToContext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            } else {
                CardBox {
                    Text("Tambah Memori Kunci", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(newMemKey, { newMemKey = it }, label = { Text("Kunci (mis. nama_proyek)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(newMemVal, { newMemVal = it }, label = { Text("Nilai") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Button(enabled = newMemKey.isNotBlank() && newMemVal.isNotBlank(), onClick = {
                        scope.launch { container.notes.saveMemory(newMemKey, newMemVal); newMemKey = ""; newMemVal = "" }
                    }) { Text("Simpan Memori") }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(memories, key = { it.key }) { m ->
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.key, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                                    Text(m.value, fontSize = 14.sp)
                                }
                                IconButton(onClick = { scope.launch { container.notes.deleteMemory(m.key) } }) { Icon(Icons.Outlined.Delete, "Hapus") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NoteEditScreen(container: AppContainer, id: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var loaded by remember { mutableStateOf<NoteEntity?>(null) }
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var pinned by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != "new") {
            container.notes.get(id)?.let { n -> loaded = n; title = n.title; content = n.content; pinned = n.pinnedToContext }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write("# $title\n\n$content".toByteArray()) } }
    }

    BackScaffold(
        if (id == "new") "Catatan Baru" else "Edit Catatan", onBack,
        actions = {
            TextButton(onClick = { preview = !preview }) { Text(if (preview) "Edit" else "Pratinjau") }
            IconButton(onClick = { exporter.launch("${title.ifBlank { "catatan" }}.md") }) { Icon(Icons.Outlined.Download, "Ekspor .md") }
            if (loaded != null) IconButton(onClick = { scope.launch { container.notes.delete(loaded!!.id); onBack() } }) { Icon(Icons.Outlined.Delete, "Hapus") }
            TextButton(onClick = {
                scope.launch {
                    val entity = (loaded ?: NoteEntity(container.notes.newId(), title, content)).copy(
                        title = title.trim().ifBlank { "Catatan Tanpa Judul" }, content = content, pinnedToContext = pinned
                    )
                    container.notes.save(entity); onBack()
                }
            }) { Text("Simpan", fontWeight = FontWeight.SemiBold) }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Judul Catatan (.md)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().clickable { pinned = !pinned }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(pinned, { pinned = it })
                Column {
                    Text("Sematkan ke Konteks AI (Context Pin)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Isi catatan ini otomatis dibaca AI sebagai referensi di chat.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (preview) {
                CardBox { MarkdownText(content.ifBlank { "*Catatan masih kosong.*" }) }
            } else {
                OutlinedTextField(
                    content, { content = it }, label = { Text("Isi Markdown") }, minLines = 14,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
