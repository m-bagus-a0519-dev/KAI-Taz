package com.kaitaz.app.tools

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.kaitaz.app.data.remote.await
import com.kaitaz.app.data.secure.ApiKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class JsToolResult(val output: String, val error: Boolean, val ms: Long, val httpCalls: Int)

/**
 * Menjalankan alat JavaScript buatan pengguna di WebView tersembunyi (Web Worker per eksekusi).
 * app.http hanya boleh ke domain yang terdaftar di alat itu — dicek di sini (Kotlin), bukan di skrip.
 */
class JsToolRunner(private val context: Context, private val secrets: ApiKeyStore) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webView: WebView? = null
    private var ready: CompletableDeferred<Unit>? = null
    private val seq = AtomicInteger(0)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val decimalJs: String by lazy {
        runCatching { context.assets.open("sandbox/decimal.js").bufferedReader().use { it.readText() } }.getOrDefault("")
    }

    private class Job(val def: ToolDef, val allowLocal: Boolean, val result: CompletableDeferred<String>) {
        val httpCount = AtomicInteger(0)
    }

    inner class Bridge {
        @JavascriptInterface
        fun http(jobId: String, rid: Int, reqJson: String) {
            val job = jobs[jobId] ?: return
            scope.launch {
                val res = doHttp(job, reqJson)
                withContext(Dispatchers.Main) {
                    webView?.evaluateJavascript("httpDone(${JsonPrimitive(jobId)}, $rid, $res)", null)
                }
            }
        }

        @JavascriptInterface
        fun done(jobId: String, json: String) {
            jobs.remove(jobId)?.result?.complete(json)
        }
    }

    private suspend fun doHttp(job: Job, reqJson: String): String {
        fun err(msg: String) = buildJsonObject { put("error", msg) }.toString()
        if (job.httpCount.incrementAndGet() > MAX_HTTP) return err("Batas $MAX_HTTP permintaan per eksekusi tercapai")
        return try {
            val o = Json.parseToJsonElement(reqJson).jsonObject
            val method = (o["method"] as? JsonPrimitive)?.contentOrNull?.uppercase() ?: "GET"
            val url = (o["url"] as? JsonPrimitive)?.contentOrNull ?: return err("URL kosong")
            if (!url.startsWith("https://") && !url.startsWith("http://")) return err("Hanya http/https")
            val host = url.toHttpUrlOrNull()?.host ?: return err("URL tidak valid")
            val rb = Request.Builder().url(url)
            if (!hostAllowed(host, job.def.domains)) return err("Domain $host tidak diizinkan untuk alat ini. Tambahkan di daftar domain alat (atau * untuk semua).")
            NetGuard.checkUrl(url, job.allowLocal)
            val headers = (o["headers"] as? JsonObject).orEmpty()
            var type = "application/json"
            headers.forEach { (k, v) ->
                val value = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
                if (k.equals("content-type", true)) type = value
                if (value.any { it == '\n' || it == '\r' }) return err("Header $k tidak valid")
                rb.header(k, value)
            }
            val body = (o["body"] as? JsonPrimitive)?.contentOrNull
            if (body != null && body.length > 1_000_000) return err("Body terlalu besar (maks 1 MB)")
            val needsBody = method in setOf("POST", "PUT", "PATCH")
            rb.method(method, if (body != null && method != "GET") body.toRequestBody(type.toMediaTypeOrNull()) else if (needsBody) ByteArray(0).toRequestBody(null) else null)
            http.await(rb.build()) { res ->
                val full = res.body?.string().orEmpty(); val cut = full.length > 2_000_000; val text = full.take(2_000_000)
                buildJsonObject {
                    put("status", res.code)
                    putJsonObject("headers") { listOf("content-type", "location", "link", "etag", "retry-after", "x-total-count").forEach { n -> res.header(n)?.let { put(n, it) } } }
                    put("text", text)
                    put("truncated", cut)
                }.toString()
            }
        } catch (e: Exception) {
            err(e.message ?: e.javaClass.simpleName)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun ensureWebView(): WebView = withContext(Dispatchers.Main) {
        webView?.let { wv -> ready?.await(); return@withContext wv }
        val r = CompletableDeferred<Unit>()
        ready = r
        val wv = WebView(context.applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            addJavascriptInterface(Bridge(), "KaiHost")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (request.url.scheme == "blob" || request.url.scheme == "data") null
                    else WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun onPageFinished(view: WebView, url: String?) { r.complete(Unit) }

                // Skrip menghabiskan memori: buat WebView baru di pemakaian berikutnya, jangan biarkan app ikut mati.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    view.destroy(); webView = null; ready = null
                    jobs.keys.toList().forEach { k -> jobs.remove(k)?.result?.complete("{\"ok\":false,\"error\":\"Skrip menghabiskan memori\"}") }
                    return true
                }
            }
        }
        val html = context.assets.open("tools/runner.html").bufferedReader().use { it.readText() }
        wv.loadDataWithBaseURL("https://tools.kaitaz.invalid/", html, "text/html", "utf-8", null)
        webView = wv
        if (withTimeoutOrNull(10_000) { r.await() } == null) { wv.destroy(); webView = null; ready = null; error("WebView tidak siap") }
        wv
    }

    /** Jalankan alat JS. args = isian dari model. */
    suspend fun run(def: ToolDef, args: JsonObject, allowLocal: Boolean = false, timeoutMs: Long = 30_000): JsToolResult {
        val start = System.currentTimeMillis()
        val wv = try { ensureWebView() } catch (e: Exception) {
            Log.w("JsToolRunner", "WebView gagal", e)
            return JsToolResult("Error: runner alat tidak bisa dibuat (${e.message})", true, 0, 0)
        }
        val id = "j" + seq.incrementAndGet()
        val job = Job(def, allowLocal, CompletableDeferred())
        jobs[id] = job
        // Hanya rahasia yang disebut namanya di kode yang diberikan ke skrip.
        val needed = SECRET_REF.findAll(def.code).map { it.groupValues[1] }.toSet()
        val secretJson = buildJsonObject { needed.forEach { n -> secrets.getSecret(n)?.let { put(n, it) } } }
        val call = "startJob(${JsonPrimitive(id)}, ${JsonPrimitive(def.code)}, $args, $secretJson, ${JsonPrimitive(decimalJs)})"
        withContext(Dispatchers.Main) { wv.evaluateJavascript(call, null) }
        val raw = try { withTimeoutOrNull(timeoutMs) { job.result.await() } } catch (e: CancellationException) {
            jobs.remove(id); withContext(NonCancellable + Dispatchers.Main) { webView?.evaluateJavascript("killJob(${JsonPrimitive(id)})", null) }; throw e
        }
        val ms = System.currentTimeMillis() - start
        if (raw == null) {
            jobs.remove(id)
            withContext(Dispatchers.Main) { webView?.evaluateJavascript("killJob(${JsonPrimitive(id)})", null) }
            return JsToolResult("Error: waktu habis (${timeoutMs / 1000} detik)", true, ms, job.httpCount.get())
        }
        return format(raw, ms, job.httpCount.get())
    }

    fun release() {
        scope.launch(Dispatchers.Main) {
            webView?.destroy()
            webView = null
            ready = null
        }
    }

    companion object {
        private val SECRET_REF = Regex("app\\.secret\\(\\s*[\"'`]([A-Za-z0-9_]+)[\"'`]")
        private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).followRedirects(true).build()

        /** "contoh.com", "*.contoh.com", atau "*" (semua). */
        fun hostAllowed(host: String, patterns: Collection<String>): Boolean {
            val h = host.lowercase().trimEnd('.')
            return patterns.any { raw ->
                val p = raw.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':')
                when { p.isEmpty() -> false; p == "*" -> true; p.startsWith("*.") -> h.endsWith(p.drop(1)) || h == p.drop(2); else -> h == p }
            }
        }
        const val MAX_HTTP = 10
        const val MAX_CHARS = 8000

        /** Ubah hasil worker {ok, value, error, logs} jadi teks untuk model & UI. Murni (diuji). */
        fun format(raw: String, ms: Long, http: Int): JsToolResult {
            val o = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return JsToolResult(raw.take(MAX_CHARS), true, ms, http)
            val ok = (o["ok"] as? JsonPrimitive)?.booleanOrNull ?: false
            val logs = runCatching { o["logs"]!!.jsonArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.getOrDefault(emptyList())
            val text = buildString {
                if (ok) append((o["value"] as? JsonPrimitive)?.contentOrNull ?: "(selesai tanpa nilai kembali)")
                else {
                    append("Error: ").append((o["error"] as? JsonPrimitive)?.contentOrNull ?: "tidak diketahui")
                }
                if (logs.isNotEmpty()) append("\n\nLog:\n").append(logs.joinToString("\n"))
            }
            val clipped = if (text.length > MAX_CHARS) text.take(MAX_CHARS) + "\n…(dipotong)" else text
            val n = (o["http"] as? JsonPrimitive)?.intOrNull ?: http
            return JsToolResult(clipped, !ok, ms, n)
        }
    }
}
