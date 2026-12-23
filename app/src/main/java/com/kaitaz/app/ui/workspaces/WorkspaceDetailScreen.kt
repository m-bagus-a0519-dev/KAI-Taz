package com.kaitaz.app.ui.workspaces

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.kaitaz.app.data.db.NoteEntity
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.domain.RefDoc
import com.kaitaz.app.domain.Tokens
import com.kaitaz.app.ui.components.BackScaffold
import com.kaitaz.app.ui.components.CardBox
import com.kaitaz.app.ui.components.SectionLabel
import com.kaitaz.app.workflow.WfTime
import com.kaitaz.app.domain.DocIndex
import com.kaitaz.app.domain.DocChunk
import com.kaitaz.app.domain.LocalSearch
import com.kaitaz.app.ui.components.highlighted
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** Halaman satu proyek: chat, dokumen acuan, catatan, memori, dan model bawaan di satu tempat. */
@Composable
fun WorkspaceDetailScreen(container: AppContainer, id: String, onBack: () -> Unit, onOpenChat: (String) -> Unit, onNewChat: (String) -> Unit, onOpenNote: (String) -> Unit) {
    val all by container.workspaces.all.collectAsState(initial = emptyList())
    val ws = all.firstOrNull { it.id == id }
    val chats by remember(id) { container.chats.observeByWorkspace(id) }.collectAsState(initial = emptyList())
    val notes by container.notes.all.collectAsState(initial = emptyList())
    val memories by container.notes.memories.collectAsState(initial = emptyList())
    val provider by container.providers.active.collectAsState(initial = null)
    val models by remember(provider?.id) { container.models.observe(provider?.id.orEmpty()) }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val docs = remember(ws?.refDocsJson) { RefDoc.decode(ws?.refDocsJson) }
    var msg by remember { mutableStateOf<String?>(null) }
    var modelMenu by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            var added = 0; var err: String? = null
            uris.forEach { u ->
                runCatching {
                    val a = container.files.extract(u)
                    if (a.text.isNullOrBlank()) { File(a.localPath).delete(); error("${a.fileName}: tidak ada teks yang bisa dibaca") }
                    val cur = container.workspaces.get(id) ?: error("Ruang kerja sudah dihapus")
                    container.workspaces.save(cur.copy(refDocsJson = RefDoc.encode(RefDoc.decode(cur.refDocsJson).filterNot { it.name == a.fileName } + RefDoc(a.fileName, a.localPath, a.text))))
                }.onSuccess { added++ }.onFailure { err = it.message }
            }
            msg = err ?: "$added dokumen ditambahkan."
        }
    }

    BackScaffold(ws?.name ?: "Ruang Kerja", onBack) { pad ->
        if (ws == null) { Text("Ruang kerja tidak ditemukan.", Modifier.padding(pad).padding(16.dp)); return@BackScaffold }
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ws.description.isNotBlank()) Text(ws.description, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { onNewChat(id) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Chat baru di proyek ini") }

            CardBox {
                Text("Model bawaan", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    Row(Modifier.fillMaxWidth().clickable { modelMenu = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(models.firstOrNull { it.id == ws.defaultModelId }?.name ?: ws.defaultModelId ?: "Ikuti model terakhir", fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(Icons.Outlined.KeyboardArrowDown, "Pilih model")
                    }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        DropdownMenuItem(text = { Text("Ikuti model terakhir") }, onClick = { modelMenu = false; scope.launch { container.workspaces.save(ws.copy(defaultModelId = null)) } })
                        models.filter { !it.imageGen && !it.tts && !it.stt && !it.videoGen && !it.musicGen }.take(60).forEach { m ->
                            DropdownMenuItem(text = { Text(m.name) }, onClick = { modelMenu = false; scope.launch { container.workspaces.save(ws.copy(defaultModelId = m.id)) } })
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Dokumen acuan (${docs.size})", Modifier.weight(1f))
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("+ Tambah") }
            }
            if (docs.isEmpty()) Text("Dokumen di sini jadi acuan AI di setiap chat proyek ini. Mendukung PDF, Word, Excel, PowerPoint, dan teks.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            docs.forEach { d ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Description, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val whole = DocIndex.isWhole(d); val parts = remember(d) { if (whole) 0 else DocIndex.chunks(d.name, d.text).size }
                        Text(if (whole) "Pendek, dikirim utuh" else "$parts bagian, dicari sesuai pertanyaan", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { scope.launch { if (d.path.isNotBlank()) File(d.path).delete(); container.workspaces.save(ws.copy(refDocsJson = RefDoc.encode(docs - d))) } }) { Icon(Icons.Outlined.Close, "Lepas dokumen", Modifier.size(18.dp)) }
                }
            }
            msg?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary) }
            if (docs.isNotEmpty()) {
                val total = remember(docs) { docs.sumOf { Tokens.estimate(it.text) } }
                CardBox { Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Token dokumen per pesan", fontSize = 14.sp); Text("Isi lengkapnya ${Cost.formatTokens(total.toLong())} token", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text("±${Cost.formatTokens(DocIndex.tokensPerMessage(docs).toLong())}", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                } }
                var q by remember { mutableStateOf("") }
                var hits by remember { mutableStateOf<List<DocChunk>>(emptyList()) }
                LaunchedEffect(q, docs) { delay(300); hits = if (q.isBlank()) emptyList() else withContext(Dispatchers.Default) { DocIndex.search(docs, q, 5) } }
                OutlinedTextField(q, { q = it }, label = { Text("Coba cari di dokumen") }, leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (q.isNotBlank() && hits.isEmpty()) Text("Belum ada bagian yang cocok.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                hits.forEach { h -> CardBox { Text(h.title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(highlighted(LocalSearch.snippet(h.text, q, 220), q), fontSize = 13.5.sp) } }
            }

            SectionLabel("Chat (${chats.size})")
            if (chats.isEmpty()) Text("Belum ada chat.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            chats.take(50).forEach { cv ->
                Column(Modifier.fillMaxWidth().clickable { onOpenChat(cv.id) }.padding(vertical = 7.dp)) {
                    Text((if (cv.pinned) "📌 " else "") + cv.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(WfTime.format(cv.updatedAt), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            val mine = notes.filter { it.workspaceId == id }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Catatan (${mine.size})", Modifier.weight(1f))
                TextButton(onClick = { scope.launch { val n = NoteEntity(container.notes.newId(), "Catatan Baru", "", workspaceId = id); container.notes.save(n); onOpenNote(n.id) } }) { Text("+ Baru") }
            }
            mine.forEach { n -> Text((if (n.pinnedToContext) "📌 " else "") + n.title, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { onOpenNote(n.id) }.padding(vertical = 7.dp)) }

            val mem = memories.filter { it.workspaceId == id }
            SectionLabel("Memori proyek (${mem.size})")
            if (mem.isEmpty()) Text("Fakta yang dicatat AI di chat proyek ini muncul di sini dan tidak bercampur dengan chat lain.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            mem.forEach { m ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${m.key.replace('_', ' ')}: ${m.value}", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { scope.launch { container.notes.deleteMemory(m.key, id) } }) { Icon(Icons.Outlined.Delete, "Hapus memori", Modifier.size(18.dp)) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
