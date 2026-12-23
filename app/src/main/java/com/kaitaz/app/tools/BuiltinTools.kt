package com.kaitaz.app.tools

import com.kaitaz.app.data.remote.WebSource
import com.kaitaz.app.data.remote.await
import com.kaitaz.app.data.secure.ApiKeyStore
import com.kaitaz.app.domain.FileExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class SearchHit(val title: String, val url: String, val snippet: String)

object WebSearch {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, List<SearchHit>>>()
    private val stagger = Mutex()
    private var lastAt = 0L

    suspend fun search(query: String, count: Int, source: String, keys: ApiKeyStore): List<SearchHit> = withContext(Dispatchers.IO) {
        val ck = "${source}_${count}_${query.trim().lowercase()}"
        val now = System.currentTimeMillis()
        cache[ck]?.let { (ts, h) -> if (now - ts < 10 * 60_000L) return@withContext h }
        stagger.withLock {
            val gap = System.currentTimeMillis() - lastAt
            if (gap in 0..350L) delay(350L - gap)
            lastAt = System.currentTimeMillis()
        }
        val hits = if (source == "tavily") keys.getSecret("TAVILY_API_KEY")?.let { searchTavily(query, count, it) } ?: searchDdg(query, count) else searchDdg(query, count)
        if (hits.isNotEmpty()) cache[ck] = System.currentTimeMillis() to hits
        hits
    }

