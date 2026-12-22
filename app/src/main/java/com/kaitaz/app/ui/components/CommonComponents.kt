package com.kaitaz.app.ui.components

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.caverock.androidsvg.SVG
import com.kaitaz.app.ui.theme.CodeBg
import com.kaitaz.app.ui.theme.CodeHeader
import com.kaitaz.app.ui.theme.CodeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.URL

@Composable
fun KaiTazLogo(size: Dp = 32.dp, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.primary
    val fg = MaterialTheme.colorScheme.onPrimary
    ComposeCanvas(modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        drawRoundRect(color = bg, cornerRadius = CornerRadius(w * 28f / 120f, h * 28f / 120f))
        val path = Path().apply {
            moveTo(w * 30f / 120f, h * 66f / 120f)
            quadraticTo(w * 60f / 120f, h * 30f / 120f, w * 92f / 120f, h * 60f / 120f)
        }
        drawPath(path, color = fg, style = Stroke(width = w * 9f / 120f, cap = StrokeCap.Round))
        val r = w * 6f / 120f
        drawCircle(color = fg, radius = r, center = Offset(w * 44f / 120f, h * 84f / 120f))
        drawCircle(color = fg, radius = r, center = Offset(w * 76f / 120f, h * 84f / 120f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackScaffold(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") } },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        floatingActionButton = floatingActionButton,
        containerColor = MaterialTheme.colorScheme.background,
        content = content
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 10.dp, bottom = 4.dp)
    )
}

@Composable
fun CardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) { Column(Modifier.padding(14.dp), content = content) }
}

/** Kartu Gambar Lokal / Remote (dengan Zoom + Simpan Galeri + Bagikan + opsi ketuk-dulu di Chat Privat). */
@Composable
fun LocalImageCard(
    pathOrUrl: String,
    title: String = "Gambar AI",
    autoLoadRemote: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isRemote = pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")
    var loadAllowed by remember(pathOrUrl, autoLoadRemote) { mutableStateOf(!isRemote || autoLoadRemote) }
    var bmp by remember(pathOrUrl) { mutableStateOf<ImageBitmap?>(null) }
    var localFile by remember(pathOrUrl) { mutableStateOf(if (!isRemote) File(pathOrUrl) else null) }
    var failed by remember(pathOrUrl) { mutableStateOf(false) }
    var zoomOpen by remember { mutableStateOf(false) }
    var saveNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pathOrUrl, loadAllowed) {
        if (!loadAllowed) return@LaunchedEffect
        failed = false
        val loaded = withContext(Dispatchers.IO) {
            if (isRemote) {
                runCatching {
                    val cacheFile = File(File(context.cacheDir, "img_cache").apply { mkdirs() }, "${pathOrUrl.hashCode()}.png")
                    if (!cacheFile.exists()) {
                        URL(pathOrUrl).openStream().use { inp -> cacheFile.outputStream().use { out -> inp.copyTo(out) } }
                    }
                    localFile = cacheFile
                    BitmapFactory.decodeFile(cacheFile.absolutePath)?.asImageBitmap()
                }.getOrNull()
            } else {
                val f = File(pathOrUrl)
                if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() else null
            }
        }
        bmp = loaded
        if (loaded == null) failed = true
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!loadAllowed) {
                Row(Modifier.fillMaxWidth().clickable { loadAllowed = true }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Image, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Ketuk untuk memuat gambar: ${title.ifBlank { pathOrUrl.take(36) }}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                }
            } else if (bmp != null) {
                Image(
                    bitmap = bmp!!, contentDescription = title, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 340.dp)
                        .clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { zoomOpen = true }
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        saveNotice ?: "Ketuk gambar untuk perbesar", fontSize = 11.5.sp,
                        color = if (saveNotice != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    localFile?.let { lf ->
                        TextButton(onClick = { scope.launch { saveNotice = saveImageToGallery(context, lf) } }) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("Galeri", fontSize = 12.sp)
                        }
                        TextButton(onClick = { shareLocalImage(context, lf) }) {
                            Icon(Icons.Outlined.Share, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("Bagikan", fontSize = 12.sp)
                        }
                    }
                }
            } else if (failed) {
                Text(if (isRemote) "Gagal memuat gambar: $pathOrUrl" else "Gambar tidak ditemukan di perangkat.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }
        }
    }

    if (zoomOpen && bmp != null) {
        Dialog(onDismissRequest = { zoomOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f)).clickable { zoomOpen = false }) {
                Image(bitmap = bmp!!, contentDescription = title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(16.dp))
                IconButton(onClick = { zoomOpen = false }, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) {
                    Icon(Icons.Outlined.Close, "Tutup", tint = Color.White)
                }
            }
        }
    }
}

