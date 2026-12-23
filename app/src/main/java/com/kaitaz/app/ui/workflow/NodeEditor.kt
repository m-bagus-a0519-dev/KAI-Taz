package com.kaitaz.app.ui.workflow

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaitaz.app.AppContainer
import com.kaitaz.app.ui.components.SectionLabel
import com.kaitaz.app.workflow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** Pilihan berbentuk chip; [multi] membolehkan lebih dari satu. */
@Composable
internal fun ChipPick(options: List<Pair<String, String>>, selected: Collection<String>, onToggle: (String) -> Unit) {
    if (options.isEmpty()) Text("Belum ada langkah lain.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (k, l) -> FilterChip(selected = k in selected, onClick = { onToggle(k) }, label = { Text(l, fontSize = 12.sp) }) }
    }
}

@Composable
internal fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(checked, onChange); Text(label, fontSize = 13.5.sp) }
}

@Composable
internal fun NodeEditorDialog(
    container: AppContainer, wf: Workflow, node: WfNode, isNew: Boolean, toolNames: List<String>,
    onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (WfNode) -> Unit
) {
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf(node.id) }
    var title by remember { mutableStateOf(node.title) }
    var retries by remember { mutableIntStateOf(node.retries) }
    var onError by remember { mutableStateOf(node.onError) }
    var fallback by remember { mutableStateOf(node.fallbackNodeId) }
    var after by remember { mutableStateOf(node.after) }
    val cfg = remember { mutableStateMapOf<String, JsonElement>().apply {
        putAll(node.config)
        if (node.type == "loop") { put("bodies", JsonArray(WfGraph.bodiesOf(node).map { JsonPrimitive(it) })); remove("body"); if (isNew) put("onItemError", JsonPrimitive("skip")) }
    } }
    var active by remember { mutableStateOf(mainField(node.type)) } // kolom tujuan tombol sisip variabel
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun str(k: String) = (cfg[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun flag(k: String) = (cfg[k] as? JsonPrimitive)?.booleanOrNull ?: false
    fun list(k: String) = (cfg[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    fun set(k: String, v: String) { cfg[k] = JsonPrimitive(v) }
    fun toggle(k: String, v: String) { val c = list(k); cfg[k] = JsonArray((if (v in c) c - v else c + v).map { JsonPrimitive(it) }) }
    fun subInputs(): Map<String, String> = (cfg["inputs"] as? JsonObject).orEmpty().mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull.orEmpty() }

    val others = remember(wf) { wf.nodes.filter { it.id != node.id }.map { it.id to it.title.ifBlank { it.id } } }
    val embedded = remember(wf) { WfGraph.loopBodies(wf) }
    val vars = remember(wf) {
        (if (node.id in embedded) listOf("item", "index") + wf.nodes.filter { it.type == "loop" }.map { WfGraph.bodiesOf(it) }.firstOrNull { node.id in it }.orEmpty().takeWhile { it != node.id } else emptyList()) + wf.inputs.map { it.name } + wf.nodes.map { it.id }.filter { it != node.id && it !in embedded } +
            listOf("hari_ini", "kemarin", "tanggal", "waktu", "minggu_ini", "bulan_ini", "state.last_result")
    }
    fun build(): WfNode {
        val c = cfg.toMutableMap()
        if (node.type == "delay") c["seconds"] = JsonPrimitive(str("seconds").toIntOrNull() ?: 2)
        if (node.type == "loop") c["max"] = JsonPrimitive(str("max").toIntOrNull() ?: 10)
        if (node.type == "agent") { c["budget"] = JsonPrimitive(str("budget").toIntOrNull() ?: 0); c["rounds"] = JsonPrimitive((str("rounds").toIntOrNull() ?: 12).coerceIn(2, 40)) }
        if (node.type == "loop") c["concurrency"] = JsonPrimitive((str("concurrency").toIntOrNull() ?: 1).coerceIn(1, 3))
        return node.copy(id = WfGraph.slug(id), title = title.trim(), config = JsonObject(c), retries = retries, onError = onError, fallbackNodeId = if (onError == "fallback") fallback else "", after = after)
    }

    @Composable
    fun Field(k: String, label: String, lines: Int = 1, mono: Boolean = false, hint: String = "", keyboard: KeyboardType = KeyboardType.Text) = OutlinedTextField(
        str(k), { set(k, it); active = k }, label = { Text(label) }, placeholder = { if (hint.isNotEmpty()) Text(hint) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 24,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()
    )

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "Batal") }
                    Text(WfNodeTypes.label(node.type), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    if (!isNew) IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, "Hapus langkah", tint = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = {
                        val b = build()
                        result = when {
                            b.id != node.id && (wf.nodes.any { it.id == b.id } || wf.inputs.any { it.name == b.id }) -> "ID \"${b.id}\" sudah dipakai."
                            else -> { onSave(b); null }
                        }
                    }) { Text("Simpan", fontWeight = FontWeight.SemiBold) }
                }
                // Sisip variabel ke kolom yang terakhir diubah
                if (active.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    vars.forEach { v ->
                        SuggestionChip(onClick = {
                            val ins = if (active == "code" || (active == "condition" && str("mode") != "ai")) { if (v in wf.inputs.map { it.name }) "input.$v" else if (wf.nodes.any { it.id == v }) "data.$v" else v } else "{{$v}}"
                            if (active.startsWith("inputs.")) cfg["inputs"] = JsonObject((subInputs() + (active.removePrefix("inputs.") to subInputs()[active.removePrefix("inputs.")].orEmpty() + ins)).mapValues { JsonPrimitive(it.value) })
                            else set(active, str(active) + ins)
                        }, label = { Text("+ $v", fontSize = 11.sp, fontFamily = FontFamily.Monospace) })
                    }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text("Judul langkah") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(id, { id = it }, label = { Text("ID (dipanggil dengan {{${WfGraph.slug(id)}}})") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                    when (node.type) {
                        "ai" -> {
                            Field("prompt", "Prompt", 6); Field("system", "Instruksi sistem (opsional)", 2)
                            Field("model", "Model (kosong = model terakhir dipakai)")
                            CheckRow("Minta jawaban JSON", flag("json")) { cfg["json"] = JsonPrimitive(it) }
                        }
                        "agent" -> {
                            Text("AI bekerja sendiri dengan alat yang kamu pilih, sampai tujuannya tercapai.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Field("goal", "Tujuan", 5)
                            SectionLabel("Alat yang boleh dipakai"); ChipPick(toolNames.map { it to it }, list("tools")) { toggle("tools", it) }
                            Field("model", "Model (kosong = model terakhir dipakai)")
                            Field("budget", "Batas biaya langkah ini (Rp, 0 = ikut batas alur)", keyboard = KeyboardType.Number)
                            Field("rounds", "Maksimal putaran (2–40, bawaan 12)", keyboard = KeyboardType.Number)
                        }
                        "tool" -> {
                            val selected = str("tool")
                            ChipPick(toolNames.map { it to it }, listOf(selected)) { t -> set("tool", t); if (str("args").isBlank() || str("args").trim() == "{}") set("args", argsSkeleton(container, t)) }
                            if (selected.isNotBlank()) argsHint(container, selected)?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            Field("args", "Isian alat (JSON)", 4, mono = true)
                        }
                        "code" -> {
                            Field("code", "Kode JavaScript", 8, mono = true)
                            Text("Baris terakhir jadi hasil. Pakai data.id_langkah, input.nama, state, dan Decimal.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        "if" -> {
                            ChipPick(listOf("js" to "Rumus", "ai" to "Dinilai AI"), listOf(str("mode").ifBlank { "js" })) { set("mode", it) }
                            Field("condition", if (str("mode") == "ai") "Pertanyaan ya/tidak untuk AI" else "Syarat, mis. data.harga < 5000000", 2, mono = str("mode") != "ai")
                            SectionLabel("Bila YA jalankan"); ChipPick(others, list("then")) { toggle("then", it) }
                            SectionLabel("Bila TIDAK jalankan"); ChipPick(others, list("else")) { toggle("else", it) }
                        }
                        "loop" -> {
                            Field("items", "Daftar item (array JSON atau satu per baris)", 3)
                            SectionLabel("Langkah untuk tiap item, berurutan")
                            val chosen = list("bodies")
                            chosen.forEachIndexed { i, b ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${i + 1}. ${others.firstOrNull { it.first == b }?.second ?: "$b (tidak ada)"}", fontSize = 14.sp, modifier = Modifier.weight(1f))
                                    if (i > 0) IconButton(onClick = { val l = chosen.toMutableList(); l[i] = l[i - 1]; l[i - 1] = b; cfg["bodies"] = JsonArray(l.map { JsonPrimitive(it) }) }) { Icon(Icons.Outlined.ArrowUpward, "Naikkan urutan", Modifier.size(18.dp)) }
                                    IconButton(onClick = { toggle("bodies", b) }) { Icon(Icons.Outlined.Close, "Keluarkan dari Ulangi", Modifier.size(18.dp)) }
                                }
                            }
                            ChipPick(others.filter { o -> o.first !in chosen && wf.nodes.first { it.id == o.first }.type in WfGraph.EMBEDDABLE }.map { it.first to "+ ${it.second}" }, emptyList()) { toggle("bodies", it) }
                            Text("Langkah itu memakai {{item}}, {{index}}, dan hasil langkah sebelumnya di item yang sama. Buat dulu langkahnya bila belum ada.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SectionLabel("Dikerjakan sekaligus"); ChipPick((1..3).map { "$it" to if (it == 1) "Satu per satu" else "$it item" }, listOf(str("concurrency").ifBlank { "1" })) { set("concurrency", it) }
                            SectionLabel("Bila satu item gagal"); ChipPick(listOf("skip" to "Lewati item itu", "stop" to "Hentikan alur"), listOf(str("onItemError").ifBlank { "stop" })) { set("onItemError", it) }
                            Field("max", "Maksimal item (1–50)", keyboard = KeyboardType.Number)
                        }
                        "join" -> { SectionLabel("Gabungkan hasil dari"); ChipPick(others, list("from")) { toggle("from", it) } }
                        "ask" -> { Field("message", "Teks yang ditampilkan dan boleh kamu ubah", 4) }
                        "note" -> { Field("title", "Judul catatan", hint = "${wf.name} - {{tanggal}}"); Field("content", "Isi catatan", 5); CheckRow("Sematkan ke konteks AI", flag("pin")) { cfg["pin"] = JsonPrimitive(it) } }
                        "http" -> {
                            ChipPick(listOf("GET", "POST", "PUT", "PATCH", "DELETE").map { it to it }, listOf(str("method").ifBlank { "POST" })) { set("method", it) }
                            Field("url", "URL"); Field("headers", "Header, satu per baris", 2, hint = "Authorization: Bearer {{secret.NAMA}}")
                            if (str("method") != "GET") Field("body", "Isi (body)", 4, mono = true, hint = "{\"teks\": \"{{ringkas}}\"}")
                        }
                        "subflow" -> {
                            val flows = container.workflows.workflows.collectAsState().value.filter { it.id != wf.id }
                            ChipPick(flows.map { it.id to it.name }, listOf(str("workflowId"))) { set("workflowId", it) }
                            flows.firstOrNull { it.id == str("workflowId") }?.inputs?.forEach { inp ->
                                OutlinedTextField(subInputs()[inp.name].orEmpty(), { v -> active = "inputs.${inp.name}"; cfg["inputs"] = JsonObject((subInputs() + (inp.name to v)).mapValues { JsonPrimitive(it.value) }) },
                                    label = { Text(inp.label.ifBlank { inp.name }) }, placeholder = { Text(inp.default) }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        "delay" -> Field("seconds", "Lama jeda (detik, maks 120)", keyboard = KeyboardType.Number)
                        "output" -> Field("template", "Isi hasil akhir", 5)
                    }

                    if (node.type in WfGraph.EMBEDDABLE && node.type !in setOf("delay", "output")) {
                        SectionLabel("Coba ulang bila gagal")
                        ChipPick((0..3).map { "$it" to if (it == 0) "Tidak" else "$it×" }, listOf("$retries")) { retries = it.toInt() }
                    }
                    if (node.type != "output") {
                        SectionLabel("Bila tetap gagal")
                        ChipPick(listOf("stop" to "Hentikan alur", "continue" to "Lanjut saja", "fallback" to "Pakai langkah cadangan"), listOf(onError)) { onError = it }
                        if (onError == "fallback") ChipPick(others.filter { o -> wf.nodes.first { it.id == o.first }.type in WfGraph.EMBEDDABLE }, listOf(fallback)) { fallback = it }
                    }
                    if (others.isNotEmpty()) {
                        SectionLabel("Tunggu langkah lain dulu (opsional)")
                        ChipPick(others, after) { v -> after = if (v in after) after - v else after + v }
                        Text("Urutan sudah otomatis mengikuti {{variabel}} yang dipakai.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true; result = null
                        scope.launch { result = runCatching { container.wfRunner.testNode(wf, build(), wf.inputs.associate { it.name to it.default.ifBlank { "contoh" } }) }.getOrElse { "Error: ${it.message}" }; busy = false }
                    }) { Text(if (busy) "Menguji…" else "▷ Tes langkah ini") }
                    result?.let { Text(it.take(3000), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary) }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }
}

private fun mainField(type: String) = when (type) { "ai" -> "prompt"; "agent" -> "goal"; "tool" -> "args"; "code" -> "code"; "if" -> "condition"; "loop" -> "items"; "ask" -> "message"; "note" -> "content"; "http" -> "url"; "output" -> "template"; else -> "" }

private fun toolProps(container: AppContainer, name: String): JsonObject? = runCatching {
    val def = container.tools.enabledTools().firstOrNull { it.name == name }?.definition() ?: return null
    (((def["function"] as? JsonObject ?: def)["parameters"] as? JsonObject)?.get("properties") as? JsonObject)
}.getOrNull()

private fun argsSkeleton(container: AppContainer, name: String): String {
    val p = toolProps(container, name) ?: return "{}"
    return p.entries.joinToString(",\n  ", "{\n  ", "\n}") { (k, v) -> val t = ((v as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull; "\"$k\": " + when (t) { "number", "integer" -> "1"; "boolean" -> "true"; "array" -> "[]"; "object" -> "{}"; else -> "\"\"" } }
}
private fun argsHint(container: AppContainer, name: String): String? = toolProps(container, name)?.entries?.joinToString("\n") { (k, v) -> "• $k: ${((v as? JsonObject)?.get("description") as? JsonPrimitive)?.contentOrNull.orEmpty().take(140)}" }?.takeIf { it.isNotBlank() }

/** Pengaturan jadwal lengkap: hari, selang jam, masukan, tujuan hasil, dan perilaku bila terlewat. */
@Composable
internal fun ScheduleEditor(container: AppContainer, inputs: List<WfInput>, schedule: WfSchedule, onChange: (WfSchedule) -> Unit) {
    val settings by container.settings.state.collectAsState()
    var budget by remember { mutableStateOf(schedule.budget.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Jalankan otomatis", fontWeight = FontWeight.Medium)
                Text(if (schedule.enabled) "${WfTime.describe(schedule)} WIB. Berikutnya ${WfTime.format(WfTime.next(schedule, System.currentTimeMillis()))}" else "Mati", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(schedule.enabled, { onChange(schedule.copy(enabled = it)) })
        }
        if (!schedule.enabled) return@Column
        ChipPick(listOf("daily" to "Harian", "weekly" to "Hari tertentu", "interval" to "Tiap beberapa jam"), listOf(schedule.kind)) { onChange(schedule.copy(kind = it)) }
        if (schedule.kind == "weekly") ChipPick(listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min").mapIndexed { i, d -> "${i + 1}" to d }, schedule.days.map { "$it" }) { v -> val d = v.toInt(); val next = if (d in schedule.days) schedule.days - d else schedule.days + d; if (next.isNotEmpty()) onChange(schedule.copy(days = next.sorted())) }
        if (schedule.kind == "interval") ChipPick(listOf(1, 2, 3, 4, 6, 8, 12).map { "$it" to "$it jam" }, listOf("${schedule.everyHours}")) { onChange(schedule.copy(everyHours = it.toInt())) }
        val badTime = !Regex("([01]?\\d|2[0-3]):[0-5]\\d").matches(schedule.time)
        OutlinedTextField(schedule.time, { v -> onChange(schedule.copy(time = v.filter { it.isDigit() || it == ':' }.take(5))) }, isError = badTime, label = { Text(if (schedule.kind == "interval") "Mulai jam (JJ:MM, WIB)" else "Jam (JJ:MM, WIB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val fillable = inputs.filter { it.type != "file" && it.type != "image" }
        if (fillable.isNotEmpty()) SectionLabel("Isian saat dijalankan otomatis")
        fillable.forEach { inp -> OutlinedTextField(schedule.inputs[inp.name] ?: inp.default, { onChange(schedule.copy(inputs = schedule.inputs + (inp.name to it))) }, label = { Text(inp.label.ifBlank { inp.name }) }, modifier = Modifier.fillMaxWidth()) }
        SectionLabel("Hasilnya")
        CheckRow("Kirim ke chat khusus alur ini", schedule.toChat) { onChange(schedule.copy(toChat = it)) }
        CheckRow("Simpan ke Catatan (bila alur belum punya langkah Catatan)", schedule.toNote) { onChange(schedule.copy(toNote = it)) }
        CheckRow("Tampilkan notifikasi", schedule.notify) { onChange(schedule.copy(notify = it)) }
        SectionLabel("Bila HP mati atau terlambat lebih dari 30 menit")
        ChipPick(listOf("run" to "Susulkan", "skip" to "Lewati"), listOf(schedule.missed)) { onChange(schedule.copy(missed = it)) }
        SectionLabel("Bila ada langkah \"Tanya aku\"")
        ChipPick(listOf("pause" to "Beri tahu dan tunggu 30 menit", "skip" to "Lanjut otomatis"), listOf(schedule.onAsk)) { onChange(schedule.copy(onAsk = it)) }
        OutlinedTextField(budget, { v -> budget = v.filter(Char::isDigit); onChange(schedule.copy(budget = budget.toLongOrNull() ?: 0)) }, label = { Text("Batas biaya sekali jalan (Rp, 0 = tanpa batas)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Batas semua jadwal: Rp${settings.scheduleMonthlyBudgetRp} per bulan.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