    private suspend fun searchTavily(query: String, count: Int, apiKey: String): List<SearchHit> {
        val body = """{"api_key":"$apiKey","query":${JsonPrimitive(query)},"max_results":$count}"""
        val req = Request.Builder().url("https://api.tavily.com/search").post(body.toRequestBody("application/json".toMediaType())).build()
        return client.await(req) { res ->
            if (!res.isSuccessful) throw java.io.IOException("Pencarian ditolak (HTTP ${res.code})")
            val o = Json.parseToJsonElement(res.body?.string().orEmpty()) as? JsonObject ?: return@await emptyList()
            (o["results"] as? JsonArray).orEmpty().mapNotNull { el ->
                val r = el as? JsonObject ?: return@mapNotNull null
                val url = (r["url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                SearchHit((r["title"] as? JsonPrimitive)?.contentOrNull ?: url, url, (r["content"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            }
        }
    }

    private suspend fun searchDdg(query: String, count: Int): List<SearchHit> {
        val req = Request.Builder().url("https://html.duckduckgo.com/html/?q=${URLEncoder.encode(query, "UTF-8")}")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36").get().build()
        return client.await(req) { res ->
            if (!res.isSuccessful) throw java.io.IOException("Pencarian ditolak (HTTP ${res.code})")
            val html = res.body?.string().orEmpty()
            val links = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
            val snips = Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
            links.take(count).mapIndexed { i, m ->
                val href = Regex("uddg=([^&]+)").find(m.groupValues[1])?.let { runCatching { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }.getOrNull() } ?: m.groupValues[1]
                SearchHit(clean(m.groupValues[2]), href, snips.getOrNull(i)?.let { clean(it.groupValues[1]) }.orEmpty())
            }
        }
    }

    private fun clean(s: String) = s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace(Regex("\\s+"), " ").trim()
    fun format(hits: List<SearchHit>, query: String): String = if (hits.isEmpty()) "Tidak ditemukan hasil untuk \"$query\"." else hits.mapIndexed { i, h -> "${i + 1}. ${h.title}\n   URL: ${h.url}\n   ${h.snippet}" }.joinToString("\n")
    fun sources(hits: List<SearchHit>): List<WebSource> = hits.map { WebSource(it.url, it.title) }
}

data class PageContent(val url: String, val title: String, val text: String)

object ReadLink {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, PageContent>>()

    suspend fun read(url: String, allowLocal: Boolean, allowPdf: Boolean, maxChars: Int, cacheDir: File, extractor: FileExtractor): PageContent = withContext(Dispatchers.IO) {
        NetGuard.checkUrl(url, allowLocal)
        cache[url]?.let { (ts, p) -> if (System.currentTimeMillis() - ts < 10 * 60_000L) return@withContext p }
        val req = Request.Builder().url(url).header("User-Agent", "KAI-Taz/1.0").get().build()
        client.await(req) { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            val ct = res.header("Content-Type").orEmpty().lowercase()
            val page = if (ct.contains("application/pdf") || url.lowercase().substringBefore('?').endsWith(".pdf")) {
                if (!allowPdf) error("Baca PDF dari link dimatikan di Pengaturan.")
                val bytes = res.body?.bytes() ?: error("PDF kosong")
                require(bytes.size <= 10 * 1024 * 1024) { "Ukuran PDF > 10 MB" }
                val tmp = File(cacheDir, "link_${System.currentTimeMillis()}.pdf").apply { writeBytes(bytes) }
                try { val att = extractor.extractPdfFile(tmp); PageContent(url, "${att.fileName} (${att.pageCount ?: "?"} hal)", att.text.orEmpty().take(maxChars)) } finally { runCatching { tmp.delete() } }
            } else {
                val raw = res.body?.string().orEmpty().take(500_000)
                val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(raw)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim().orEmpty().ifBlank { url }
                val text = raw.replace(Regex("<(script|style|noscript)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(maxChars)
                PageContent(url, title, text)
            }
            cache[url] = System.currentTimeMillis() to page
            page
        }
    }
}

object DateTimeTool {
    fun today(): String = ZonedDateTime.now(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.forLanguageTag("id-ID")))
    fun now(zoneId: String?): String {
        val zone = runCatching { ZoneId.of(zoneId ?: "Asia/Jakarta") }.getOrElse { ZoneId.of("Asia/Jakarta") }
        return ZonedDateTime.now(zone).format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy HH:mm:ss z", Locale.forLanguageTag("id-ID")))
    }
}

object HttpTool {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, allowLocal: Boolean, maxChars: Int = 16_000): String = withContext(Dispatchers.IO) {
        NetGuard.checkUrl(url, allowLocal)
        val b = Request.Builder().url(url).header("User-Agent", "KAI-Taz/1.0")
        headers.forEach { (k, v) -> b.header(k, v) }
        val m = method.uppercase()
        b.method(m, if (m in setOf("POST", "PUT", "PATCH")) (body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()) else null)
        client.await(b.build()) { res ->
            val txt = res.body?.string().orEmpty().take(maxChars)
            if (!res.isSuccessful) "HTTP ${res.code}: $txt" else txt
        }
    }
    private val PH = Regex("\\{\\{\\s*([A-Za-z0-9_]+)\\s*\\}\\}")

    /** Isi {{param}} di URL. Nilai di-encode, kecuali bila placeholder berdiri di awal (seluruh alamat diisi parameter). */
    fun fillUrl(tpl: String, values: Map<String, String>): String = PH.replace(tpl) { m ->
        val v = values[m.groupValues[1]].orEmpty()
        if (m.range.first == 0) v else URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    }

    /** Isi {{param}} di body. Untuk body JSON, nilai di-escape; placeholder tanpa kutip jadi literal JSON. */
    fun fillBody(tpl: String, args: JsonObject): String {
        val isJson = tpl.trimStart().let { it.startsWith("{") && !it.startsWith("{{") || it.startsWith("[") }
        return PH.replace(tpl) { m ->
            val el = args[m.groupValues[1]] ?: JsonPrimitive("")
            val text = (el as? JsonPrimitive)?.contentOrNull ?: el.toString()
            if (!isJson) return@replace text
            val quotesBefore = Regex("(?<!\\\\)\"").findAll(tpl.substring(0, m.range.first)).count()
            if (quotesBefore % 2 == 1) JsonPrimitive(text).toString().drop(1).dropLast(1) else el.toString()
        }
    }

    fun pick(jsonStr: String, path: String): String {
        var cur: JsonElement = runCatching { Json.parseToJsonElement(jsonStr) }.getOrNull() ?: return jsonStr
        for (part in path.split('.')) {
            cur = when (cur) { is JsonObject -> cur[part] ?: return ""; is JsonArray -> part.toIntOrNull()?.let { cur.getOrNull(it) } ?: return ""; else -> return "" }
        }
        return (cur as? JsonPrimitive)?.contentOrNull ?: cur.toString()
    }
}
