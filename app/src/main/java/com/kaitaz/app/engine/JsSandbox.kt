package com.kaitaz.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.javascriptengine.EvaluationFailedException
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import com.kaitaz.app.domain.JsWrapper
import com.kaitaz.app.tools.NetGuard
import kotlinx.coroutines.*
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class JsResult(val output: String, val error: Boolean, val ms: Long)

class JsSandbox(private val context: Context) {
    private val mutex = Mutex()
    private var sandbox: JavaScriptSandbox? = null
    private val httpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    val nativeSupported: Boolean by lazy { runCatching { JavaScriptSandbox.isSupported() }.getOrDefault(false) }

    private suspend fun obtain(): JavaScriptSandbox {
        sandbox?.let { return it }
        return JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).await().also { sandbox = it }
    }

    suspend fun run(code: String, attachments: Map<String, String>, timeoutMs: Long = 15_000, maxOutput: Int = 16_000, allowInternet: Boolean = false, allowLocalNet: Boolean = false): JsResult {
        val r = exec(code, attachments, timeoutMs, allowInternet, allowLocalNet)
        if (r.raw == null) return JsResult(r.error ?: "Error", true, r.ms)
        val (text, isErr) = JsWrapper.format(r.raw, maxOutput)
        return JsResult(text, isErr, r.ms)
    }

    suspend fun value(code: String, timeoutMs: Long = 15_000): Pair<String?, String?> {
        val r = exec(code, emptyMap(), timeoutMs, false, false)
        val raw = r.raw ?: return null to (r.error ?: "Error")
        val o = runCatching { Json.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: return raw to null
        fun f(k: String) = (o[k] as? JsonPrimitive)?.let { if (it.isString) it.content else if (it.toString() == "null") null else it.toString() }
        f("error")?.let { return null to it }
        return (f("value") ?: f("out").orEmpty()) to null
    }

    private class Exec(val raw: String?, val error: String?, val ms: Long, val dead: Boolean = false)
    private val decimalJs: String by lazy { runCatching { context.assets.open("sandbox/decimal.js").bufferedReader().use { it.readText() } }.getOrDefault("") }
    private var idleClose: Job? = null
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private suspend fun exec(code: String, attachments: Map<String, String>, timeoutMs: Long, allowInternet: Boolean, allowLocalNet: Boolean): Exec {
        // WebView hanya untuk dua keperluan: kode yang memakai httpGet, dan HP yang WebView-nya belum punya sandbox.
        if ((allowInternet && code.contains("httpGet")) || !nativeSupported) return execWebView(code, attachments, timeoutMs, allowInternet, allowLocalNet)
        val first = execOnce(code, attachments, timeoutMs)
        if (!first.dead) return first
        val second = execOnce(code, attachments, timeoutMs)
        return if (second.dead) Exec(null, "Error: sandbox berhenti dua kali. Tutup lalu buka app, atau perbarui Android System WebView.", second.ms) else second
    }

    private suspend fun execOnce(code: String, attachments: Map<String, String>, timeoutMs: Long): Exec = mutex.withLock {
        val start = System.currentTimeMillis()
        fun ms() = System.currentTimeMillis() - start
        var isolate: JavaScriptIsolate? = null
        idleClose?.cancel()
        try {
            val sb = withTimeoutOrNull(10_000) { withContext(Dispatchers.Main) { obtain() } } ?: run { reset(); return@withLock Exec(null, "Error: sandbox tidak merespons.", ms(), dead = true) }
            isolate = if (sb.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) {
                sb.createIsolate(IsolateStartupParameters().apply { maxHeapSizeBytes = 128L * 1024 * 1024 })
            } else sb.createIsolate()
            val iso = isolate
            // Tanpa fitur ini, kode + lampiran dibatasi ±1 MB (batas Binder); melewatinya mematikan sandbox.
            val att = if (sb.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) attachments else trimAttachments(attachments, 150_000)
            val raw = withTimeoutOrNull(timeoutMs) {
                if (decimalJs.isNotEmpty() && code.contains("Decimal")) iso.evaluateJavaScriptAsync(decimalJs).await()
                iso.evaluateJavaScriptAsync(JsWrapper.wrap(code, att)).await()
            }
            if (raw == null) { reset(); return@withLock Exec(null, "Error: waktu habis (${timeoutMs / 1000} detik). Kemungkinan perulangan tanpa akhir.", ms()) }
            Exec(raw, null, ms())
        } catch (e: CancellationException) {
            reset(); throw e // Stop ditekan: matikan juga kode yang sedang berjalan
        } catch (e: MemoryLimitExceededException) {
            reset(); Exec(null, "Error: memori sandbox habis (maks 128 MB). Kurangi ukuran data atau proses bertahap.", ms())
        } catch (e: EvaluationResultSizeLimitExceededException) {
            Exec(null, "Error: keluaran terlalu besar. Cetak ringkasannya saja.", ms())
        } catch (e: EvaluationFailedException) {
            Exec(null, "Error: ${e.message ?: "kode gagal dijalankan"}", ms())
        } catch (e: Exception) { // SandboxDead, IsolateTerminated, koneksi putus: layak dicoba ulang dengan sandbox baru
            reset(); Exec(null, "Error: sandbox berhenti (${e.message ?: e.javaClass.simpleName}).", ms(), dead = true)
        } finally {
            runCatching { isolate?.close() }
            idleClose = idleScope.launch { delay(120_000); mutex.withLock { reset() } }
        }
    }

    private fun trimAttachments(a: Map<String, String>, maxChars: Int): Map<String, String> {
        var left = maxChars; val out = LinkedHashMap<String, String>()
        for ((k, v) in a) { if (left <= 0) break; out[k] = if (v.length <= left) v else v.take(left) + "\n…(dipotong: WebView HP ini membatasi ukuran data)"; left -= v.length }
        return out
    }

    private inner class NetBridge(private val allowLocal: Boolean) {
        private var count = 0
        @JavascriptInterface
        fun get(url: String): String {
            if (++count > 10) return "ERROR: batas 10 permintaan HTTP tercapai"
            return runCatching {
                NetGuard.checkUrl(url, allowLocal)
                httpClient.newCall(Request.Builder().url(url).header("User-Agent", "KAI-Taz/1.0").get().build()).execute().use { res ->
                    if (!res.isSuccessful) "HTTP ${res.code}" else res.body?.string().orEmpty().take(50_000)
                }
            }.getOrElse { "ERROR: ${it.message}" }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun execWebView(code: String, attachments: Map<String, String>, timeoutMs: Long, allowInternet: Boolean, allowLocalNet: Boolean): Exec = mutex.withLock {
        val start = System.currentTimeMillis()
        val prelude = if (allowInternet) "globalThis.httpGet = function(u){ return __ktNet.get(String(u)); };\n" else ""
        val wrapped = (if (code.contains("Decimal")) decimalJs + ";\n" else "") + JsWrapper.wrap(prelude + code, attachments)
        val res = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                val ready = CompletableDeferred<Unit>()
                val wv = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true; settings.blockNetworkLoads = true
                    if (allowInternet) addJavascriptInterface(NetBridge(allowLocalNet), "__ktNet")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) { if (!ready.isCompleted) ready.complete(Unit) }
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.url.scheme == "about" || request.url.scheme == "data") return null
                            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }
                    }
                }
                try {
                    wv.loadDataWithBaseURL("about:blank", "<!doctype html><html><body></body></html>", "text/html", "utf-8", null)
                    ready.await()
                    suspendCancellableCoroutine<String?> { cont ->
                        wv.evaluateJavascript(wrapped) { raw ->
                            val decoded = runCatching { (Json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull }.getOrNull()
                            if (cont.isActive) cont.resume(decoded)
                        }
                    }
                } finally { runCatching { wv.destroy() } }
            }
        }
        val ms = System.currentTimeMillis() - start
        if (res == null) Exec(null, "Error: waktu habis (${timeoutMs / 1000} detik).", ms) else Exec(res, null, ms)
    }

    private fun reset() { runCatching { sandbox?.close() }; sandbox = null }
}
