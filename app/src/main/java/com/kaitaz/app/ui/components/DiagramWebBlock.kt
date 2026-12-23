package com.kaitaz.app.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.coroutines.resume

private const val ASSETS = "https://assets.kaitaz.invalid/"
private val LIBS = setOf("chart.umd.min.js", "mermaid.min.js", "kai-visual.js")

/** Halaman satu grafik/diagram. Data dikirim sebagai base64 supaya isinya tidak bisa menyisipkan script. */
private fun visualHtml(kind: String, source: String, dark: Boolean, full: Boolean): String {
    val b64 = Base64.encodeToString(source.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    val chart = kind == "chart"
    val viewport = if (full) "width=device-width, initial-scale=1, maximum-scale=8, user-scalable=yes" else "width=device-width, initial-scale=1, user-scalable=no"
    val body = if (chart) """<div style="position:relative;width:100%;height:${if (full) "92vh" else "100vh"}"><canvas id="c"></canvas></div>""" else """<div id="root" style="padding:4px 0"></div>"""
    val script = if (chart) """
        try { window.__chart = KaiVisual.renderChart(document.getElementById('c'), JSON.parse(KaiVisual.decodeB64(B64)), DARK); }
        catch (e) { window.__error = String(e && e.message || e); }
        window.__done = true;
        window.__prepPng = function () { window.__png = window.__chart ? window.__chart.toBase64Image('image/png', 1) : ''; };
    """ else """
        KaiVisual.renderMermaid(document.getElementById('root'), KaiVisual.decodeB64(B64), DARK)
          .catch(function (e) { window.__error = String(e && e.message || e); }).then(function () { window.__done = true; });
        window.__prepPng = function () {
          var svg = document.querySelector('#root svg'); window.__png = null;
          if (!svg) { window.__png = ''; return; }
          KaiVisual.svgToPng(svg, DARK, 2).then(function (u) { window.__png = u; }).catch(function () { window.__png = ''; });
        };
    """
    return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="$viewport">
<style>html,body{margin:0;background:transparent;color:${if (dark) "#E3E4E8" else "#1A1C1E"};font:14px sans-serif;overflow:${if (full) "auto" else "hidden"}}</style></head><body>$body
<script src="${ASSETS}${if (chart) "chart.umd.min.js" else "mermaid.min.js"}"></script><script src="${ASSETS}kai-visual.js"></script>
<script>var B64 = "$b64"; var DARK = $dark;
if (!window.KaiVisual) { window.__error = 'Library grafik gagal dimuat'; window.__done = true; } else { $script }</script></body></html>"""
}

/** WebView terkunci: hanya library dari aset app yang boleh dimuat, tanpa internet dan tanpa jembatan ke Android. */
@SuppressLint("SetJavaScriptEnabled")
private fun lockedWebView(context: Context, zoom: Boolean, onGone: () -> Unit): WebView = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    settings.javaScriptEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setSupportZoom(zoom); settings.builtInZoomControls = zoom; settings.displayZoomControls = false
    isVerticalScrollBarEnabled = zoom
    webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val u = request.url
            // Halaman utama dimuat sebagai data: oleh loadDataWithBaseURL; memblokirnya membuat diagram kosong.
            if (u.scheme == "data" || u.scheme == "blob" || u.scheme == "about") return null
            val name = u.lastPathSegment.orEmpty()
            if (u.toString().startsWith(ASSETS) && name in LIBS) return WebResourceResponse("application/javascript", "utf-8", context.applicationContext.assets.open("web/lib/$name"))
            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { onGone(); return true }
    }
}

private suspend fun WebView.evalString(js: String): String? = suspendCancellableCoroutine { cont ->
    evaluateJavascript(js) { raw ->
        val v = runCatching { (Json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull }.getOrNull()
        if (cont.isActive) cont.resume(v)
    }
}

private suspend fun WebView.sharePng(context: Context, name: String) {
    evaluateJavascript("window.__prepPng && window.__prepPng()", null)
    var url: String? = null
    for (i in 0 until 60) {
        delay(100)
        val v = evalString("window.__png == null ? '' : ('P:' + window.__png)")
        if (!v.isNullOrEmpty()) { url = v.removePrefix("P:"); break }
    }
    if (url == null || !url.startsWith("data:image/png;base64,")) return
    val dir = File(context.filesDir, "exports").apply { mkdirs() }
    shareMediaFile(context, File(dir, name).apply { writeBytes(Base64.decode(url.substringAfter(','), Base64.DEFAULT)) }, "image/png")
}

fun shareMediaFile(ctx: Context, file: File, mime: String) {
    if (!file.exists()) return
    runCatching {
        val dir = File(ctx.filesDir, "exports").apply { mkdirs() }
        val dest = if (file.parentFile == dir) file else file.copyTo(File(dir, file.name), overwrite = true)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", dest)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Bagikan"))
    }
}

/** Grafik (Chart.js) atau diagram (Mermaid) offline. closed = false berarti bloknya masih ditulis model. */
@Composable
fun DiagramWebBlock(kind: String, source: String, modifier: Modifier = Modifier, closed: Boolean = true) {
    val chart = kind == "chart"; val label = if (chart) "Grafik" else "Diagram"
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    var height by remember(source) { mutableIntStateOf(if (chart) 280 else 160) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var loading by remember(source, dark) { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var full by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }

    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = modifier.fillMaxWidth()) {
        if (!closed) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                Text("Menyiapkan ${label.lowercase()}…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Surface
        }
        Column(Modifier.fillMaxWidth()) {
            if (error == null) Box(Modifier.fillMaxWidth().height(height.dp).padding(horizontal = 6.dp)) {
                key(source, dark) {
                    AndroidView(
                        factory = { ctx ->
                            lockedWebView(ctx, zoom = false) { error = "Penampil berhenti (memori habis)"; webView = null }.also { wv ->
                                webView = wv; wv.loadDataWithBaseURL(ASSETS, visualHtml(kind, source, dark, false), "text/html", "utf-8", null)
                            }
                        },
                        modifier = Modifier.fillMaxSize(), onReset = null,
                        onRelease = { wv -> if (webView === wv) webView = null; wv.destroy() }
                    )
                }
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), strokeWidth = 2.dp)
            } else Column(Modifier.padding(12.dp)) {
                Text("$label gagal digambar", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Text(error.orEmpty().take(300), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Salin error ini ke chat agar AI memperbaikinya.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (error == null) {
                    TextButton(onClick = { full = true }) { Icon(Icons.Outlined.Fullscreen, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Layar penuh", fontSize = 12.sp) }
                    TextButton(onClick = { webView?.let { wv -> scope.launch { wv.sharePng(context, "kaitaz_${label.lowercase()}_${System.currentTimeMillis()}.png") } } }) { Icon(Icons.Outlined.Share, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text("PNG", fontSize = 12.sp) }
                }
                TextButton(onClick = { showSource = !showSource }) { Text(if (showSource) "Tutup kode" else "Lihat kode", fontSize = 12.sp) }
            }
            if (showSource) SelectionContainer { Text(source, fontFamily = FontFamily.Monospace, fontSize = 12.sp, softWrap = false, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) }
        }
    }

    LaunchedEffect(webView) {
        val wv = webView ?: return@LaunchedEffect
        repeat(80) {
            delay(120)
            val r = wv.evalString("(function(){if(!window.__done)return '';if(window.__error)return 'E:'+window.__error;var r=document.getElementById('root');return String(r?r.scrollHeight:0)})()")
            if (!r.isNullOrEmpty()) {
                loading = false
                if (r.startsWith("E:")) error = r.removePrefix("E:") else if (!chart) r.toIntOrNull()?.takeIf { it > 0 }?.let { height = (it + 8).coerceIn(80, 1400) }
                return@LaunchedEffect
            }
        }
        loading = false; error = "Waktu menggambar habis"
    }

    if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { full = false }) { Icon(Icons.Outlined.Close, "Tutup") }
                    Text(if (chart) "Grafik" else "Diagram · cubit untuk perbesar", fontSize = 15.sp)
                }
                AndroidView(
                    factory = { ctx -> lockedWebView(ctx, zoom = true) { full = false }.also { it.loadDataWithBaseURL(ASSETS, visualHtml(kind, source, dark, true), "text/html", "utf-8", null) } },
                    modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.destroy() }
                )
            }
        }
    }
}
