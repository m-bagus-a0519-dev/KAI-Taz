package com.kaitaz.app.ui.notes

import com.kaitaz.app.ui.components.highlighted
import com.kaitaz.app.domain.LocalSearch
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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.kaitaz.app.data.db.NoteVersionEntity
import com.kaitaz.app.domain.TextDiff
import com.kaitaz.app.workflow.WfTime

@Composable
fun NotesListScreen(container: AppContainer, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val notes by container.notes.all.collectAsState(initial = emptyList())
    val memories by container.notes.memories.collectAsState(initial = emptyList())
    val workspaces by container.workspaces.all.collectAsState(initial = emptyList())
    val deleted by container.notes.lastDeleted.collectAsState()
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=Catatan, 1=Memori
    var query by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf<String?>(null) }
    var wsFilter by remember { mutableStateOf<String?>(null) }
    var newMemKey by remember { mutableStateOf("") }
    var newMemVal by remember { mutableStateOf("") }

    val tags = remember(notes) { notes.flatMap { splitTags(it.tags) }.distinct().sorted() }
    val shown = remember(notes, query, tag, wsFilter) {
        val base = notes.filter { n -> (tag == null || tag in splitTags(n.tags)) && (wsFilter == null || n.workspaceId == wsFilter) }
        if (query.isBlank()) base else { val by = base.associateBy { it.id }; LocalSearch.rank(query, base.map { LocalSearch.Doc(it.id, it.title + " " + it.tags, it.content) }, 50).mapNotNull { by[it.id] } }
    }
    LaunchedEffect(deleted) { if (deleted != null) { delay(10_000); container.notes.dismissDeleted() } }

    BackScaffold(
        "Catatan & Memori Lokal", onBack,
        floatingActionButton = {
            if (tab == 0) FloatingActionButton(onClick = { onEdit("new") }) { Icon(Icons.Outlined.Add, "Catatan baru") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Catatan (${notes.size})") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Memori (${memories.size})") })
            }
            deleted?.let { d ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("\"${d.title}\" dihapus", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { container.notes.undoDelete() } }) { Text("Urungkan") }
                    }
                }
            }
            if (tab == 0) {
                OutlinedTextField(query, { query = it }, placeholder = { Text("Cari judul, isi, atau tag") }, leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (tags.isNotEmpty() || workspaces.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    workspaces.filter { w -> notes.any { it.workspaceId == w.id } }.forEach { w -> FilterChip(selected = wsFilter == w.id, onClick = { wsFilter = if (wsFilter == w.id) null else w.id }, label = { Text(w.name, fontSize = 12.sp) }, leadingIcon = { Icon(Icons.Outlined.FolderSpecial, null, Modifier.size(14.dp)) }) }
                    tags.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text("#$t", fontSize = 12.sp) }) }
                }
                if (shown.isEmpty()) Text(if (notes.isEmpty()) "Belum ada catatan. Buat sendiri, atau minta AI menyimpannya dari chat." else "Tidak ada catatan yang cocok.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)) {
                    items(shown, key = { it.id }) { n ->
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onEdit(n.id) }) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(n.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(if (query.isBlank()) androidx.compose.ui.text.AnnotatedString(n.content.take(140).replace('\n', ' ')) else highlighted(LocalSearch.snippet(n.content, query, 150), query), fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val meta = listOfNotNull(workspaces.firstOrNull { it.id == n.workspaceId }?.name, splitTags(n.tags).takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" }, WfTime.format(n.updatedAt)).joinToString(" · ")
                                    Text(meta, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    Text("Tambah memori umum", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(newMemKey, { newMemKey = it }, label = { Text("Kunci (mis. nama_panggilan)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(newMemVal, { newMemVal = it }, label = { Text("Nilai") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Button(enabled = newMemKey.isNotBlank() && newMemVal.isNotBlank(), onClick = {
                        scope.launch { container.notes.saveMemory(newMemKey, newMemVal); newMemKey = ""; newMemVal = "" }
                    }) { Text("Simpan Memori") }
                }
                val core = memories.filter { it.core }; val rest = memories.filter { !it.core }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp)) {
                    if (core.isNotEmpty()) item { MemoryHeader("Selalu diingat", "Dikirim ke setiap chat.") }
                    items(core, key = { it.workspaceId + "/" + it.key }) { m -> MemoryRow(container, m, workspaces.firstOrNull { it.id == m.workspaceId }?.name) }
                    if (rest.isNotEmpty()) item { MemoryHeader("Diingat bila relevan", "AI memilih sekitar 10 fakta yang cocok dengan pertanyaanmu.") }
                    items(rest, key = { it.workspaceId + "/" + it.key }) { m -> MemoryRow(container, m, workspaces.firstOrNull { it.id == m.workspaceId }?.name) }
                }
            }
        }
    }
}