private suspend fun saveImageToGallery(ctx: Context, file: File): String = withContext(Dispatchers.IO) {
    if (!file.exists()) return@withContext "File gambar tidak ada."
    runCatching {
        val displayName = "KAITaz_${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/KAI Taz")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Gagal membuat entri Galeri")
            ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "KAI Taz").apply { mkdirs() }
            FileOutputStream(File(dir, displayName)).use { out -> file.inputStream().use { it.copyTo(out) } }
        }
        "Tersimpan di Galeri (Pictures/KAI Taz)"
    }.getOrElse { "Gagal simpan: ${it.message}" }
}

private fun shareLocalImage(ctx: Context, file: File) {
    if (!file.exists()) return
    runCatching {
        val dest = File(File(ctx.filesDir, "exports").apply { mkdirs() }, file.name)
        file.copyTo(dest, overwrite = true)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", dest)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "Bagikan gambar KAI Taz"))
    }
}

private fun sanitizeSvg(raw: String): String {
    var s = raw.trim()
    val start = s.indexOf("<svg", ignoreCase = true)
    if (start > 0) s = s.substring(start)
    // Escape bare '&' that are not already valid XML entities
    s = Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)").replace(s, "&amp;")
    // Ensure xmlns is declared on the root <svg ...> tag (required by AndroidSVG)
    val openEnd = s.indexOf('>')
    if (openEnd > 0) {
        val openTag = s.substring(0, openEnd)
        if (!openTag.contains("xmlns=", ignoreCase = true)) {
            s = "$openTag xmlns=\"http://www.w3.org/2000/svg\"${s.substring(openEnd)}"
        }
    }
    return s
}

