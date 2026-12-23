package com.kaitaz.app.ui.components

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.kaitaz.app.domain.ArtifactItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun mimeOf(f: File) = when (f.extension.lowercase()) { "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "ogg", "opus" -> "audio/ogg"; "m4a" -> "audio/mp4"; "flac" -> "audio/flac"; "webm" -> "video/webm"; "mov" -> "video/quicktime"; else -> "video/mp4" }
private fun clock(ms: Int) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

/** Pemutar audio/video hasil AI, lengkap dengan simpan & bagikan. */
@Composable
fun MediaArtifactCard(art: ArtifactItem) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val src = art.uriOrContent
    val file = remember(src) { File(src) }
    var notice by remember(src) { mutableStateOf<String?>(null) }
    CardBox {
        Text(art.title.ifBlank { if (art.kind == "video") "Video" else "Audio" }, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when {
            src.startsWith("http") -> TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(src))) } }) { Text("Buka tautan hasil") }
            !file.exists() -> Text("Berkas sudah tidak ada di perangkat.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                if (art.kind == "video") VideoPlayer(file) else AudioPlayer(file)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(notice ?: "${file.length() / 1024} KB", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { notice = saveToDownloads(context, file) } }) { Icon(Icons.Outlined.Download, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("Simpan", fontSize = 12.sp) }
                    TextButton(onClick = { shareMediaFile(context, file, mimeOf(file)) }) { Icon(Icons.Outlined.Share, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("Bagikan", fontSize = 12.sp) }
                }
            }
        }
    }
}

@Composable
private fun AudioPlayer(file: File) {
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(file) { mutableStateOf(false) }
    var pos by remember(file) { mutableIntStateOf(0) }
    var dur by remember(file) { mutableIntStateOf(0) }
    var failed by remember(file) { mutableStateOf(false) }
    DisposableEffect(file) { onDispose { player?.release(); player = null } }
    LaunchedEffect(playing) { while (playing) { player?.let { pos = it.currentPosition }; delay(250) } }

    fun toggle() {
        val p = player
        if (p == null) runCatching {
            MediaPlayer().also { n ->
                player = n
                n.setOnCompletionListener { playing = false; pos = 0 }
                n.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
                n.setDataSource(file.absolutePath); n.prepare(); dur = n.duration; n.start(); playing = true
            }
        }.onFailure { failed = true; player?.release(); player = null }
        else if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
    }
    if (failed) { Text("Audio tidak bisa diputar.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error); return }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = { toggle() }) { Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (playing) "Jeda" else "Putar") }
        Slider(value = if (dur > 0) pos.toFloat() / dur else 0f, onValueChange = { v -> player?.let { pos = (v * dur).toInt(); it.seekTo(pos) } }, enabled = player != null, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text(if (dur > 0) "${clock(pos)} / ${clock(dur)}" else "", fontSize = 11.5.sp)
    }
}

@Composable
private fun VideoPlayer(file: File) {
    var open by remember(file) { mutableStateOf(false) }
    if (!open) { FilledTonalButton(onClick = { open = true }) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Putar video") }; return }
    AndroidView(
        factory = { ctx -> VideoView(ctx).apply { val mc = MediaController(ctx); mc.setAnchorView(this); setMediaController(mc); setVideoPath(file.absolutePath); start() } },
        modifier = Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(12.dp)), onReset = null, onRelease = { it.stopPlayback() }
    )
}

private suspend fun saveToDownloads(ctx: Context, file: File): String = withContext(Dispatchers.IO) {
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "KAITaz_${file.name}"); put(MediaStore.Downloads.MIME_TYPE, mimeOf(file)); put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/KAI Taz") }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Gagal membuat berkas")
            ctx.contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "KAI Taz").apply { mkdirs() }
            file.copyTo(File(dir, file.name), overwrite = true)
        }
        "Tersimpan di Download/KAI Taz"
    }.getOrElse { "Gagal simpan: ${it.message}" }
}

/** Status perekam suara untuk mode Transkrip. */
class VoiceRecorder(private val context: Context) {
    private var rec: MediaRecorder? = null
    private var out: File? = null
    var recording by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    @Suppress("DEPRECATION")
    fun start() {
        val f = File(File(context.filesDir, "attachments").apply { mkdirs() }, "rekaman_${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44_100); r.setAudioEncodingBitRate(96_000); r.setOutputFile(f.absolutePath); r.prepare(); r.start()
            rec = r; out = f; recording = true; error = null
        } catch (e: Exception) { r.release(); f.delete(); error = "Mikrofon tidak bisa dipakai: ${e.message ?: e.javaClass.simpleName}" }
    }
    /** null bila rekaman terlalu singkat. */
    fun stop(): File? {
        val r = rec ?: return null
        val ok = runCatching { r.stop() }.isSuccess
        r.release(); rec = null; recording = false
        val f = out; out = null
        return if (ok && f != null && f.length() > 1000) f else { f?.delete(); error = "Rekaman terlalu singkat"; null }
    }
    fun cancel() { if (rec != null) stop()?.delete(); error = null }
}

/** Mengembalikan perekam + fungsi tombol: mulai (minta izin bila perlu) atau berhenti lalu kirim hasilnya. */
@Composable
fun rememberVoiceRecorder(onResult: (File) -> Unit, onError: (String) -> Unit): Pair<VoiceRecorder, () -> Unit> {
    val context = LocalContext.current
    val rec = remember { VoiceRecorder(context.applicationContext) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) rec.start() else onError("Izin mikrofon ditolak") }
    DisposableEffect(Unit) { onDispose { rec.cancel() } }
    LaunchedEffect(rec.error) { rec.error?.let { onError(it); rec.error = null } }
    return rec to {
        if (rec.recording) rec.stop()?.let(onResult)
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) rec.start()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
}