@Composable
private fun MemoryHeader(title: String, note: String) = Column(Modifier.padding(top = 6.dp)) { Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp); Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
private fun MemoryRow(container: AppContainer, m: com.kaitaz.app.data.db.MemoryEntity, project: String?) {
    val scope = rememberCoroutineScope(); var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.key.replace('_', ' '), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(m.value, fontSize = 14.5.sp)
                m.previous?.let { Text("Menggantikan “${it.take(60)}”", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (m.workspaceId.isNotEmpty()) Text("Hanya proyek ${project ?: "(dihapus)"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (m.previous != null) TextButton(onClick = { scope.launch { container.notes.restoreMemory(m) } }) { Text("Kembalikan", fontSize = 13.sp) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Opsi memori") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (m.core) "Ingat bila relevan saja" else "Selalu ingat") }, onClick = { menu = false; scope.launch { container.notes.setMemoryCore(m, !m.core) } })
                    DropdownMenuItem(text = { Text("Hapus") }, onClick = { menu = false; scope.launch { container.notes.deleteMemory(m.key, m.workspaceId) } })
                }
            }
        }
    }
}

private fun splitTags(raw: String): List<String> = raw.split(',', ' ', '\n').map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotEmpty() }.distinct()

/** Editor catatan: tersimpan otomatis, dengan riwayat perubahan (termasuk yang dibuat AI). */
@Composable
fun NoteEditScreen(container: AppContainer, id: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val noteId = remember(id) { if (id == "new") container.notes.newId() else id }
    var base by remember { mutableStateOf<NoteEntity?>(null) }
    var ready by remember { mutableStateOf(id == "new") }
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var wsId by remember { mutableStateOf<String?>(null) }
    var pinned by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var savedAt by remember { mutableStateOf<Long?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    val workspaces by container.workspaces.all.collectAsState(initial = emptyList())
    val versions by remember(noteId) { container.notes.observeVersions(noteId) }.collectAsState(initial = emptyList())

    fun load(n: NoteEntity) { base = n; title = n.title; content = n.content; tags = n.tags; wsId = n.workspaceId; pinned = n.pinnedToContext }
    LaunchedEffect(id) { if (id != "new") { container.notes.get(id)?.let { load(it) }; ready = true } }

    fun current() = (base ?: NoteEntity(noteId, "", "")).copy(title = title.trim().ifBlank { content.lineSequence().firstOrNull { it.isNotBlank() }?.trim('#', ' ', '*')?.take(60) ?: "Catatan Tanpa Judul" }, content = content, tags = splitTags(tags).joinToString(","), workspaceId = wsId, pinnedToContext = pinned)
    fun dirty(): Boolean { val b = base; return if (b == null) title.isNotBlank() || content.isNotBlank() else current().let { it.title != b.title || it.content != b.content || it.tags != b.tags || it.workspaceId != b.workspaceId || it.pinnedToContext != b.pinnedToContext } }
    var removed by remember { mutableStateOf(false) }
    suspend fun save() { if (!ready || removed || !dirty()) return; val n = current(); container.notes.save(n); base = n; savedAt = System.currentTimeMillis() }

    LaunchedEffect(title, content, listOf(tags, wsId, pinned)) { if (ready) { delay(800); withContext(NonCancellable) { save() } } }
    // Simpan di lingkup app supaya tidak ikut batal saat layar ditutup.
    fun leave() { if (ready && dirty()) { val n = current(); base = n; container.appScope.launch { container.notes.save(n) } }; onBack() }
    BackHandler { leave() }
    val latestLeave = rememberUpdatedState { if (ready && dirty()) { val n = current(); container.appScope.launch { container.notes.save(n) } }; Unit }
    DisposableEffect(Unit) { onDispose { if (!removed) latestLeave.value() } }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write("# $title\n\n$content".toByteArray()) } }
    }

    BackScaffold(
        if (id == "new") "Catatan Baru" else "Edit Catatan", { leave() },
        actions = {
            TextButton(onClick = { preview = !preview }) { Text(if (preview) "Edit" else "Pratinjau") }
            if (versions.isNotEmpty()) IconButton(onClick = { showHistory = true }) { Icon(Icons.Outlined.History, "Riwayat perubahan") }
            IconButton(onClick = { exporter.launch("${title.ifBlank { "catatan" }}.md") }) { Icon(Icons.Outlined.Download, "Ekspor .md") }
            if (base != null) IconButton(onClick = { removed = true; scope.launch { withContext(NonCancellable) { container.notes.delete(noteId) }; onBack() } }) { Icon(Icons.Outlined.Delete, "Hapus") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (savedAt != null) "Tersimpan otomatis" else "Perubahan disimpan otomatis", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(title, { title = it }, label = { Text("Judul") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (preview) {
                CardBox { MarkdownText(content.ifBlank { "*Catatan masih kosong.*" }) }
            } else {
                OutlinedTextField(
                    content, { content = it }, label = { Text("Isi Markdown") }, minLines = 12, maxLines = Int.MAX_VALUE,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(tags, { tags = it }, label = { Text("Tag (pisahkan dengan koma)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (workspaces.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = wsId == null, onClick = { wsId = null }, label = { Text("Umum", fontSize = 12.sp) })
                workspaces.forEach { w -> FilterChip(selected = wsId == w.id, onClick = { wsId = w.id }, label = { Text(w.name, fontSize = 12.sp) }) }
            }
            Row(Modifier.fillMaxWidth().clickable { pinned = !pinned }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(pinned, { pinned = it })
                Column {
                    Text("Sematkan ke konteks AI", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(if (wsId == null) "Isinya dibaca AI di semua chat umum (menambah token)." else "Isinya dibaca AI di semua chat proyek ini.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    if (showHistory) HistoryDialog(versions, content, onClose = { showHistory = false }) { v ->
        showHistory = false; scope.launch { save(); container.notes.restoreVersion(v); container.notes.get(noteId)?.let { load(it) } }
    }
}

@Composable
private fun HistoryDialog(versions: List<NoteVersionEntity>, current: String, onClose: () -> Unit, onRestore: (NoteVersionEntity) -> Unit) {
    var sel by remember { mutableStateOf(versions.first()) }
    val add = MaterialTheme.colorScheme.primary; val del = MaterialTheme.colorScheme.error
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Riwayat perubahan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    versions.forEach { v -> FilterChip(selected = sel.id == v.id, onClick = { sel = v }, label = { Text("${WfTime.format(v.createdAt)} · sebelum diubah ${when (v.source) { "ai" -> "AI"; "restore" -> "pemulihan"; else -> "kamu" }}", fontSize = 11.5.sp) }) }
                }
                Text("Dicoret = ada di versi lama, + = baru ditambahkan sesudahnya", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val diff = remember(sel, current) { TextDiff.lines(sel.content, current) }
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(buildAnnotatedString {
                        diff.forEachIndexed { i, (op, line) ->
                            if (i > 0) append("\n")
                            when (op) { '+' -> withStyle(SpanStyle(color = add)) { append("+ $line") }; '-' -> withStyle(SpanStyle(color = del, textDecoration = TextDecoration.LineThrough)) { append(line.ifEmpty { " " }) }; else -> append(line) }
                        }
                    }, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onRestore(sel) }) { Text("Kembalikan versi ini") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Tutup") } }
    )
}
