package com.kaitaz.app.tools


import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import com.kaitaz.app.data.remote.await
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Klien MCP lewat Streamable HTTP, mendukung dua era protokol:
 * - Modern (2026-07-28): tanpa sesi, metadata di params._meta + header Mcp-Method/Mcp-Name.
 * - Lama (2025-03-26 … 2025-11-25): handshake initialize, header Mcp-Session-Id.
 * Mode dideteksi otomatis: coba modern dulu, lalu jatuh ke initialize bila server tidak mengenalnya.
 * Server MCP lewat stdio (program lokal) tidak bisa dipakai di Android.
 */
class McpClient(private val url: String, private val token: String?, private val allowLocal: Boolean = false) {

    init { if (url.toHttpUrlOrNull() == null) throw IOException("URL server MCP tidak valid") }
    private val ids = AtomicInteger(0)
    private val lock = Mutex()
    private var mode: String? = null          // "modern" | "legacy"
    private var legacyVersion = LEGACY_VERSION
    private var sessionId: String? = null
    var serverName: String? = null
        private set

    class McpError(val code: Int?, msg: String, val modern: Boolean) : IOException(msg)

    data class Reply(val status: Int, val result: JsonObject?, val error: JsonObject?, val sessionId: String?)

    private fun meta() = buildJsonObject {
        put("io.modelcontextprotocol/protocolVersion", MODERN_VERSION)
        putJsonObject("io.modelcontextprotocol/clientInfo") { put("name", "KAI Taz"); put("version", "1.2.0") }
        putJsonObject("io.modelcontextprotocol/clientCapabilities") { }
    }

