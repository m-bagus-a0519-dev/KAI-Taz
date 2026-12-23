package com.kaitaz.app.ui.chat

import com.kaitaz.app.domain.MediaOptions
import com.kaitaz.app.domain.AgentState
import androidx.compose.foundation.verticalScroll
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.data.db.AttachmentEntity
import com.kaitaz.app.data.db.MessageEntity
import com.kaitaz.app.domain.ArtifactJson
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.domain.ToolStep
import com.kaitaz.app.domain.ToolTrace
import com.kaitaz.app.engine.ChatEngine
import com.kaitaz.app.engine.StreamState
import com.kaitaz.app.ui.components.LocalImageCard
import com.kaitaz.app.ui.components.MediaArtifactCard
import com.kaitaz.app.ui.components.MarkdownText
import com.kaitaz.app.ui.theme.Danger
import com.kaitaz.app.ui.theme.DangerBg
import com.kaitaz.app.ui.theme.Warn

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserMessageBubble(
    m: MessageEntity,
    files: List<AttachmentEntity>,
    onSelectText: () -> Unit,
    onEdit: () -> Unit,
    onEditAndFork: () -> Unit,
    onFork: () -> Unit,
    onDetail: () -> Unit,
    onDelete: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var menuOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { f ->
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (f.kind == "image") Icons.Outlined.Image else Icons.Outlined.Description, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    Text(f.fileName, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        remember(m.artifactsJson) { MediaOptions.of(m.artifactsJson)?.label() }?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (m.content.isNotBlank()) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Outlined.MoreVert, "Opsi pesan", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Salin semua") }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { menuOpen = false; clipboard.setText(AnnotatedString(m.content)) })
                        DropdownMenuItem(text = { Text("Pilih teks sebagian") }, leadingIcon = { Icon(Icons.Outlined.SelectAll, null) }, onClick = { menuOpen = false; onSelectText() })
                        DropdownMenuItem(text = { Text("Edit / Kirim ulang") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menuOpen = false; onEdit() })
                        DropdownMenuItem(text = { Text("Edit & buat cabang") }, leadingIcon = { Icon(Icons.Outlined.AccountTree, null) }, onClick = { menuOpen = false; onEditAndFork() })
                        DropdownMenuItem(text = { Text("Buat cabang dari sini") }, leadingIcon = { Icon(Icons.Outlined.CallSplit, null) }, onClick = { menuOpen = false; onFork() })
                        DropdownMenuItem(text = { Text("Detail pesan") }, leadingIcon = { Icon(Icons.Outlined.Info, null) }, onClick = { menuOpen = false; onDetail() })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Hapus pesan", color = Danger) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Danger) }, onClick = { menuOpen = false; onDelete() })
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    modifier = Modifier.widthIn(max = 290.dp)
                ) {
                    SelectionContainer {
                        Text(m.content, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), fontSize = 15.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
        }
    }
}

/** Kartu ber-tab khusus mobile untuk Bandingkan 2 Model (Model A | Model B + tombol Pakai jawaban ini). */
@Composable
fun CompareGroupBubble(
    groupMessages: List<MessageEntity>,
    streams: Map<String, StreamState>,
    isPrivate: Boolean,
    isLastGroup: Boolean,
    speakingMsgId: String?,
    onSelectAlternative: (MessageEntity) -> Unit,
    onSpeak: (MessageEntity) -> Unit,
    onRegenerate: () -> Unit,
    onBookmark: (MessageEntity) -> Unit,
    onSelectText: (MessageEntity) -> Unit,
    onEdit: (MessageEntity) -> Unit,
    onFork: (MessageEntity) -> Unit,
    onDetail: (MessageEntity) -> Unit,
    onDelete: (MessageEntity) -> Unit,
    onPreviewHtml: (String) -> Unit
) {
    var activeIdx by remember(groupMessages.map { it.id }) {
        mutableIntStateOf(groupMessages.indexOfFirst { it.isSelected }.coerceAtLeast(0))
    }
    val chosen = groupMessages.getOrElse(activeIdx) { groupMessages.first() }
    val st = streams[chosen.id]

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                groupMessages.forEachIndexed { idx, gm ->
                    val selTab = idx == activeIdx
                    Surface(
                        onClick = { activeIdx = idx },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selTab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            if (gm.isSelected) {
                                Icon(Icons.Outlined.CheckCircle, null, Modifier.size(13.dp), tint = if (selTab) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                gm.modelId?.substringAfterLast('/') ?: "Model ${idx + 1}",
                                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (selTab) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            if (!chosen.isSelected && st == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Alternatif perbandingan (belum dipakai di konteks)", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = { onSelectAlternative(chosen) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Text("Pakai jawaban ini", fontSize = 11.5.sp)
                    }
                }
            }
            AssistantMessageBubble(
                m = chosen, text = st?.text ?: chosen.content, reasoning = st?.reasoning ?: chosen.reasoning.orEmpty(),
                liveSteps = st?.steps, streaming = st != null, isLast = isLastGroup, isPrivate = isPrivate,
                isSpeaking = speakingMsgId == chosen.id,
                onSpeak = { onSpeak(chosen) }, onRegenerate = onRegenerate, onBookmark = { onBookmark(chosen) },
                onSelectText = { onSelectText(chosen) }, onEdit = { onEdit(chosen) }, onFork = { onFork(chosen) },
                onDetail = { onDetail(chosen) }, onDelete = { onDelete(chosen) }, onPreviewHtml = onPreviewHtml
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AssistantMessageBubble(
    m: MessageEntity,
    text: String,
    reasoning: String,
    liveSteps: List<ToolStep>?,
    streaming: Boolean,
    isLast: Boolean,
    isPrivate: Boolean,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
    onRegenerate: () -> Unit,
    onBookmark: () -> Unit,
    onSelectText: () -> Unit,
    onEdit: () -> Unit,
    onFork: () -> Unit,
    onDetail: () -> Unit,
    onDelete: () -> Unit,
    onPreviewHtml: (String) -> Unit,
    onUndoNote: (String) -> Unit = {},
    onEditImage: (String) -> Unit = {},
    onSaveAsFlow: () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    val steps = liveSteps ?: remember(m.toolTraceJson) { ToolTrace.decode(m.toolTraceJson) }
    val sources = remember(m.sourcesJson) { ChatEngine.parseSources(m.sourcesJson) }
    val imageArtifacts = remember(m.artifactsJson, steps) {
        val fromArtifacts = ArtifactJson.decode(m.artifactsJson).filter { it.kind == "image" }.map { it.uriOrContent to it.title }
        val fromSteps = steps.flatMap { st -> st.images.map { img -> img to st.title } }
        (fromArtifacts + fromSteps).distinctBy { it.first }
    }

    val mediaArtifacts = remember(m.artifactsJson) { ArtifactJson.decode(m.artifactsJson).filter { it.kind in setOf("audio", "video", "music") } }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (reasoning.isNotBlank() || steps.isNotEmpty()) {
            CollapsibleTimeline(reasoning, steps, streaming)
        }
        imageArtifacts.forEach { (pathOrUrl, title) ->
            LocalImageCard(pathOrUrl = pathOrUrl, title = title, autoLoadRemote = !isPrivate)
            if (!streaming && pathOrUrl.startsWith("/")) TextButton(onClick = { onEditImage(pathOrUrl) }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Edit ini", fontSize = 13.sp) }
        }
        mediaArtifacts.forEach { MediaArtifactCard(it) }
        if (text.isNotEmpty()) {
            MarkdownText(text, autoLoadImages = !isPrivate, onPreviewHtml = onPreviewHtml)
        } else if (streaming) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Memproses…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val docSources = sources.filter { it.url.startsWith("doc:") }
        if (docSources.isNotEmpty() && !streaming) {
            var openDoc by remember { mutableStateOf<com.kaitaz.app.data.remote.WebSource?>(null) }
            Text("Sumber", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            docSources.forEach { src ->
                Surface(onClick = { openDoc = src }, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(src.url.removePrefix("doc:"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp)); Text(src.title.orEmpty(), fontSize = 13.5.sp)
                    }
                }
            }
            openDoc?.let { d -> AlertDialog(onDismissRequest = { openDoc = null }, title = { Text(d.title.orEmpty(), fontSize = 16.sp) }, text = { SelectionContainer { Text(d.excerpt.orEmpty(), fontSize = 13.5.sp, modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) } }, confirmButton = { TextButton(onClick = { openDoc = null }) { Text("Tutup") } }) }
        }
        if (!streaming && m.status == "DONE" && remember(m.artifactsJson) { AgentState.of(m.artifactsJson)?.let { it.status == "selesai" && it.steps.size >= 2 } == true })
            OutlinedButton(onClick = onSaveAsFlow) { Icon(Icons.Outlined.AccountTree, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Simpan jadi alur", fontSize = 13.sp) }
        // Chip Sumber Web dari cari_web / baca_link
        val webSources = sources.filter { !it.url.startsWith("doc:") }
        if (webSources.isNotEmpty() && !streaming) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                webSources.take(6).forEach { src ->
                    Surface(
                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(src.url))) } },
                        shape = RoundedCornerShape(99.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(Modifier.padding(horizontal = 9.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Language, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                            Text(src.title?.take(26) ?: src.url.removePrefix("https://").take(24), fontSize = 11.5.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (!streaming) {
            if (m.status == "ERROR") {
                Surface(color = DangerBg, shape = RoundedCornerShape(12.dp)) {
                    Text(m.errorMessage ?: "Terjadi kesalahan", color = Danger, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
                }
            }
            if (m.status == "STOPPED") Text("Dihentikan", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // AI mengubah catatan: selalu bisa diurungkan langsung dari sini
            val editedNote = remember(steps) { steps.lastOrNull { it.name == "perbarui_catatan" && !it.error }?.let { Regex("id: (note_\\w+)").find(it.output)?.groupValues?.get(1) } }
            if (editedNote != null && isLast) TextButton(onClick = { onUndoNote(editedNote) }) { Icon(Icons.Outlined.Undo, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("Urungkan perubahan catatan", fontSize = 12.sp) }
            // Bar aksi bersih: 3 ikon utama (Salin, Baca Keras, Ulangi) + ⋮ (opsi lanjutan) + tok·Rp
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { clipboard.setText(AnnotatedString(m.content)) }, Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.ContentCopy, "Salin", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onSpeak, Modifier.size(32.dp)) {
                    Icon(
                        if (isSpeaking) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp,
                        "Baca keras", Modifier.size(16.dp),
                        tint = if (isSpeaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isLast) IconButton(onClick = onRegenerate, Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Refresh, "Ulangi", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.MoreHoriz, "Opsi pesan", Modifier.size(17.dp), tint = if (m.bookmarked) Warn else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Pilih teks sebagian") }, leadingIcon = { Icon(Icons.Outlined.SelectAll, null) }, onClick = { menuOpen = false; onSelectText() })
                        DropdownMenuItem(text = { Text("Edit jawaban") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menuOpen = false; onEdit() })
                        DropdownMenuItem(text = { Text("Buat cabang dari sini") }, leadingIcon = { Icon(Icons.Outlined.CallSplit, null) }, onClick = { menuOpen = false; onFork() })
                        DropdownMenuItem(
                            text = { Text(if (m.bookmarked) "Hapus dari Tersimpan" else "Simpan pesan (Bookmark)") },
                            leadingIcon = { Icon(if (m.bookmarked) Icons.Filled.Star else Icons.Outlined.StarBorder, null, tint = if (m.bookmarked) Warn else MaterialTheme.colorScheme.onSurface) },
                            onClick = { menuOpen = false; onBookmark() }
                        )
                        DropdownMenuItem(text = { Text("Detail pesan & biaya") }, leadingIcon = { Icon(Icons.Outlined.Info, null) }, onClick = { menuOpen = false; onDetail() })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Hapus pesan", color = Danger) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Danger) }, onClick = { menuOpen = false; onDelete() })
                    }
                }
                Spacer(Modifier.weight(1f))
                val tok = (m.promptTokens ?: 0) + (m.completionTokens ?: 0)
                if (tok > 0) {
                    val costStr = m.costAmount?.let { Cost.formatCurrency(it, m.currency) } ?: Cost.format(m.costRupiah)
                    val est = if (m.costEstimated) "~" else ""
                    val cacheBadge = if ((m.cachedTokens ?: 0) > 0) " ⚡" else ""
                    Text(
                        "${Cost.formatTokens(tok.toLong())} · $est$costStr$cacheBadge",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onDetail).padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleTimeline(reasoning: String, steps: List<ToolStep>, streaming: Boolean) {
    var open by remember { mutableStateOf(false) }
    val running = steps.lastOrNull { it.running }
    val totalMs = steps.sumOf { it.ms }
    val headline = when {
        running != null -> "⚡ Menjalankan ${running.title}…"
        streaming && reasoning.isNotBlank() && steps.isEmpty() -> "💡 Sedang berpikir…"
        steps.isNotEmpty() -> "✓ ${steps.size} langkah alat" + if (totalMs > 0) " · ${"%.1f".format(totalMs / 1000.0)} dtk" else ""
        else -> "💡 Proses berpikir"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = !open }
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(headline, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (streaming && running != null) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                if (reasoning.isNotBlank()) {
                    Text(reasoning.trim(), fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                }
                steps.forEachIndexed { idx, st ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                        Text("${idx + 1}. ${st.title} (${st.ms} ms)", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = if (st.error) Danger else MaterialTheme.colorScheme.primary)
                        if (st.code.isNotBlank()) Text(st.code.take(300), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (st.output.isNotBlank()) Text(st.output.take(500), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = if (st.error) Danger else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}
