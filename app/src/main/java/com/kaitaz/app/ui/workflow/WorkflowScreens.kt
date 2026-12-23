package com.kaitaz.app.ui.workflow

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.NoteEntity
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.ui.components.*
import com.kaitaz.app.workflow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private fun statusIcon(s: String) = when (s) { "done" -> "✅"; "failed" -> "❌"; "cancelled" -> "⏹"; "waiting" -> "✋"; "running" -> "⏳"; "skipped" -> "⤼"; else -> "○" }

// ---------------- 1. WORKFLOW HUB (3 TAB: Alur Saya | Dijadwalkan | Riwayat) ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowHubScreen(
    container: AppContainer,
    initialTab: Int = 0,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onRun: (String, String) -> Unit
) {
    val list by container.workflows.workflows.collectAsState()
    val runs by container.workflows.runs.collectAsState()
    val active by container.wfRunner.active.collectAsState()
    val settings by container.settings.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(initialTab) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var showAiDialog by remember { mutableStateOf(false) }

    BackScaffold(
        if (tab == 1) "Alur Dijadwalkan" else "Alur Kerja", onBack,
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreateSheet = true }) { Icon(Icons.Outlined.Add, "Buat Alur") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Alur Saya (${list.size})") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Dijadwalkan (${list.count { it.schedule.enabled }})") })
                FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("Riwayat (${runs.size})") })
            }

            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (tab) {
                    0 -> {
                        list.forEach { wf ->
                            val running = active.values.firstOrNull { it.workflowId == wf.id }
                            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onEdit(wf.id) }) {
                                Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(wf.name, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                                        if (wf.description.isNotBlank()) Text(wf.description, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("${wf.nodes.size} langkah", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            if (wf.schedule.enabled) Text("🕒 ${wf.schedule.time}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
                                            if (wf.exposeAsTool) Text("⚡ Alat AI", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.secondary)
                                            if (running != null) Text("⏳ Berjalan", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.tertiary)
                                        }
                                    }
                                    FilledTonalIconButton(onClick = { onRun(wf.id, running?.id ?: "new") }) {
                                        Icon(Icons.Outlined.PlayArrow, "Jalankan")
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        val exact = remember { container.wfScheduler.canExact() }
                        val battery = remember { container.wfScheduler.batteryUnrestricted() }
                        val monthCost = remember(runs) { container.workflows.scheduledCostThisMonth() }
                        CardBox {
                            Text("Kesehatan Jadwal Bulan Ini", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Biaya: ${Cost.format(monthCost)} / ${Cost.format(settings.scheduleMonthlyBudgetRp)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!exact || !battery) {
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!exact) OutlinedButton(onClick = { container.wfScheduler.exactAlarmSettingsIntent()?.let { runCatching { context.startActivity(it) } } }) { Text("Izinkan Alarm", fontSize = 12.sp) }
                                    if (!battery) OutlinedButton(onClick = { try { context.startActivity(container.wfScheduler.batterySettingsIntent()) } catch (_: ActivityNotFoundException) {} }) { Text("Bebas Baterai", fontSize = 12.sp) }
                                }
                            }
                        }
                        val scheduled = list.filter { it.schedule.enabled }
                        if (scheduled.isEmpty()) Text("Belum ada alur terjadwal. Buka alur lalu nyalakan di tab Jadwal.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        list.forEach { wf ->
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onEdit(wf.id) }) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(wf.name, fontWeight = FontWeight.Medium, fontSize = 14.5.sp)
                                        Text(if (wf.schedule.enabled) WfTime.describe(wf.schedule) else "Jadwal mati", fontSize = 12.sp, color = if (wf.schedule.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(checked = wf.schedule.enabled, onCheckedChange = { on ->
                                        val updated = wf.copy(schedule = wf.schedule.copy(enabled = on))
                                        container.workflows.save(updated); runCatching { container.wfScheduler.reschedule(updated) }
                                    })
                                }
                            }
                        }
                    }
                    else -> {
                        if (runs.isEmpty()) Text("Belum ada riwayat eksekusi alur kerja.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        runs.forEach { r ->
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().clickable { onRun(r.workflowId, r.id) }) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(statusIcon(r.status), fontSize = 16.sp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(r.workflowName, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                        Text("${WfTime.format(r.startedAt)} · ${r.trigger} · ${WorkflowRunner.statusLabel(r.status)} · ${Cost.format(r.cost)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(72.dp))
            }
        }
    }

    if (showCreateSheet) {
        ModalBottomSheet(onDismissRequest = { showCreateSheet = false }) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Buat Alur Kerja Baru", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Button(onClick = { showCreateSheet = false; showAiDialog = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Buatkan dengan AI (Direkomendasikan)") }
                OutlinedButton(onClick = { showCreateSheet = false; showTemplates = true }, modifier = Modifier.fillMaxWidth()) { Text("Mulai dari Contoh Siap Pakai") }
                OutlinedButton(onClick = { showCreateSheet = false; onEdit("new") }, modifier = Modifier.fillMaxWidth()) { Text("Buat dari Kosong") }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showTemplates) AlertDialog(
        onDismissRequest = { showTemplates = false },
        title = { Text("Pilih Contoh Alur") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WfTemplates.all.forEachIndexed { idx, t ->
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().clickable { showTemplates = false; onEdit("tpl-$idx") }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(t.label, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text(t.note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showTemplates = false }) { Text("Tutup") } }
    )

    if (showAiDialog) {
        var req by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!busy) showAiDialog = false },
            title = { Text("Buatkan Alur dengan AI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(req, { req = it }, minLines = 3, placeholder = { Text("Mis. tiap pagi cari berita teknologi AI, ringkas 5 poin, lalu simpan ke Catatan Lokal") }, modifier = Modifier.fillMaxWidth())
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            },
            confirmButton = {
                TextButton(enabled = req.isNotBlank() && !busy, onClick = {
                    busy = true; err = null
                    scope.launch {
                        try {
                            val (wf, _) = container.engine.draftWorkflowChecked(req.trim(), container.tools.enabledTools().map { it.name }.toSet())
                            container.workflows.save(wf); showAiDialog = false; onEdit(wf.id)
                        } catch (e: Exception) { err = e.message } finally { busy = false }
                    }
                }) { Text("Buat") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { showAiDialog = false }) { Text("Batal") } }
        )
    }
}