@Composable
fun NativeSvgBlock(svgSource: String, modifier: Modifier = Modifier) {
    val result = remember(svgSource) {
        runCatching {
            val cleaned = sanitizeSvg(svgSource)
            val svg = SVG.getFromString(cleaned)
            val vb = svg.documentViewBox
            val rawW = svg.documentWidth.takeIf { it > 0f } ?: vb?.width()?.takeIf { it > 0f } ?: 640f
            val rawH = svg.documentHeight.takeIf { it > 0f } ?: vb?.height()?.takeIf { it > 0f } ?: 360f
            val w = rawW.coerceIn(240f, 1200f).toInt()
            val h = rawH.coerceIn(160f, 900f).toInt()
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            svg.setDocumentWidth(w.toFloat()); svg.setDocumentHeight(h.toFloat()); svg.renderToCanvas(canvas)
            out.asImageBitmap()
        }.onFailure { e ->
            android.util.Log.w("NativeSvg", "SVG render failed: ${e.message}")
        }
    }
    val bmp = result.getOrNull()
    val err = result.exceptionOrNull()?.message?.take(80)
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text("SVG Native (Offline)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            if (bmp != null) Image(bitmap = bmp, contentDescription = "Diagram SVG", modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 340.dp))
            else Text(if (err.isNullOrBlank()) "Gagal merender SVG." else "Gagal merender SVG: $err", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DiagramWebBlock(kind: String, source: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text(if (kind == "mermaid") "Diagram Mermaid" else "Grafik Data", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(6.dp))
            val sanitized = source.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val html = if (kind == "mermaid") {
                """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <script src="https://cdn.jsdelivr.net/npm/mermaid@10/dist/mermaid.min.js" onerror="document.getElementById('fb').style.display='block';document.getElementById('mm').style.display='none'"></script>
                </head><body style="margin:0;padding:4px;background:transparent">
                <div id="mm" class="mermaid">$sanitized</div>
                <pre id="fb" style="display:none;white-space:pre-wrap;font-family:monospace;font-size:12px;color:#333">$sanitized</pre>
                <script>if(window.mermaid){mermaid.initialize({startOnLoad:true,theme:'default'});}</script>
                </body></html>""".trimIndent()
            } else {
                """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;padding:4px;font-family:sans-serif;background:transparent">
                <div id="chart"></div>
                <pre id="fb" style="display:none;white-space:pre-wrap;font-family:monospace;font-size:12px;color:#333">$sanitized</pre>
                <script>
                (function(){
                  try {
                    var cfg = JSON.parse(${org.json.JSONObject.quote(source)});
                    var labels = cfg.labels || (cfg.data && cfg.data.labels) || [];
                    var ds = (cfg.datasets && cfg.datasets[0]) || (cfg.data && cfg.data.datasets && cfg.data.datasets[0]) || null;
                    var vals = (ds && ds.data) || cfg.values || cfg.data || [];
                    if (!Array.isArray(vals) || vals.length === 0) throw new Error('empty');
                    var nums = vals.map(function(v){ return Number(v) || 0; });
                    var max = Math.max.apply(null, nums.concat([1]));
                    var w = 320, h = 170, padL = 34, padB = 26, padT = 14, padR = 10;
                    var cw = w - padL - padR, ch = h - padT - padB;
                    var isLine = (cfg.type || '').toLowerCase() === 'line';
                    var svg = '<svg viewBox="0 0 '+w+' '+h+'" style="width:100%;height:auto">';
                    svg += '<line x1="'+padL+'" y1="'+(padT+ch)+'" x2="'+(w-padR)+'" y2="'+(padT+ch)+'" stroke="#cbd5e1"/>';
                    svg += '<line x1="'+padL+'" y1="'+padT+'" x2="'+padL+'" y2="'+(padT+ch)+'" stroke="#cbd5e1"/>';
                    if (isLine) {
                      var pts = nums.map(function(v,i){
                        var x = padL + (nums.length===1 ? cw/2 : (i/(nums.length-1))*cw);
                        var y = padT + ch - (v/max)*ch;
                        return x.toFixed(1)+','+y.toFixed(1);
                      }).join(' ');
                      svg += '<polyline fill="none" stroke="#2563eb" stroke-width="2.5" points="'+pts+'"/>';
                      nums.forEach(function(v,i){
                        var x = padL + (nums.length===1 ? cw/2 : (i/(nums.length-1))*cw);
                        var y = padT + ch - (v/max)*ch;
                        svg += '<circle cx="'+x.toFixed(1)+'" cy="'+y.toFixed(1)+'" r="3" fill="#2563eb"/>';
                      });
                    } else {
                      var bw = Math.max(8, (cw / nums.length) * 0.65);
                      var step = cw / nums.length;
                      nums.forEach(function(v,i){
                        var bh = (v/max)*ch;
                        var x = padL + i*step + (step-bw)/2;
                        var y = padT + ch - bh;
                        svg += '<rect x="'+x.toFixed(1)+'" y="'+y.toFixed(1)+'" width="'+bw.toFixed(1)+'" height="'+bh.toFixed(1)+'" rx="3" fill="#2563eb"/>';
                      });
                    }
                    labels.forEach(function(lb,i){
                      if (i < nums.length) {
                        var x = padL + (isLine ? (nums.length===1?cw/2:(i/(nums.length-1))*cw) : (i+0.5)*(cw/nums.length));
                        svg += '<text x="'+x.toFixed(1)+'" y="'+(h-8)+'" font-size="9" text-anchor="middle" fill="#64748b">'+String(lb).slice(0,8)+'</text>';
                      }
                    });
                    svg += '</svg>';
                    document.getElementById('chart').innerHTML = svg;
                  } catch (e) {
                    document.getElementById('fb').style.display = 'block';
                  }
                })();
                </script></body></html>""".trimIndent()
            }
            AndroidView(
                factory = { ctx -> WebView(ctx).apply { settings.javaScriptEnabled = true; setBackgroundColor(android.graphics.Color.TRANSPARENT); loadDataWithBaseURL("https://localhost", html, "text/html", "utf-8", null) } },
                update = { wv -> wv.loadDataWithBaseURL("https://localhost", html, "text/html", "utf-8", null) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 280.dp)
            )
        }
    }
}

// ==============================================================================
// FULL MARKDOWN RENDERER (Tables, Links, Quotes, Checklists, Numbered Lists, Math, Rules, Inline Images, SelectionContainer)
// ==============================================================================

private sealed interface MdBlock {
    data class Prose(val text: String) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Math(val tex: String) : MdBlock
    data class MdImage(val url: String, val alt: String) : MdBlock
    object Rule : MdBlock
}

private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
private val MD_IMG = Regex("""!\[([^\]\n]*)\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)""")
private val URL_RE = Regex("https?://[^\\s)\\]>\"']+")
private val NUM_LIST = Regex("^\\d+[.)] ")

private fun parseCells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

private fun parseMarkdownBlocks(src: String): List<MdBlock> {
    val rawBlocks = ArrayList<MdBlock>()
    val lines = src.replace("\r\n", "\n").split('\n')
    val prose = StringBuilder()
    fun flush() { if (prose.isNotBlank()) rawBlocks.add(MdBlock.Prose(prose.toString().trimEnd())); prose.clear() }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val t = line.trimStart()
        when {
            t.startsWith("```") -> {
                flush()
                val lang = t.removePrefix("```").trim().substringBefore(' ')
                val code = StringBuilder(); i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) { code.append(lines[i]).append('\n'); i++ }
                rawBlocks.add(MdBlock.Code(lang, code.toString().trimEnd('\n')))
                i++
            }
            t.startsWith("$$") -> {
                flush()
                val rest = t.removePrefix("$$")
                if (rest.trimEnd().endsWith("$$") && rest.isNotBlank()) {
                    rawBlocks.add(MdBlock.Math(rest.trimEnd().removeSuffix("$$").trim())); i++
                } else {
                    val tex = StringBuilder(rest); i++
                    while (i < lines.size && !lines[i].trimEnd().endsWith("$$")) { tex.append('\n').append(lines[i]); i++ }
                    if (i < lines.size) tex.append('\n').append(lines[i].trimEnd().removeSuffix("$$"))
                    rawBlocks.add(MdBlock.Math(tex.toString().trim())); i++
                }
            }
            t.startsWith("|") && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) -> {
                flush()
                val header = parseCells(t); i += 2
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) { rows.add(parseCells(lines[i])); i++ }
                rawBlocks.add(MdBlock.Table(header, rows))
            }
            t.startsWith(">") -> {
                flush()
                val q = StringBuilder()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    q.append(lines[i].trimStart().removePrefix(">").removePrefix(" ")).append('\n'); i++
                }
                rawBlocks.add(MdBlock.Quote(q.toString().trimEnd()))
            }
            t.trim().let { it == "---" || it == "***" || it == "___" } -> { flush(); rawBlocks.add(MdBlock.Rule); i++ }
            else -> { prose.append(line).append('\n'); i++ }
        }
    }
    flush()

    // Pisahkan inline ![alt](url) menjadi blok gambar tersendiri
    val finalOut = ArrayList<MdBlock>()
    rawBlocks.forEach { b ->
        if (b !is MdBlock.Prose || !b.text.contains("![")) { finalOut.add(b); return@forEach }
        var last = 0
        MD_IMG.findAll(b.text).forEach { m ->
            val before = b.text.substring(last, m.range.first).trim()
            if (before.isNotEmpty()) finalOut.add(MdBlock.Prose(before))
            finalOut.add(MdBlock.MdImage(m.groupValues[2], m.groupValues[1]))
            last = m.range.last + 1
        }
        val tail = b.text.substring(last).trim()
        if (tail.isNotEmpty()) finalOut.add(MdBlock.Prose(tail))
    }
    return finalOut
}

