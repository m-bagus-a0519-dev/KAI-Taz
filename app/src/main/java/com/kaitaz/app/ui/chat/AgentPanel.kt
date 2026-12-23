package com.kaitaz.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.MessageEntity
import com.kaitaz.app.domain.*
import com.kaitaz.app.engine.ChatEngine
import com.kaitaz.app.ui.components.CardBox
import com.kaitaz.app.ui.theme.Warn
import com.kaitaz.app.ui.theme.WarnBg
import com.kaitaz.app.workflow.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private val Ok = Color(0xFF2F6B4F)

@Composable
internal fun StatusDot(status: String) {
    when (status) {
        "jalan", "running", "waiting" -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
        "selesai", "done" -> Box(Modifier.size(20.dp).clip(CircleShape).background(Ok), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Check, "Selesai", Modifier.size(13.dp), tint = Color.White) }
        "gagal", "failed" -> Box(Modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Close, "Gagal", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onError) }
        else -> Surface(Modifier.size(20.dp), shape = CircleShape, color = Color.Transparent, border = BorderStroke(2.dp, MaterialTheme.colorScheme.outline)) {}
    }
}

@Composable
internal fun StepLine(status: String, text: String, note: String = "") {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusDot(status)
        Column(Modifier.weight(1f)) {
            Text(text, fontSize = 14.sp, fontWeight = if (status == "jalan" || status == "running") FontWeight.Medium else FontWeight.Normal, color = if (status == "belum" || status == "pending") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            if (note.isNotBlank()) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun duration(ms: Long): String = (ms / 1000).let { if (it < 60) "$it dtk" else "${it / 60} mnt ${it % 60} dtk" }

/** Panel langkah di atas chat: terbuka saat bekerja, ciut setelah selesai. */
@Composable
fun AgentPanel(live: AgentState?, m: MessageEntity?, liveStatus: String?, onResume: (MessageEntity, Boolean) -> Unit) {
    val saved = remember(m?.artifactsJson) { AgentState.of(m?.artifactsJson) }
    val st = live ?: saved ?: return
    val running = live != null
    val stopped = !running && st.status !in setOf("selesai")
    var open by remember(m?.id, running, stopped) { mutableStateOf(running || stopped) }
    val unsure = remember(m?.toolTraceJson, stopped) { if (stopped) AgentState.unsure(ToolTrace.decode(m?.toolTraceJson)) else emptyList() }
    // Waktu berjalan ikut bergerak walau belum ada kabar dari model.
    var extra by remember(st.activeMs) { mutableLongStateOf(0L) }
    if (running) LaunchedEffect(st.activeMs) { while (true) { delay(1000); extra += 1000 } }

    val title = when {
        running && st.status == "tanya" -> "Menunggu jawabanmu"
        running && st.status == "biaya" -> "Menunggu keputusanmu"
        running && st.steps.isEmpty() -> liveStatus ?: "Menyusun rencana…"
        running -> "Langkah ${st.current} dari ${st.steps.size}"
        st.status == "selesai" -> if (st.steps.isEmpty()) "Selesai" else if (st.doneCount == st.steps.size) "Selesai, ${st.steps.size} langkah" else "Selesai, ${st.doneCount} dari ${st.steps.size} langkah"
        else -> if (st.steps.isEmpty()) "Terhenti" else "Terhenti di langkah ${st.current}"
    }
    val sub = listOfNotNull(Cost.format(st.spent) + if (running && st.cap > 0) " dari batas ${Cost.format(st.cap)}" else "", duration(st.activeMs + extra).takeIf { st.activeMs + extra > 0 }).joinToString(" · ")

    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!open) { StatusDot(if (running) "jalan" else if (stopped) "gagal" else "selesai"); Spacer(Modifier.width(12.dp)) }
                    Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.Medium, fontSize = 14.5.sp); Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    IconButton(onClick = { open = !open }) { Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Ciutkan panel" else "Buka panel") }
                }
                if (open) Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(end = 8.dp)) {
                    if (st.steps.isNotEmpty()) LinearProgressIndicator(progress = { st.doneCount.toFloat() / st.steps.size }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    st.steps.forEachIndexed { i, s -> StepLine(if (!running && s.status == "jalan") "belum" else s.status, s.text, s.note.ifBlank { if (running && i + 1 == st.current) liveStatus.orEmpty() else "" }) }
                    if (st.checks.isNotEmpty()) {
                        Text("Pemeriksaan akhir", fontWeight = FontWeight.Medium, fontSize = 13.5.sp, modifier = Modifier.padding(top = 6.dp))
                        st.checks.forEach { StepLine(if (it.ok) "selesai" else "gagal", it.text, it.note) }
                    }
                }
                if (stopped && m != null && open) {
                    if (unsure.isEmpty()) Button(onClick = { onResume(m, true) }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp, top = 4.dp)) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Lanjutkan") }
                    else {
                        Text("${unsure.joinToString { it.title.ifBlank { it.name } }} sempat berjalan sebelum tugas terhenti, jadi mungkin sudah terkirim. Kirim ulang saat dilanjutkan?", fontSize = 12.5.sp, modifier = Modifier.padding(top = 4.dp, end = 8.dp))
                        Row(Modifier.fillMaxWidth().padding(end = 8.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onResume(m, false) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Lanjut tanpa kirim", fontSize = 13.sp) }
                            OutlinedButton(onClick = { onResume(m, true) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Lanjut, kirim lagi", fontSize = 13.sp) }
                        }
                    }
                }
                if (running) st.pending.forEach { g ->
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(end = 8.dp, top = 6.dp)) {
                        Text("Arahanmu “${g.take(80)}” dibaca sebelum langkah berikutnya", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** Pertanyaan Agent dengan pilihan, atau keputusan saat batas biaya hampir habis. */
@Composable
fun AgentQuestionCard(req: ChatEngine.ConfirmRequest, onAnswer: (String) -> Unit) {
    var picked by remember(req.id) { mutableStateOf<String?>(null) }
    var own by remember(req.id) { mutableStateOf("") }
    val cost = req.kind == "biaya"
    Surface(color = if (cost) WarnBg else MaterialTheme.colorScheme.surfaceContainer, contentColor = if (cost) Color(0xFF1D1C1A) else MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, if (cost) Warn else MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cost) {
                Text(req.toolTitle, fontWeight = FontWeight.Medium, fontSize = 15.sp); Text(req.input, fontSize = 13.5.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { req.options.forEachIndexed { i, o -> if (i == 0) OutlinedButton(onClick = { onAnswer(o.text) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text(o.text, fontSize = 13.sp) } else Button(onClick = { onAnswer(o.text) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text(o.text, fontSize = 13.sp) } } }
            } else {
                Text(req.input, fontWeight = FontWeight.Medium, fontSize = 15.5.sp)
                req.options.forEach { o ->
                    val on = picked == o.text
                    Surface(shape = RoundedCornerShape(14.dp), color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).selectable(selected = on, onClick = { picked = if (on) null else o.text; own = "" })) {
                        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = on, onClick = null, modifier = Modifier.padding(8.dp))
                            Column { Text(o.text, fontSize = 14.sp, fontWeight = FontWeight.Medium); if (o.note.isNotBlank()) Text(o.note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
                OutlinedTextField(own, { own = it; if (it.isNotBlank()) picked = null }, label = { Text(if (req.options.isEmpty()) "Jawabanmu" else "Atau tulis sendiri") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onAnswer("deny") }) { Text("Lewati") }
                    Button(enabled = picked != null || own.isNotBlank(), onClick = { onAnswer(own.trim().ifBlank { picked!! }) }, modifier = Modifier.weight(1f)) { Text("Lanjutkan") }
                }
            }
        }
    }
}

/** Jadikan tugas Agent sebagai alur: pilih apa yang ditanyakan setiap kali dijalankan. */
@Composable
fun SaveAsFlowDialog(container: AppContainer, vm: ChatViewModel, m: MessageEntity, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var wf by remember { mutableStateOf<Workflow?>(null) }
    var warn by remember { mutableStateOf<List<String>>(emptyList()) }
    var err by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    val fixed = remember { mutableStateMapOf<String, Boolean>() }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        err = null
        try { val (w, e) = vm.flowFromAgent(m); wf = w; warn = e; name = w.name } catch (e: CancellationException) { throw e } catch (e: Exception) { err = e.message ?: "Gagal menyusun alur" }
    }
    fun build(w: Workflow) = w.copy(name = name.trim().ifBlank { w.name }).let { WfGraph.fixInputs(it, fixed.filterValues { v -> v }.keys) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Tutup") }; Column { Text("Jadikan alur", fontWeight = FontWeight.Medium, fontSize = 17.sp); Text("Dari tugas Agent", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                val w = wf
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (w == null) {
                        if (err == null) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Menyusun alur dari langkah yang berhasil…") }
                        else { Text(err!!, color = MaterialTheme.colorScheme.error); OutlinedButton(onClick = { attempt++ }) { Text("Coba lagi") } }
                    } else {
                        OutlinedTextField(name, { name = it }, label = { Text("Nama alur") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (w.inputs.isNotEmpty()) {
                            Text("Yang ditanyakan setiap dijalankan", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            CardBox { w.inputs.forEach { i ->
                                val canFix = i.default.isNotBlank(); val isFixed = fixed[i.name] == true
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) { Text(i.label.ifBlank { i.name }); Text(if (isFixed) "Selalu: ${i.default}" else if (canFix) "Terakhir: ${i.default}" else "Wajib diisi", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                    Switch(!isFixed, { fixed[i.name] = !it }, enabled = canFix)
                                }
                            } }
                        }
                        Text("Langkahnya", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        w.nodes.forEach { n -> CardBox { Text(n.title.ifBlank { n.id }, fontWeight = FontWeight.Medium, fontSize = 14.sp); Text(WfNodeTypes.label(n.type), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                        if (warn.isNotEmpty()) Text("Perlu dilengkapi: ${warn.joinToString("; ")}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (w != null) Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { val b = build(w); scope.launch { container.workflows.save(b); onOpen(b.id) } }) { Text("Atur dulu") }
                    Button(enabled = warn.isEmpty(), onClick = { val b = build(w); scope.launch { container.workflows.save(b); onClose() } }, modifier = Modifier.weight(1f)) { Text("Simpan alur") }
                }
            }
        }
    }
}
