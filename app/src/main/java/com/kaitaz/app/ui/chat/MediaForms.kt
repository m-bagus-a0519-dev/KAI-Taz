package com.kaitaz.app.ui.chat

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kaitaz.app.AppContainer
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.domain.MediaCaps
import com.kaitaz.app.domain.MediaOptions
import com.kaitaz.app.ui.components.CardBox
import com.kaitaz.app.ui.workflow.ChipPick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun Thumb(path: String, size: Dp) {
    var bmp by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bmp = withContext(Dispatchers.IO) { runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(path, o)
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = (minOf(o.outWidth, o.outHeight) / 200).coerceAtLeast(1) })?.asImageBitmap()
        }.getOrNull() }
    }
    val m = Modifier.size(size).clip(RoundedCornerShape(10.dp))
    bmp?.let { Image(it, null, m, contentScale = ContentScale.Crop) } ?: Surface(m, color = MaterialTheme.colorScheme.surfaceVariant) {}
}

/** Formulir video dan lagu. Pilihannya mengikuti kemampuan model yang diumumkan penyedia. */
@Composable
fun MediaFormDialog(container: AppContainer, vm: ChatViewModel, s: ChatUiState, initialPrompt: String, onSent: () -> Unit, onClose: () -> Unit) {
    val video = s.activeMode == "video"; val model = s.currentModel
    val caps = remember(model?.mediaJson) { MediaCaps.decode(model?.mediaJson) }
    val scope = rememberCoroutineScope()
    val last = remember { s.messages.lastOrNull { it.role == "user" }?.let { MediaOptions.of(it.artifactsJson) }?.takeIf { it.kind == s.activeMode } }
    var prompt by remember { mutableStateOf(initialPrompt.ifBlank { last?.prompt.orEmpty() }) }
    var duration by remember(caps) { mutableStateOf(last?.duration?.takeIf { it in caps.durations } ?: caps.durations.firstOrNull() ?: 6) }
    var res by remember(caps) { mutableStateOf(last?.resolution?.takeIf { it in caps.resolutions } ?: caps.resolutions.firstOrNull().orEmpty()) }
    val aspects = caps.aspects.ifEmpty { listOf("16:9", "9:16") }
    var aspect by remember(caps) { mutableStateOf(last?.aspect?.takeIf { it in aspects } ?: aspects.first()) }
    var image by remember { mutableStateOf(s.artifacts.lastOrNull { it.kind == "image" }?.uriOrContent?.takeIf { it.startsWith("/") && last?.kind != "video" }) }
    var instrumental by remember { mutableStateOf(last?.instrumental ?: false) }
    var lyrics by remember { mutableStateOf(last?.lyrics.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { runCatching { container.files.extract(uri) }.onSuccess { image = it.localPath }.onFailure { err = it.message } } }

    val est = model?.pricePerUnit?.takeIf { it > 0 }?.let { Math.round(if (model.currency.equals("USD", true)) it * container.settings.state.value.usdToIdr else it) }
        ?: caps.estimate(s.activeMode, duration, res)
    val needPrompt = if (video) prompt.isBlank() else prompt.isBlank() && (instrumental || !caps.lyricsRequired)
    val needLyrics = !video && !instrumental && caps.lyricsRequired && lyrics.isBlank()
    val tooLong = !video && (lyrics.length > caps.lyricsLimit || prompt.length > (caps.maxPrompt ?: if (caps.lyricsRequired) 2000 else 10_000))

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Tutup") }
                    Column { Text(if (video) "Buat video" else "Buat lagu", fontWeight = FontWeight.Medium, fontSize = 17.sp); Text(model?.name ?: "Pilih model dulu", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (video) {
                        OutlinedTextField(prompt, { prompt = it }, label = { Text("Adegannya") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                        Group("Gambar awal (opsional)") {
                            val img = image
                            if (img == null) OutlinedButton(onClick = { picker.launch(arrayOf("image/*")) }) { Text("Pilih gambar") }
                            else CardBox { Row(verticalAlignment = Alignment.CenterVertically) { Thumb(img, 56.dp); Spacer(Modifier.width(12.dp)); Text("Jadi bingkai pertama, atau acuan bila model tidak mendukungnya", fontSize = 12.5.sp, modifier = Modifier.weight(1f)); IconButton(onClick = { image = null }) { Icon(Icons.Outlined.Close, "Lepas gambar awal") } } }
                        }
                        if (caps.durations.isNotEmpty()) Group("Durasi") { ChipPick(caps.durations.map { "$it" to "$it dtk" }, listOf("$duration")) { duration = it.toInt() } }
                        else Group("Durasi: $duration dtk") { Slider(duration.toFloat(), { duration = Math.round(it) }, valueRange = 1f..15f, steps = 13) }
                        if (caps.resolutions.isNotEmpty()) Group("Resolusi") { ChipPick(caps.resolutions.map { it to it }, listOf(res)) { res = it } }
                        Group("Bentuk") { ChipPick(aspects.map { it to it }, listOf(aspect)) { aspect = it } }
                        Text("Pembuatan bisa makan beberapa menit. Biarkan notifikasi KAI Taz tetap ada sampai selesai.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        ChipPick(listOf("v" to "Dengan vokal", "i" to "Instrumental"), listOf(if (instrumental) "i" else "v")) { instrumental = it == "i" }
                        OutlinedTextField(prompt, { prompt = it }, label = { Text("Gaya dan suasana") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                        if (!instrumental) {
                            OutlinedTextField(lyrics, { lyrics = it }, label = { Text(if (caps.lyricsRequired) "Lirik" else "Lirik (opsional)") }, minLines = 8, maxLines = 20, isError = lyrics.length > caps.lyricsLimit, modifier = Modifier.fillMaxWidth())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(enabled = !busy, onClick = { busy = true; err = null; scope.launch { try { lyrics = vm.writeLyrics(prompt, lyrics) } catch (e: CancellationException) { throw e } catch (e: Exception) { err = e.message } finally { busy = false } } }) { Text(if (busy) "Menulis…" else "Bantu tulis lirik") }
                                Spacer(Modifier.weight(1f)); Text("${lyrics.length} / ${caps.lyricsLimit}", fontSize = 12.sp, color = if (lyrics.length > caps.lyricsLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text("Biasanya selesai dalam 2–3 menit. Biarkan notifikasi KAI Taz tetap ada; kamu diberi tahu saat lagunya jadi.", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(est?.let { "Perkiraan ${Cost.format(it)}" } ?: "Tarif belum diketahui", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text(if (video) "$duration dtk" + (if (res.isNotBlank()) " di $res" else "") else "Harga per lagu", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(enabled = model != null && !needPrompt && !needLyrics && !tooLong && !busy, onClick = {
                        vm.sendMedia(if (video) MediaOptions("video", prompt.trim(), duration, res.ifBlank { null }, aspect, image, estimateRp = est) else MediaOptions("music", prompt.trim(), lyrics = if (instrumental) "" else lyrics.trim(), instrumental = instrumental, estimateRp = est)); onSent()
                    }) { Text(if (video) "Buat video" else "Buat lagu") }
                }
            }
        }
    }
}

@Composable
private fun Group(label: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(label, fontWeight = FontWeight.Medium, fontSize = 14.sp); content() }