private fun buildInline(text: String, codeBg: Color, linkColor: Color): AnnotatedString = buildAnnotatedString {
    val linkStyle = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(buildInline(text.substring(i + 2, end), codeBg, linkColor)) }; i = end + 2 }
                else { append("**"); i += 2 }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) { withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, fontSize = 13.5.sp)) { append(" ${text.substring(i + 1, end)} ") }; i = end + 1 }
                else { append('`'); i++ }
            }
            text[i] == '[' -> {
                val close = text.indexOf("](", i)
                val endP = if (close > i) text.indexOf(')', close + 2) else -1
                if (close > i && endP > close) {
                    val label = text.substring(i + 1, close)
                    val url = text.substring(close + 2, endP)
                    if (url.startsWith("http://") || url.startsWith("https://")) withLink(LinkAnnotation.Url(url, linkStyle)) { append(label) }
                    else append(label)
                    i = endP + 1
                } else { append('['); i++ }
            }
            text.startsWith("http://", i) || text.startsWith("https://", i) -> {
                val m = URL_RE.find(text, i)
                if (m != null && m.range.first == i) {
                    val url = m.value.trimEnd('.', ',', ';', ':')
                    withLink(LinkAnnotation.Url(url, linkStyle)) { append(url) }
                    i += url.length
                } else { append(text[i]); i++ }
            }
            text[i] == '*' && i + 1 < text.length && text[i + 1] != ' ' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) { withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text.substring(i + 1, end)) }; i = end + 1 }
                else { append('*'); i++ }
            }
            else -> { append(text[i]); i++ }
        }
    }
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    autoLoadImages: Boolean = true,
    onPreviewHtml: ((String) -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = MaterialTheme.colorScheme.primary

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Code -> {
                    val lang = block.lang.lowercase()
                    if (lang == "svg" && block.code.contains("<svg")) {
                        NativeSvgBlock(block.code)
                    } else if (lang == "mermaid" || lang == "chart") {
                        DiagramWebBlock(lang, block.code)
                    } else {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CodeBg)) {
                            Row(Modifier.fillMaxWidth().background(CodeHeader).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(block.lang.ifBlank { "kode" }, color = CodeText.copy(alpha = 0.75f), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                if (lang in setOf("html", "htm") && onPreviewHtml != null) {
                                    TextButton(onClick = { onPreviewHtml(block.code) }) {
                                        Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(14.dp), tint = CodeText)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Pratinjau", color = CodeText, fontSize = 11.5.sp)
                                    }
                                }
                                IconButton(onClick = { clipboard.setText(AnnotatedString(block.code)) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Outlined.ContentCopy, "Salin kode", Modifier.size(15.dp), tint = CodeText.copy(alpha = 0.8f))
                                }
                            }
                            SelectionContainer {
                                Text(
                                    block.code, color = CodeText, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)
                                )
                            }
                        }
                    }
                }
                is MdBlock.Table -> {
                    val cols = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
                    val widths = (0 until cols).map { c ->
                        val longest = (listOf(block.header) + block.rows).maxOfOrNull { r -> r.getOrNull(c)?.length ?: 0 } ?: 0
                        (longest * 7.5f + 24f).coerceIn(80f, 230f).dp
                    }
                    val border = MaterialTheme.colorScheme.outlineVariant
                    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        Column(Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, border, RoundedCornerShape(10.dp))) {
                            Row(Modifier.background(codeBg)) {
                                (0 until cols).forEach { c ->
                                    Text(buildInline(block.header.getOrNull(c).orEmpty(), codeBg, linkColor), Modifier.width(widths[c]).padding(horizontal = 10.dp, vertical = 8.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                }
                            }
                            block.rows.forEach { r ->
                                HorizontalDivider(color = border)
                                Row {
                                    (0 until cols).forEach { c ->
                                        Text(buildInline(r.getOrNull(c).orEmpty(), codeBg, linkColor), Modifier.width(widths[c]).padding(horizontal = 10.dp, vertical = 7.dp), fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                is MdBlock.Quote -> {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)))
                        Spacer(Modifier.width(10.dp))
                        StyledProse(block.text, codeBg, linkColor, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
                    }
                }
                is MdBlock.Math -> {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(codeBg).padding(10.dp)) {
                        Text("rumus", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SelectionContainer {
                            Text(block.tex, fontFamily = FontFamily.Monospace, fontSize = 13.sp, softWrap = false, modifier = Modifier.horizontalScroll(rememberScrollState()))
                        }
                    }
                }
                is MdBlock.MdImage -> LocalImageCard(pathOrUrl = block.url, title = block.alt.ifBlank { "Gambar" }, autoLoadRemote = autoLoadImages)
                MdBlock.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                is MdBlock.Prose -> StyledProse(block.text, codeBg, linkColor, MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun StyledProse(src: String, codeBg: Color, linkColor: Color, color: Color, modifier: Modifier = Modifier) {
    val styled = remember(src, codeBg, linkColor) {
        buildAnnotatedString {
            src.split('\n').forEachIndexed { idx, raw ->
                if (idx > 0) append('\n')
                val t = raw.trimEnd()
                val trimmed = t.trimStart()
                val indent = t.length - trimmed.length
                when {
                    t.startsWith("### ") -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp)) { append(buildInline(t.removePrefix("### "), codeBg, linkColor)) }
                    t.startsWith("## ") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.5.sp)) { append(buildInline(t.removePrefix("## "), codeBg, linkColor)) }
                    t.startsWith("# ") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 19.sp)) { append(buildInline(t.removePrefix("# "), codeBg, linkColor)) }
                    trimmed.startsWith("- [ ] ") -> { append(" ".repeat(indent / 2)); append("☐ "); append(buildInline(trimmed.drop(6), codeBg, linkColor)) }
                    trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> { append(" ".repeat(indent / 2)); append("☑ "); append(buildInline(trimmed.drop(6), codeBg, linkColor)) }
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                        append(" ".repeat(indent / 2)); append(if (indent >= 2) "◦ " else "• "); append(buildInline(trimmed.drop(2), codeBg, linkColor))
                    }
                    NUM_LIST.containsMatchIn(trimmed) -> {
                        val num = trimmed.substringBefore(' ')
                        append(" ".repeat(indent / 2))
                        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(num) }
                        append(" "); append(buildInline(trimmed.substringAfter(' '), codeBg, linkColor))
                    }
                    else -> append(buildInline(t, codeBg, linkColor))
                }
            }
        }
    }
    SelectionContainer(modifier) {
        Text(styled, color = color, fontSize = 15.sp, lineHeight = 23.sp)
    }
}