    private suspend fun post(method: String, params: JsonObject?, modern: Boolean, extraHeaders: Map<String, String> = emptyMap(), notification: Boolean = false): Reply {
        val id = if (notification) null else ids.incrementAndGet()
        val p = if (modern) JsonObject((params ?: JsonObject(emptyMap())) + ("_meta" to meta())) else params
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            if (id != null) put("id", id)
            put("method", method)
            if (p != null) put("params", p)
        }.toString()
        val rb = Request.Builder().url(url)
            .header("Accept", "application/json, text/event-stream")
            .post(body.toRequestBody("application/json".toMediaType()))
        if (!token.isNullOrBlank()) rb.header("Authorization", "Bearer $token")
        if (modern) {
            rb.header("MCP-Protocol-Version", MODERN_VERSION)
            rb.header("Mcp-Method", method)
        } else {
            if (method != "initialize") rb.header("MCP-Protocol-Version", legacyVersion)
            sessionId?.let { rb.header("Mcp-Session-Id", it) }
        }
        extraHeaders.forEach { (k, v) -> rb.header(k, v) }
        return http.await(rb.build()) { res ->
            val text = res.body?.string().orEmpty()
            val sid = res.header("Mcp-Session-Id")
            if (res.code == 401 || res.code == 403) throw IOException("Ditolak server MCP (HTTP ${res.code}). Periksa token.")
            if (notification || res.code == 202) return@await Reply(res.code, null, null, sid)
            val msg = parseMessage(text, res.header("Content-Type").orEmpty(), id)
            Reply(res.code, msg?.get("result") as? JsonObject, msg?.get("error") as? JsonObject, sid)
        }
    }

    /** Kirim permintaan; deteksi mode bila belum diketahui. */
    private suspend fun request(method: String, params: JsonObject?, extraHeaders: Map<String, String> = emptyMap()): JsonObject = withContext(Dispatchers.IO) {
        NetGuard.checkUrl(url, allowLocal)
        lock.withLock {
            if (mode == null) detect()
            if (mode == "modern") {
                val r = post(method, params, true, extraHeaders)
                r.error?.let { throw McpError((it["code"] as? JsonPrimitive)?.intOrNull, errText(it), true) }
                if (r.status !in 200..299) throw IOException("HTTP ${r.status} dari server MCP")
                return@withLock r.result ?: throw IOException("Respons MCP kosong")
            }
            var r = post(method, params, false)
            if (r.status == 404 && sessionId != null) { // sesi kedaluwarsa → mulai ulang
                sessionId = null
                initializeLegacy()
                r = post(method, params, false)
            }
            r.error?.let { throw McpError((it["code"] as? JsonPrimitive)?.intOrNull, errText(it), false) }
            if (r.status !in 200..299) throw IOException("HTTP ${r.status} dari server MCP")
            r.result ?: throw IOException("Respons MCP kosong")
        }
    }

    private suspend fun detect() {
        val r = try { post("tools/list", JsonObject(emptyMap()), true) } catch (e: IOException) {
            if (e.message?.contains("Ditolak") == true) throw e
            null
        }
        if (r != null && r.status in 200..299 && r.result != null) { mode = "modern"; return }
        val rpcError: JsonObject? = r?.error
        val code = (rpcError?.get("code") as? JsonPrimitive)?.intOrNull
        // Server modern yang menolak karena alasan lain (bukan versi) → tetap modern, tampilkan error-nya.
        if (rpcError != null && code != null && code in MODERN_ERRORS && !isVersionError(rpcError)) {
            throw McpError(code, errText(rpcError), true)
        }
        // Versi tidak didukung / server lama → handshake initialize.
        if (rpcError != null && isVersionError(rpcError)) {
            val supported = (((rpcError["data"] as? JsonObject)?.get("supported")) as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            supported.filter { it < MODERN_VERSION }.maxOrNull()?.let { legacyVersion = it }
        }
        mode = "legacy"
        initializeLegacy()
    }

    private fun isVersionError(e: JsonObject): Boolean {
        val msg = errText(e).lowercase()
        return (e["data"] as? JsonObject)?.containsKey("supported") == true || msg.contains("protocol version") || msg.contains("unsupported")
    }

    private suspend fun initializeLegacy() {
        val params = buildJsonObject {
            put("protocolVersion", legacyVersion)
            putJsonObject("capabilities") { }
            putJsonObject("clientInfo") { put("name", "KAI Taz"); put("version", "1.2.0") }
        }
        val r = post("initialize", params, false)
        r.error?.let { throw McpError((it["code"] as? JsonPrimitive)?.intOrNull, "Gagal initialize: " + errText(it), false) }
        if (r.status !in 200..299 || r.result == null) {
            throw IOException("Server tidak menjawab sebagai MCP (HTTP ${r.status}). Pastikan URL endpoint MCP benar (mis. …/mcp). Server lama berbasis SSE belum didukung.")
        }
        sessionId = r.sessionId
        (r.result["protocolVersion"] as? JsonPrimitive)?.contentOrNull?.let { legacyVersion = it }
        serverName = ((r.result["serverInfo"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
        try { post("notifications/initialized", null, false, notification = true) } catch (_: IOException) { }
    }

    suspend fun listTools(): List<McpToolInfo> {
        val out = ArrayList<McpToolInfo>()
        var cursor: String? = null
        var pages = 0
        do {
            val params = buildJsonObject { cursor?.let { put("cursor", it) } }
            val res = request("tools/list", params)
            (res["tools"] as? JsonArray).orEmpty().forEach { e ->
                val t = e as? JsonObject ?: return@forEach
                val name = (t["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val schema = (t["inputSchema"] as? JsonObject) ?: JsonObject(mapOf("type" to JsonPrimitive("object")))
                val title = (t["title"] as? JsonPrimitive)?.contentOrNull
                val desc = (t["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                out.add(McpToolInfo(name, listOfNotNull(title, desc.ifBlank { null }).joinToString(" — "), schema.toString()))
            }
            cursor = (res["nextCursor"] as? JsonPrimitive)?.contentOrNull
            pages++
        } while (cursor != null && pages < 10)
        return out
    }

    suspend fun callTool(name: String, args: JsonObject, inputSchema: String): Triple<String, Boolean, List<Pair<String, String>>> {
        val headers = HashMap<String, String>()
        if (mode == "modern" || mode == null) {
            headers["Mcp-Name"] = headerValue(name)
            paramHeaders(inputSchema, args).forEach { (k, v) -> headers["Mcp-Param-$k"] = v }
        }
        val res = request("tools/call", buildJsonObject { put("name", name); put("arguments", args) }, headers)
        if (res.containsKey("inputRequests")) return Triple("Server MCP meminta input tambahan (elicitation/sampling) — belum didukung app ini.", true, emptyList())
        val (text, err) = formatResult(res)
        return Triple(text, err, extractImages(res))
    }

    companion object {
        private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).followRedirects(false).build()
        const val MODERN_VERSION = "2026-07-28"
        const val LEGACY_VERSION = "2025-06-18"
        private val MODERN_ERRORS = setOf(-32020, -32021, -32022, -32601, -32602)
        private val json = Json { ignoreUnknownKeys = true }

        fun errText(e: JsonObject): String = (e["message"] as? JsonPrimitive)?.contentOrNull ?: e.toString()

        /** Ambil pesan JSON-RPC dari JSON biasa atau aliran SSE (cari yang id-nya cocok). Murni (diuji). */
        fun parseMessage(text: String, contentType: String, id: Int?): JsonObject? {
            if (text.isBlank()) return null
            if (!contentType.contains("event-stream") && !text.trimStart().startsWith("data:") && !text.trimStart().startsWith("event:")) {
                return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            }
            val events = ArrayList<String>()
            val cur = StringBuilder()
            text.replace("\r\n", "\n").split('\n').forEach { line ->
                when {
                    line.isEmpty() -> { if (cur.isNotEmpty()) { events.add(cur.toString()); cur.clear() } }
                    line.startsWith("data:") -> { if (cur.isNotEmpty()) cur.append('\n'); cur.append(line.removePrefix("data:").removePrefix(" ")) }
                }
            }
            if (cur.isNotEmpty()) events.add(cur.toString())
            var fallback: JsonObject? = null
            for (ev in events) {
                val o = runCatching { json.parseToJsonElement(ev) as? JsonObject }.getOrNull() ?: continue
                val oid = (o["id"] as? JsonPrimitive)?.intOrNull
                if (id != null && oid == id) return o
                if (o.containsKey("result") || o.containsKey("error")) fallback = o
            }
            return fallback
        }

        /** Hasil tools/call → teks. */
        fun formatResult(res: JsonObject): Pair<String, Boolean> {
            val isError = (res["isError"] as? JsonPrimitive)?.booleanOrNull ?: false
            val parts = (res["content"] as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                when ((c["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text" -> (c["text"] as? JsonPrimitive)?.contentOrNull
                    "resource" -> ((c["resource"] as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull ?: "[resource]"
                    "resource_link" -> "[tautan] " + ((c["uri"] as? JsonPrimitive)?.contentOrNull ?: "")
                    "image" -> "[gambar dari server — ditampilkan ke pengguna]"
                    "audio" -> "[audio dari server tidak ditampilkan]"
                    else -> null
                }
            }
            var text = parts.joinToString("\n\n")
            if (text.isBlank()) text = res["structuredContent"]?.toString() ?: "(hasil kosong)"
            if (text.length > 8000) text = text.take(8000) + "\n…(dipotong)"
            return text to isError
        }

        /** Gambar base64 di hasil tools/call: daftar (mimeType, data). Maks 4. */
        fun extractImages(res: JsonObject): List<Pair<String, String>> =
            (res["content"] as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                if ((c["type"] as? JsonPrimitive)?.contentOrNull != "image") return@mapNotNull null
                val data = (c["data"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                ((c["mimeType"] as? JsonPrimitive)?.contentOrNull ?: "image/png") to data
            }.take(4)

        private fun safeHeader(v: String) = v.isNotEmpty() && v == v.trim() && v.all { it.code in 0x20..0x7e } &&
            !(v.startsWith("=?base64?") && v.endsWith("?="))

        fun headerValue(v: String): String =
            if (safeHeader(v)) v else "=?base64?" + java.util.Base64.getEncoder().encodeToString(v.toByteArray()) + "?="

        /** Parameter yang ditandai x-mcp-header (hanya properti tingkat atas yang didukung). */
        fun paramHeaders(inputSchema: String, args: JsonObject): Map<String, String> {
            val schema = runCatching { json.parseToJsonElement(inputSchema) as? JsonObject }.getOrNull() ?: return emptyMap()
            val props = schema["properties"] as? JsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, String>()
            props.forEach { (k, v) ->
                val h = ((v as? JsonObject)?.get("x-mcp-header") as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val value = args[k] as? JsonPrimitive ?: return@forEach
                if (value.contentOrNull == null) return@forEach
                out[h] = headerValue(value.contentOrNull!!)
            }
            return out
        }

        fun schemaElement(inputSchema: String): JsonElement =
            runCatching { json.parseToJsonElement(inputSchema) }.getOrNull() as? JsonObject
                ?: JsonObject(mapOf("type" to JsonPrimitive("object")))
    }
}
