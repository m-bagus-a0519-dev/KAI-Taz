package com.kaitaz.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.workflow.Workflow

fun modeLabel(m: String) = when (m) {
    "agent" -> "Agent"; "image" -> "Gambar"; "tts" -> "Suara"; "stt" -> "Transkrip"; "video" -> "Video"; "music" -> "Lagu"; else -> "Teks"
}

/**
 * Floating Composer ramping & minimalis:
 * Menggunakan BasicTextField sehingga tinggi form saat kosong ringkas (~1 baris kompak),
 * lalu melebar otomatis hingga 5 baris saat pengguna mengetik teks panjang.
 */
@Composable
fun FloatingComposer(
    text: String,
    onText: (String) -> Unit,
    state: ChatUiState,
    workflows: List<Workflow>,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickFile: () -> Unit,
    onCamera: () -> Unit,
    onMic: () -> Unit,
    recording: Boolean = false,
    onRemovePending: (String) -> Unit,
    onOpenModeToolsSheet: () -> Unit,
    onClearMode: () -> Unit,
    onCycleAspect: () -> Unit,
    onRunWorkflow: (String) -> Unit,
    onOpenForm: () -> Unit = {},
    onStopEditing: () -> Unit = {}
) {
    val steering = state.agentLive != null
    var attachMenu by remember { mutableStateOf(false) }

    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        // Popup Slash Command '/'
        if (text.startsWith("/") && !state.isStreaming) {
            val q = text.removePrefix("/").trim()
            val matches = workflows.filter { q.isBlank() || it.name.contains(q, ignoreCase = true) }.take(4)
            if (matches.isNotEmpty()) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Column(Modifier.padding(6.dp)) {
                        Text("Jalankan Alur Kerja cepat:", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        matches.forEach { wf ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onText(""); onRunWorkflow(wf.id) }.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text("/${wf.name}", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }

        // Chip mode multimodal & lampiran (hanya muncul bila aktif)
        if (state.activeMode != "text" || state.pending.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.activeMode != "text") {
                    Surface(onClick = onClearMode, shape = RoundedCornerShape(99.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Mode: ${modeLabel(state.activeMode)}", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Outlined.Close, "Kembali ke Teks", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
                if (state.activeMode == "image") {
                    Surface(onClick = onCycleAspect, shape = RoundedCornerShape(99.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text("Rasio ${state.imageAspect}", fontSize = 11.5.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
                state.pending.forEach { p ->
                    Surface(onClick = { onRemovePending(p.id) }, shape = RoundedCornerShape(99.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(p.fileName.take(22), fontSize = 11.5.sp)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Outlined.Close, "Hapus", Modifier.size(13.dp))
                        }
                    }
                }
            }
        }

        if (recording) Row(Modifier.padding(start = 8.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
            Text("Merekam… ketuk tombol berhenti untuk selesai", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        if (state.pending.any { it.kind == "image" } && state.activeMode in setOf("text", "agent") && state.currentModel?.vision == false)
            Text("⚠ ${state.currentModel?.name} tercatat tidak bisa melihat gambar, jadi gambar tidak akan dikirim. Ganti model, atau ubah lewat ikon pensil di daftar model.", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 5.dp))

        if (state.activeMode == "agent" && state.currentModel?.tools == false)
            Text("⚠ ${state.currentModel?.name} tercatat tidak mendukung alat, jadi Agent hanya bisa menjawab dari pengetahuannya. Pilih model lain untuk hasil yang baik.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 5.dp))
        state.editImage?.takeIf { !state.isStreaming }?.let { path ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Row(Modifier.padding(start = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumb(path, 40.dp); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (state.pickedImage != null) "Mengedit gambar pilihanmu" else "Mengedit gambar terakhir", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Tutup untuk membuat gambar baru", fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    IconButton(onClick = onStopEditing) { Icon(Icons.Outlined.Close, "Berhenti mengedit, buat gambar baru", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                }
            }
        }
        if (state.activeMode in setOf("video", "music") && !state.isStreaming) {
            Button(onClick = onOpenForm, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Text(if (state.activeMode == "video") "Isi formulir video" else "Isi formulir lagu") }
        }

        // Pill composer ramping: saat kosong hanya 1 baris bersih (~46dp total)
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Box {
                    IconButton(onClick = { attachMenu = true }, enabled = !state.isStreaming, modifier = Modifier.size(36.dp)) {
                        if (state.attaching) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Outlined.Add, "Lampirkan", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                        DropdownMenuItem(text = { Text("File / Gambar / Audio") }, leadingIcon = { Icon(Icons.Outlined.AttachFile, null) }, onClick = { attachMenu = false; onPickFile() })
                        DropdownMenuItem(text = { Text("Ambil foto kamera") }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) }, onClick = { attachMenu = false; onCamera() })
                    }
                }

                IconButton(onClick = onOpenModeToolsSheet, enabled = !state.isStreaming, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Outlined.Tune, "Mode & Alat", Modifier.size(19.dp),
                        tint = if (state.activeMode != "text" || state.appToolsOn > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val placeholder = when (state.activeMode) {
                    "agent" -> if (steering) "Beri arahan sambil jalan" else "Tugas untuk Agent…"
                    "image" -> if (state.editImage != null) "Mau diubah apa?" else "Deskripsikan gambar…"
                    "tts" -> "Teks menjadi suara…"
                    "stt" -> "Ketuk mikrofon untuk merekam, atau lampirkan audio…"
                    "video" -> "Deskripsikan video…"
                    "music" -> "Gaya musik & lirik…"
                    else -> "Tanya KAI Taz…"
                }

                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp, max = 128.dp)
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (text.isEmpty()) {
                        Text(placeholder, fontSize = 14.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = onText,
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.5.sp, lineHeight = 20.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                when {
                    state.isStreaming && !(steering && text.isNotBlank()) -> IconButton(
                        onClick = onStop,
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface)
                    ) { Icon(Icons.Filled.Stop, "Hentikan", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.surface) }
                    recording -> IconButton(onClick = onMic, modifier = Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error)) { Icon(Icons.Filled.Stop, "Selesai merekam", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onError) }
                    text.isBlank() && state.pending.isEmpty() -> IconButton(onClick = onMic, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.Mic, "Suara", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> IconButton(
                        onClick = onSend,
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                    ) { Icon(Icons.Filled.ArrowUpward, "Kirim", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onPrimary) }
                }
            }
        }
    }
}
