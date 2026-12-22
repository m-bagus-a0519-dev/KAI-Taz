package com.kaitaz.app.ui.workflow

import android.content.ActivityNotFoundException
import android.net.Uri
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
                        val monthCost = remember(runs) { container.workflows.scheduledCostSince(WfScheduler.monthStart()) }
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
                            val tools = container.tools.enabledTools().joinToString { it.name }
                            val raw = container.engine.draftWorkflow(req.trim(), null, tools)
                            val obj = WorkflowRunner.extractJson(raw)?.let { WfJson.parseOrNull(it) as? JsonObject }
                            val wf = obj?.let { WfJson.decode(it) { container.workflows.newId() } }
                            if (wf == null || wf.nodes.isEmpty()) err = "Format AI belum valid. Coba perjelas permintaan."
                            else { container.workflows.save(wf); showAiDialog = false; onEdit(wf.id) }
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

    fun save(): Boolean {
        val w = buildWf()
        val errs = WfGraph.validate(w, toolNames.toSet())
        errors = errs
        if (errs.isNotEmpty()) return false
        store.save(w); runCatching { container.wfScheduler.reschedule(w) }
        return true
    }

    BackScaffold(
        "Workflow Studio", onBack,
        actions = {
            if (store.hasSnapshot(initial.id)) {
                IconButton(onClick = {
                    store.undoSnapshot(initial.id)?.let { prev ->
                        name = prev.name; desc = prev.description; inputs.clear(); inputs.addAll(prev.inputs); nodes.clear(); nodes.addAll(prev.nodes)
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
                            Button(onClick = { if (save()) onRun(initial.id) }) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Jalankan") }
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
                            val byLv = levels.orEmpty()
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
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        OutlinedTextField(desc, { desc = it }, label = { Text("Deskripsi Alur") }, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionLabel("Masukan (Teks / File / Gambar)", Modifier.weight(1f))
                            TextButton(onClick = { inputs.add(WfInput("input_${inputs.size + 1}", "Masukan baru")) }) { Text("+ Tambah") }
                        }
                        inputs.forEachIndexed { i, inp ->
                            CardBox {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("{{${inp.name}}} · ${inp.type}", fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { inputs.removeAt(i) }, Modifier.size(30.dp)) { Icon(Icons.Outlined.Delete, "Hapus", Modifier.size(16.dp)) }
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf("text", "longtext", "number", "file", "image").forEach { t ->
                                        FilterChip(selected = inp.type == t, onClick = { inputs[i] = inp.copy(type = t) }, label = { Text(t, fontSize = 11.sp) })
                                    }
                                }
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
                        CardBox {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Jalankan Otomatis Sesuai Jadwal", fontWeight = FontWeight.Medium)
                                    Text(if (schedule.enabled) WfTime.describe(schedule) else "Mati", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(schedule.enabled, { schedule = schedule.copy(enabled = it) })
                            }
                            if (schedule.enabled) {
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("daily" to "Harian", "weekly" to "Mingguan", "interval" to "Tiap N Jam").forEach { (k, l) ->
                                        FilterChip(selected = schedule.kind == k, onClick = { schedule = schedule.copy(kind = k) }, label = { Text(l) })
                                    }
                                }
                                OutlinedTextField(schedule.time, { schedule = schedule.copy(time = it.take(5)) }, label = { Text("Jam (HH:MM WIB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Row(Modifier.clickable { schedule = schedule.copy(toNote = !schedule.toNote) }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(schedule.toNote, { schedule = schedule.copy(toNote = it) }); Text("Simpan hasil ke Catatan Lokal")
                                }
                                Row(Modifier.clickable { schedule = schedule.copy(notify = !schedule.notify) }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(schedule.notify, { schedule = schedule.copy(notify = it) }); Text("Kirim notifikasi hasil")
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    editingNodeIdx?.let { idx ->
        val existingNode = if (idx >= 0) nodes.getOrNull(idx) else null
        NodeEditorDialog(
            container = container, wf = wfNow,
            node = existingNode ?: WfNode("${newNodeType}_${nodes.size + 1}", newNodeType, WfNodeTypes.label(newNodeType)),
            toolNames = toolNames,
            onDismiss = { editingNodeIdx = null },
            onDelete = { if (idx >= 0) nodes.removeAt(idx); editingNodeIdx = null },
            onSave = { updated -> if (idx >= 0) nodes[idx] = updated else nodes.add(updated); editingNodeIdx = null }
        )
    }
}

@Composable
private fun NodeEditorDialog(
    container: AppContainer, wf: Workflow, node: WfNode, toolNames: List<String>,
    onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (WfNode) -> Unit
) {
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf(node.id) }
    var title by remember { mutableStateOf(node.title) }
    var primaryField by remember {
        mutableStateOf(when (node.type) {
            "ai" -> node.s("prompt"); "tool" -> node.s("args").ifBlank { "{}" }; "code" -> node.s("code")
            "if" -> node.s("condition"); "ask" -> node.s("message"); "note" -> node.s("content")
            "http" -> node.s("url"); "delay" -> node.i("seconds", 2).toString(); else -> node.s("template")
        })
    }
    var selectedTool by remember { mutableStateOf(node.s("tool").ifBlank { toolNames.firstOrNull().orEmpty() }) }
    var dryResult by remember { mutableStateOf<String?>(null) }
    var dryBusy by remember { mutableStateOf(false) }

    val availableVars = remember(wf) {
        wf.inputs.map { it.name } + wf.nodes.map { it.id }.filter { it != node.id } + listOf("hari_ini", "tanggal", "waktu")
    }

    fun buildNode(): WfNode {
        val map = node.config.toMutableMap()
        when (node.type) {
            "ai" -> map["prompt"] = JsonPrimitive(primaryField)
            "tool" -> { map["tool"] = JsonPrimitive(selectedTool); map["args"] = JsonPrimitive(primaryField) }
            "code" -> map["code"] = JsonPrimitive(primaryField)
            "if" -> map["condition"] = JsonPrimitive(primaryField)
            "ask" -> map["message"] = JsonPrimitive(primaryField)
            "note" -> map["content"] = JsonPrimitive(primaryField)
            "http" -> map["url"] = JsonPrimitive(primaryField)
            "delay" -> map["seconds"] = JsonPrimitive(primaryField.toIntOrNull() ?: 2)
            else -> map["template"] = JsonPrimitive(primaryField)
        }
        return node.copy(id = WfGraph.slug(id), title = title.trim(), config = JsonObject(map))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Langkah: ${WfNodeTypes.label(node.type)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(id, { id = it }, label = { Text("ID") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(title, { title = it }, label = { Text("Judul") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                if (node.type == "tool") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        toolNames.forEach { t -> FilterChip(selected = selectedTool == t, onClick = { selectedTool = t }, label = { Text(t, fontSize = 11.5.sp) }) }
                    }
                }
                // Pemilih Variabel Instan (+ {{...}})
                Text("Sisip variabel cepat:", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    availableVars.forEach { v ->
                        SuggestionChip(onClick = { primaryField += "{{$v}}" }, label = { Text("+$v", fontSize = 11.sp, fontFamily = FontFamily.Monospace) })
                    }
                }
                OutlinedTextField(primaryField, { primaryField = it }, label = { Text("Isi / Prompt / Kode") }, minLines = 4, modifier = Modifier.fillMaxWidth())
                // Tombol Tes Langkah (Dry-Run)
                OutlinedButton(enabled = !dryBusy, onClick = {
                    dryBusy = true; dryResult = null
                    scope.launch {
                        dryResult = runCatching { container.wfRunner.testNode(wf, buildNode(), wf.inputs.associate { it.name to it.default.ifBlank { "contoh" } }) }.getOrElse { "Error: ${it.message}" }
                        dryBusy = false
                    }
                }) { Text(if (dryBusy) "Menguji…" else "▷ Tes Langkah (Dry-Run)") }
                dryResult?.let { Text(it.take(400), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(buildNode()) }) { Text("Simpan") } },
        dismissButton = { Row { TextButton(onClick = onDelete) { Text("Hapus", color = MaterialTheme.colorScheme.error) }; TextButton(onClick = onDismiss) { Text("Batal") } } }
    )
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
            }
        }
    }

    BackScaffold(wf?.name ?: run?.workflowName ?: "Jalankan Alur", onBack) { pad ->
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
                Button(onClick = { runId = container.wfRunner.start(wf, values.value) }, modifier = Modifier.fillMaxWidth()) {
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
                run.order.forEach { nid ->
                    val nr = run.nodes[nid] ?: return@forEach
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text("${statusIcon(nr.status)} ${run.titles[nid] ?: nid} · ${nr.ms} ms", fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                            nr.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        }
                    }
                }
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
                                container.notes.save(NoteEntity(container.notes.newId(), "${run.workflowName} - Hasil", run.result.orEmpty(), pinnedToContext = true))
                                statusMsg = "Disimpan ke Catatan Lokal!"
                            }
                        }) { Text("Simpan Catatan") }
                        if (run.status != "done" && wf != null) OutlinedButton(onClick = { runId = container.wfRunner.start(wf, run.inputs, resumeFrom = run) }) { Text("Ulangi yang Gagal") }
                    }
                }
            }
        }
    }
}