// ---------------- 2. WORKFLOW STUDIO EDITOR (3 SUB-TAB + CHIPS + DRY-RUN + UNDO) ----------------

@Composable
fun WorkflowEditScreen(container: AppContainer, id: String, onBack: () -> Unit, onRun: (String) -> Unit) {
    val store = container.workflows
    val initial = remember(id) {
        when {
            id == "new" -> Workflow(store.newId(), "Alur Baru", inputs = listOf(WfInput("topik", "Topik")), nodes = listOf(WfNode("hasil", "output", "Keluaran", JsonObject(mapOf("template" to JsonPrimitive("Hasil untuk: {{topik}}"))))))
            id.startsWith("tpl-") -> WfTemplates.all.getOrNull(id.removePrefix("tpl-").toIntOrNull() ?: -1)?.wf?.copy(id = store.newId()) ?: Workflow(store.newId(), "Alur Baru")
            else -> store.get(id) ?: Workflow(store.newId(), "Alur Baru")
        }
    }
    var name by remember { mutableStateOf(initial.name) }
    var desc by remember { mutableStateOf(initial.description) }
    var budget by remember { mutableStateOf(initial.budget.toString()) }
    var parallel by remember { mutableIntStateOf(initial.maxParallel) }
    var schedule by remember { mutableStateOf(initial.schedule) }
    var exposeAsTool by remember { mutableStateOf(initial.exposeAsTool) }
    var toolName by remember { mutableStateOf(initial.toolName) }
    var toolDesc by remember { mutableStateOf(initial.toolDescription) }
    var toolConfirm by remember { mutableStateOf(initial.toolConfirm) }
    val inputs = remember { mutableStateListOf<WfInput>().apply { addAll(initial.inputs) } }
    val nodes = remember { mutableStateListOf<WfNode>().apply { addAll(initial.nodes) } }

    var subTab by remember { mutableIntStateOf(0) } // 0=Langkah, 1=Masukan & Aturan, 2=Jadwal
    var showDiagram by remember { mutableStateOf(false) }
    var editingNodeIdx by remember { mutableStateOf<Int?>(null) }
    var addNodeMenu by remember { mutableStateOf(false) }
    var newNodeType by remember { mutableStateOf("ai") }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun buildWf() = initial.copy(
        name = name.trim(), description = desc.trim(), budget = budget.toLongOrNull() ?: 2000, maxParallel = parallel,
        schedule = schedule, inputs = inputs.toList(), nodes = nodes.toList(),
        exposeAsTool = exposeAsTool, toolName = toolName.trim(), toolDescription = toolDesc.trim(), toolConfirm = toolConfirm
    )

    val toolNames = remember { container.tools.enabledTools().map { it.name } }
    val wfNow = buildWf()
    val levels = remember(nodes.toList()) { WfGraph.levels(wfNow) }

    fun load(w: Workflow) {
        name = w.name; desc = w.description; inputs.clear(); inputs.addAll(w.inputs); nodes.clear(); nodes.addAll(w.nodes)
        budget = w.budget.toString(); parallel = w.maxParallel; schedule = w.schedule; exposeAsTool = w.exposeAsTool; toolName = w.toolName; toolDesc = w.toolDescription; toolConfirm = w.toolConfirm
    }
    var showChange by remember { mutableStateOf(false) }

    fun save(): Boolean {
        val w = buildWf()
        val errs = WfGraph.validate(w, toolNames.toSet())
        errors = errs
        if (errs.isNotEmpty()) return false
        store.save(w); runCatching { container.wfScheduler.reschedule(w) }
        return true
    }

    val original = remember { mutableStateOf(initial.copy(updatedAt = 0)) }
    var askLeave by remember { mutableStateOf(false) }
    fun leave() { if (buildWf().copy(updatedAt = 0) != original.value && (id != "new" || nodes.size > 1)) askLeave = true else onBack() }
    BackHandler { leave() }
    if (askLeave) AlertDialog(
        onDismissRequest = { askLeave = false }, title = { Text("Simpan perubahan?") },
        confirmButton = { TextButton(onClick = { askLeave = false; if (save()) onBack() }) { Text("Simpan") } },
        dismissButton = { Row { TextButton(onClick = onBack) { Text("Buang") }; TextButton(onClick = { askLeave = false }) { Text("Batal") } } }
    )

    BackScaffold(
        "Workflow Studio", { leave() },
        actions = {
            if (store.hasSnapshot(initial.id)) {
                IconButton(onClick = {
                    store.undoSnapshot(initial.id)?.let { prev ->
                        load(prev)
                        runCatching { container.wfScheduler.reschedule(prev) }
                        notice = "Versi sebelumnya dipulihkan (Undo)."
                    }
                }) { Icon(Icons.Outlined.Undo, "Undo versi") }
            }
            TextButton(onClick = { if (save()) onBack() }) { Text("Simpan", fontWeight = FontWeight.SemiBold) }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                FilterChip(selected = subTab == 0, onClick = { subTab = 0 }, label = { Text("Langkah") })
                FilterChip(selected = subTab == 1, onClick = { subTab = 1 }, label = { Text("Masukan & Aturan") })
                FilterChip(selected = subTab == 2, onClick = { subTab = 2 }, label = { Text("Jadwal") })
            }
            if (errors.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Column(Modifier.padding(10.dp)) { errors.forEach { Text("• $it", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onErrorContainer) } }
            }
            notice?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary) }

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (subTab) {
                    0 -> {
                        OutlinedTextField(name, { name = it }, label = { Text("Nama Alur") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = { if (save()) { original.value = buildWf().copy(updatedAt = 0); onRun(initial.id) } }) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Jalankan") }
                            OutlinedButton(onClick = { showChange = true }) { Text("Ubah dengan AI") }
                            OutlinedButton(onClick = { showDiagram = !showDiagram }) { Text(if (showDiagram) "Daftar" else "Diagram") }
                            Box {
                                OutlinedButton(onClick = { addNodeMenu = true }) { Text("+ Langkah") }
                                DropdownMenu(expanded = addNodeMenu, onDismissRequest = { addNodeMenu = false }) {
                                    WfNodeTypes.all.forEach { t ->
                                        DropdownMenuItem(text = { Text(WfNodeTypes.label(t)) }, onClick = { addNodeMenu = false; newNodeType = t; editingNodeIdx = -1 })
                                    }
                                }
                            }
                        }
                        if (showDiagram) {
                            DiagramWebBlock("mermaid", WfGraph.mermaid(wfNow))
                        } else {
                            val byLv = levels.orEmpty(); val inLoop = nodes.filter { it.type == "loop" }.flatMap { l -> WfGraph.bodiesOf(l).map { it to l.title.ifBlank { l.id } } }.toMap()
                            nodes.forEachIndexed { idx, n ->
                                val lv = byLv[n.id]
                                val isParallel = lv != null && byLv.values.count { it == lv } > 1
                                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, if (isParallel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { editingNodeIdx = idx }) {
                                    Column(Modifier.padding(12.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(WfNodeTypes.label(n.type), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                            if (isParallel) Text(" · ∥ paralel", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.secondary)
                                            Spacer(Modifier.weight(1f))
                                            Text("{{${n.id}}}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text(n.title.ifBlank { n.id }, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                        inLoop[n.id]?.let { Text("Diulang untuk tiap item oleh $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                        if (n.type == "loop") Text(WfGraph.bodiesOf(n).size.let { "$it langkah per item" } + n.i("concurrency", 1).let { if (it > 1) ", $it item sekaligus" else "" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (n.type == "agent") Text(n.list("tools").size.let { if (it == 0) "Tanpa alat" else "$it alat" } + n.i("budget", 0).let { if (it > 0) ", maks ${Cost.format(it.toLong())}" else "" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        OutlinedTextField(desc, { desc = it }, label = { Text("Deskripsi Alur") }, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionLabel("Masukan (Teks / File / Gambar)", Modifier.weight(1f))
                            TextButton(onClick = { inputs.add(WfInput(generateSequence(1) { it + 1 }.map { "masukan_$it" }.first { c -> inputs.none { it.name == c } }, "Masukan baru")) }) { Text("+ Tambah") }
                        }
                        inputs.forEachIndexed { i, inp ->
                            CardBox {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    var draft by remember(inp.name) { mutableStateOf(inp.name) }
                                    OutlinedTextField(draft, { v ->
                                        draft = v; val s = WfGraph.slug(v)
                                        if (v.isNotBlank() && inputs.none { it.name == s } && nodes.none { it.id == s }) { val old = inp.name; inputs[i] = inp.copy(name = s); val r = WfGraph.rename(nodes.toList(), old, s); nodes.clear(); nodes.addAll(r) }
                                    }, label = { Text("Nama, dipanggil {{${inp.name}}}") }, singleLine = true, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { inputs.removeAt(i) }, Modifier.size(30.dp)) { Icon(Icons.Outlined.Delete, "Hapus", Modifier.size(16.dp)) }
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf("text", "longtext", "number", "file", "image").forEach { t ->
                                        FilterChip(selected = inp.type == t, onClick = { inputs[i] = inp.copy(type = t) }, label = { Text(when (t) { "text" -> "teks"; "longtext" -> "teks panjang"; "number" -> "angka"; "image" -> "gambar"; else -> t }, fontSize = 11.sp) })
                                    }
                                }
                                OutlinedTextField(inp.label, { inputs[i] = inp.copy(label = it) }, label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                if (inp.type != "file" && inp.type != "image") OutlinedTextField(inp.default, { inputs[i] = inp.copy(default = it) }, label = { Text("Isian bawaan") }, modifier = Modifier.fillMaxWidth())
                                CheckRow("Wajib diisi", inp.required) { inputs[i] = inp.copy(required = it) }
                            }
                        }
                        SectionLabel("Integrasi Chat (Opt-in)")
                        CardBox {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Daftarkan sebagai Alat AI", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                    Text("Aktifkan juga sakelar global di Pengaturan › Agen & Alat.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(exposeAsTool, { exposeAsTool = it })
                            }
                            if (exposeAsTool) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(toolName, { toolName = it }, label = { Text("Nama Alat (snake_case)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(toolDesc, { toolDesc = it }, label = { Text("Kapan AI memakai alur ini?") }, modifier = Modifier.fillMaxWidth())
                                Row(Modifier.clickable { toolConfirm = !toolConfirm }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(toolConfirm, { toolConfirm = it }); Text("Tanya izin dulu sebelum dijalankan AI", fontSize = 13.sp)
                                }
                            }
                        }
                        SectionLabel("Batas Biaya & Paralel")
                        CardBox {
                            OutlinedTextField(budget, { budget = it.filter(Char::isDigit) }, label = { Text("Batas biaya per jalan (Rp)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            Text("Maks cabang paralel: $parallel", fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { (1..6).forEach { v -> FilterChip(selected = parallel == v, onClick = { parallel = v }, label = { Text("$v") }) } }
                        }
                    }
                    else -> {
                        CardBox { ScheduleEditor(container, inputs.toList(), schedule) { schedule = it } }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    if (showChange) ChangeWithAiDialog(container, wfNow, toolNames.toSet(), onClose = { showChange = false }) { w -> load(w); errors = emptyList(); showChange = false; notice = "Perubahan diterapkan. Ketuk Simpan untuk menyimpannya." }

    editingNodeIdx?.let { idx ->
        val existingNode = if (idx >= 0) nodes.getOrNull(idx) else null
        NodeEditorDialog(
            container = container, wf = wfNow,
            node = existingNode ?: WfNode(generateSequence(1) { it + 1 }.map { if (it == 1) newNodeType else "${newNodeType}_$it" }.first { c -> nodes.none { it.id == c } && inputs.none { it.name == c } }, newNodeType, WfNodeTypes.label(newNodeType)),
            isNew = existingNode == null,
            toolNames = toolNames,
            onDismiss = { editingNodeIdx = null },
            onDelete = { if (idx >= 0) nodes.removeAt(idx); editingNodeIdx = null },
            onSave = { updated ->
                if (idx >= 0) { val old = nodes[idx].id; nodes[idx] = updated.copy(id = old); val renamed = WfGraph.rename(nodes.toList(), old, updated.id); nodes.clear(); nodes.addAll(renamed) } else nodes.add(updated)
                editingNodeIdx = null
            }
        )
    }
}

// ---------------- 3. WORKFLOW RUN SCREEN (3 FASE + STICKY ACTION BAR) ----------------

@Composable
fun WorkflowRunScreen(container: AppContainer, wfId: String, runIdArg: String, onBack: () -> Unit, onOpenChat: (String) -> Unit) {
    val wf = remember(wfId) { container.workflows.get(wfId) }
    var runId by remember { mutableStateOf(runIdArg.takeIf { it != "new" }) }
    val active by container.wfRunner.active.collectAsState()
    val saved by container.workflows.runs.collectAsState()
    val run = runId?.let { id -> active[id] ?: saved.firstOrNull { it.id == id } }
    val scope = rememberCoroutineScope()

    val values = remember { mutableStateOf(wf?.inputs?.associate { it.name to it.default }.orEmpty()) }
    val fileLabels = remember { mutableStateOf(emptyMap<String, String>()) }
    var pickFor by remember { mutableStateOf<WfInput?>(null) }
    var askText by remember(run?.ask?.nodeId) { mutableStateOf(run?.ask?.message.orEmpty()) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val t = pickFor; pickFor = null
        if (uri != null && t != null) scope.launch {
            runCatching {
                val att = container.files.extract(uri)
                values.value = values.value + (t.name to if (att.kind == "image") "img_file://${att.localPath}" else att.text.orEmpty())
                fileLabels.value = fileLabels.value + (t.name to att.fileName)
            }.onFailure { statusMsg = it.message }
        }
    }

    // Kiriman dari app lain langsung mengisi masukan yang cocok.
    LaunchedEffect(Unit) {
        val (id, p) = container.shareToFlow.value ?: return@LaunchedEffect
        if (id != wfId || wf == null) return@LaunchedEffect
        container.shareToFlow.value = null
        val uri = p.uris.firstOrNull()
        if (uri == null) WfGraph.shareInput(wf, false, false)?.let { t -> values.value = values.value + (t.name to p.raw.orEmpty()) }
        else runCatching {
            val att = container.files.extract(uri); val t = WfGraph.shareInput(wf, true, att.kind == "image") ?: error("Alur ini tidak menerima file")
            values.value = values.value + (t.name to if (att.kind == "image") "img_file://${att.localPath}" else att.text.orEmpty()); fileLabels.value = fileLabels.value + (t.name to att.fileName)
        }.onFailure { statusMsg = it.message }
    }

    val context = LocalContext.current
    BackScaffold(wf?.name ?: run?.workflowName ?: "Jalankan Alur", onBack, actions = {
        if (wf != null) IconButton(onClick = { if (!FlowShortcut.pin(context, wf)) statusMsg = "Layar utama HP ini tidak mendukung pintasan." }) { Icon(Icons.Outlined.AddToHomeScreen, "Pasang di layar utama") }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (run == null) {
                if (wf == null) { Text("Alur tidak ditemukan."); return@Column }
                if (wf.description.isNotBlank()) Text(wf.description, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                wf.inputs.forEach { inp ->
                    if (inp.type == "file" || inp.type == "image") {
                        CardBox {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(inp.label.ifBlank { inp.name }, fontWeight = FontWeight.Medium)
                                    Text(fileLabels.value[inp.name] ?: "Belum dipilih", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(onClick = { pickFor = inp; picker.launch(if (inp.type == "image") arrayOf("image/*") else arrayOf("*/*")) }) { Text("Pilih") }
                            }
                        }
                    } else {
                        OutlinedTextField(values.value[inp.name].orEmpty(), { values.value = values.value + (inp.name to it) }, label = { Text(inp.label.ifBlank { inp.name }) }, minLines = if (inp.type == "longtext") 4 else 1, modifier = Modifier.fillMaxWidth())
                    }
                }
                val missing = wf.inputs.filter { it.required && values.value[it.name].isNullOrBlank() && it.default.isBlank() }
                if (missing.isNotEmpty()) Text("Isi dulu: ${missing.joinToString { it.label.ifBlank { it.name } }}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                statusMsg?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error) }
                Button(enabled = missing.isEmpty(), onClick = { statusMsg = null; runId = container.wfRunner.start(wf, values.value) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Jalankan Alur (Maks ${Cost.format(wf.budget)})")
                }
            } else {
                CardBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!run.finished) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(statusIcon(run.status), fontSize = 18.sp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(WorkflowRunner.statusLabel(run.status).replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.Bold)
                            Text("Biaya: ${Cost.format(run.cost)} · ${run.trigger}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!run.finished) TextButton(onClick = { container.wfRunner.cancel(run.id) }) { Text("Stop") }
                    }
                }
                run.ask?.let { a ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Menunggu Konfirmasi Anda (${a.nodeId})", fontWeight = FontWeight.Bold)
                            OutlinedTextField(askText, { askText = it }, minLines = 4, modifier = Modifier.fillMaxWidth())
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { container.wfRunner.answer(run.id, "cancel", null) }) { Text("Batalkan") }
                                Button(onClick = { container.wfRunner.answer(run.id, "continue", askText) }) { Text("Lanjutkan") }
                            }
                        }
                    }
                }
                val inner = remember(wf) { wf?.let { WfGraph.loopBodies(it) }.orEmpty() }
                run.order.filter { it !in inner }.forEach { nid ->
                    val nr = run.nodes[nid] ?: return@forEach
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                        var open by remember(nid) { mutableStateOf(false) }
                        Column(Modifier.clickable(enabled = nr.output.isNotBlank()) { open = !open }.padding(10.dp)) {
                            Text("${statusIcon(nr.status)} ${run.titles[nid] ?: nid}" + (if (nr.ms > 0) " · ${"%.1f".format(nr.ms / 1000.0)} dtk" else "") + (nr.progress?.let { " · $it" } ?: ""), fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                            if (nr.output.isNotBlank()) Text(if (open) nr.output.take(6000) else nr.output.take(120).replace('\n', ' '), fontSize = 12.sp, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            nr.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                            nr.items.forEach { x ->
                                var openItem by remember { mutableStateOf(false) }
                                Column(Modifier.fillMaxWidth().clickable(enabled = x.output.isNotBlank()) { openItem = !openItem }.padding(start = 10.dp, top = 6.dp, bottom = 2.dp)) {
                                    Text("${statusIcon(x.status)} ${x.item.replace('\n', ' ').take(70)}" + if (x.note.isNotBlank()) " · ${x.note}" else "", fontSize = 13.sp)
                                    x.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                                    if (openItem) Text(x.output.take(4000), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                run.error?.takeIf { run.finished }?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                run.result?.takeIf { run.finished }?.let { res ->
                    SectionLabel("Hasil Akhir")
                    CardBox { MarkdownText(res) }
                }
                if (run.finished) {
                    statusMsg?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 12.5.sp) }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { val cid = container.wfRunner.sendToChat(run); onOpenChat(cid) } }) { Text("Buka di Chat") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                container.notes.save(NoteEntity(container.notes.newId(), "${run.workflowName} - Hasil", run.result.orEmpty(), pinnedToContext = false))
                                statusMsg = "Disimpan ke Catatan Lokal!"
                            }
                        }) { Text("Simpan Catatan") }
                        if ((run.status != "done" || run.failedItems > 0) && wf != null) OutlinedButton(onClick = { runId = container.wfRunner.start(wf, run.inputs, resumeFrom = run) }) { Text(if (run.failedItems > 0) "Ulangi ${run.failedItems} yang gagal" else "Ulangi yang gagal") }
                    }
                }
            }
        }
    }
}
