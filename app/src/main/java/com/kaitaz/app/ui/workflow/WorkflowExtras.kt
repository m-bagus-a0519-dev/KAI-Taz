package com.kaitaz.app.ui.workflow

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.kaitaz.app.AppContainer
import com.kaitaz.app.R
import com.kaitaz.app.SharePayload
import com.kaitaz.app.ui.MainActivity
import com.kaitaz.app.ui.components.CardBox
import com.kaitaz.app.workflow.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Ikon alur di layar utama. Hanya membuka layar jalankan, tidak langsung memulai alurnya. */
object FlowShortcut {
    const val ACTION = "com.kaitaz.app.OPEN_FLOW"
    const val EXTRA = "flow"
    fun pin(context: Context, wf: Workflow): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION).putExtra(EXTRA, wf.id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val info = ShortcutInfoCompat.Builder(context, "flow_${wf.id}").setShortLabel(wf.name.take(24)).setLongLabel(wf.name.take(60)).setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).setIntent(intent).build()
        return ShortcutManagerCompat.requestPinShortcut(context, info, null)
    }
}

/** Kiriman dari app lain: pilih alur yang cocok atau bawa ke chat. Tanpa alur yang cocok, langsung ke chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareTargetSheet(container: AppContainer, p: SharePayload, onClose: () -> Unit, onChat: () -> Unit, onFlow: (String) -> Unit) {
    val context = LocalContext.current
    val uri = p.uris.singleOrNull()
    val image = remember(p) { uri != null && runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().startsWith("image/") }
    val flows = remember(p) { if (p.uris.size > 1) emptyList() else container.workflows.workflows.value.filter { WfGraph.shareInput(it, uri != null, image) != null } }
    if (flows.isEmpty()) { LaunchedEffect(p) { onChat() }; return }
    val what = if (image) "gambar" else if (uri != null) "file" else "teks"
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Mau diapakan $what ini?", fontWeight = FontWeight.Medium, fontSize = 17.sp)
            if (uri == null) Text(p.raw.orEmpty().take(120), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Target("Tanya soal $what ini di chat", "Buka chat baru dengan $what ini") { onChat() }
            Text("Jalankan alur", fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            flows.forEach { wf -> Target(wf.name, wf.description.ifBlank { "${wf.nodes.size} langkah" }) { onFlow(wf.id) } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Target(title: String, note: String, onClick: () -> Unit) = Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
    Column(Modifier.padding(14.dp)) { Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp); Text(note, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Ubah alur dengan kalimat biasa: tampilkan bedanya, boleh dicoba, baru diterapkan. */
@Composable
internal fun ChangeWithAiDialog(container: AppContainer, current: Workflow, toolNames: Set<String>, onClose: () -> Unit, onApply: (Workflow) -> Unit) {
    val scope = rememberCoroutineScope()
    var req by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<Workflow?>(null) }
    var problems by remember { mutableStateOf<List<String>>(emptyList()) }
    var trialId by remember { mutableStateOf<String?>(null) }
    val values = remember { mutableStateMapOf<String, String>() }
    val active by container.wfRunner.active.collectAsState(); val saved by container.workflows.runs.collectAsState()
    val trial = trialId?.let { id -> active[id] ?: saved.firstOrNull { it.id == id } }
    fun close() { trialId?.let { if (trial?.finished != true) container.wfRunner.cancel(it) }; onClose() }

    Dialog(onDismissRequest = { close() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = { close() }) { Icon(Icons.Outlined.Close, "Tutup") }; Text("Ubah dengan AI", fontWeight = FontWeight.Medium, fontSize = 17.sp) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(req, { req = it }, label = { Text("Mau diubah apa?") }, placeholder = { Text("Mis. sebelum disimpan, terjemahkan dulu ke bahasa Inggris") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                    Button(enabled = req.isNotBlank() && !busy, onClick = {
                        busy = true; err = null
                        scope.launch {
                            try { val (w, e) = container.engine.draftWorkflowChecked(req.trim(), toolNames, draft ?: current); draft = w; problems = e; req = ""; trialId = null; w.inputs.forEach { i -> if (i.name !in values) values[i.name] = i.default } }
                            catch (e: CancellationException) { throw e } catch (e: Exception) { err = e.message } finally { busy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Menyusun…" else if (draft == null) "Susun perubahan" else "Ubah lagi") }
                    err?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error) }
                    draft?.let { d ->
                        val changes = remember(d) { WfGraph.diff(current, d) }
                        Text("Yang berubah", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        if (changes.all { it.first == WfGraph.Change.TETAP } && d.inputs == current.inputs && d.schedule == current.schedule && d.name == current.name) Text("Tidak ada yang berubah. Coba perjelas permintaannya.", fontSize = 13.sp)
                        changes.forEach { (c, n, detail) -> ChangeRow(c, n, detail) }
                        if (d.name != current.name) Text("Nama: ${current.name} → ${d.name}", fontSize = 13.sp)
                        if (d.inputs != current.inputs) Text("Masukan: ${d.inputs.joinToString { it.label.ifBlank { it.name } }.ifBlank { "tidak ada" }}", fontSize = 13.sp)
                        if (d.schedule != current.schedule) Text("Jadwal: ${WfTime.describe(d.schedule)}" + if (d.schedule.enabled) "" else " (mati)", fontSize = 13.sp)
                        if (problems.isNotEmpty()) Text("Masih perlu dilengkapi:\n" + problems.joinToString("\n") { "• $it" }, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                        else {
                            Text("Coba dulu", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text("Langkahnya benar-benar dijalankan, termasuk kirim pesan atau simpan catatan.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val needsFile = d.inputs.any { it.required && (it.type == "file" || it.type == "image") }
                            d.inputs.filter { it.type != "file" && it.type != "image" }.forEach { i -> OutlinedTextField(values[i.name].orEmpty(), { values[i.name] = it }, label = { Text(i.label.ifBlank { i.name }) }, maxLines = 4, modifier = Modifier.fillMaxWidth()) }
                            if (needsFile) Text("Alur ini butuh file, jadi coba dari layar Jalankan setelah disimpan.", fontSize = 12.5.sp)
                            else if (trial == null || trial.finished) OutlinedButton(enabled = d.inputs.none { it.required && values[it.name].isNullOrBlank() }, onClick = { trialId = container.wfRunner.start(d, values.toMap(), WorkflowRunner.Policy(trial = true), trigger = "coba") }) { Text("Coba jalankan") }
                            trial?.let { t -> CardBox {
                                Text(if (t.finished) "Percobaan ${WorkflowRunner.statusLabel(t.status)}, ${com.kaitaz.app.domain.Cost.format(t.cost)}" else "Sedang dicoba…", fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                                t.ask?.let { a -> Text(a.message, fontSize = 13.sp); Row { TextButton(onClick = { container.wfRunner.answer(t.id, "cancel", null) }) { Text("Batalkan") }; TextButton(onClick = { container.wfRunner.answer(t.id, "continue", a.message) }) { Text("Lanjutkan") } } }
                                (t.error ?: t.result.takeIf { t.finished })?.let { Text(it.take(1500), fontSize = 13.sp) }
                            } }
                        }
                    }
                }
                draft?.let { d -> Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { close() }) { Text("Buang") }
                    Button(enabled = !busy, onClick = { trialId?.let { if (trial?.finished != true) container.wfRunner.cancel(it) }; onApply(d) }, modifier = Modifier.weight(1f)) { Text("Terapkan") }
                } }
            }
        }
    }
}

@Composable
private fun ChangeRow(c: WfGraph.Change, n: WfNode, detail: String) {
    val (label, color) = when (c) {
        WfGraph.Change.BARU -> "Baru" to Color(0xFF2F6B4F); WfGraph.Change.DIHAPUS -> "Dihapus" to MaterialTheme.colorScheme.error
        WfGraph.Change.DIUBAH -> "Diubah" to MaterialTheme.colorScheme.primary; WfGraph.Change.TETAP -> "Tetap" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = color, modifier = Modifier.width(58.dp))
        Column(Modifier.weight(1f)) { Text("${n.title.ifBlank { n.id }} (${WfNodeTypes.label(n.type)})", fontSize = 14.sp); if (detail.isNotBlank()) Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
