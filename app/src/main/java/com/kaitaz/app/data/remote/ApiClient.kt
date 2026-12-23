package com.kaitaz.app.data.remote

import com.kaitaz.app.domain.MediaCaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UsageTokens(
    val prompt: Int,
    val completion: Int,
    val reasoning: Int = 0,
    val cached: Int = 0
)

data class WebSource(val url: String, val title: String? = null, val excerpt: String? = null)
data class CompleteResult(val text: String, val reasoning: String = "", val usage: UsageTokens? = null)
data class GeneratedImageResult(val b64: String? = null, val url: String? = null, val revisedPrompt: String? = null, val usage: UsageTokens? = null)
data class BalanceInfo(val amount: Double, val currency: String, val label: String)

sealed class AppError(msg: String) : Exception(msg) {
    object MissingKey : AppError("API key belum diisi. Buka Pengaturan › Penyedia AI untuk menambahkan API key.")
    class Http(val code: Int, val body: String, msg: String) : AppError(msg)
    class RateLimited(val retryAfterSec: Int, msg: String) : AppError(msg)
    class UpstreamBusy(msg: String) : AppError(msg)
    class Network(msg: String) : AppError(msg)
}

sealed interface ChatEvent {
    data class TextDelta(val text: String) : ChatEvent
    data class ReasoningDelta(val text: String) : ChatEvent
    data class ToolCallDelta(val index: Int, val id: String?, val name: String?, val arguments: String?) : ChatEvent
    data class Usage(val tokens: UsageTokens) : ChatEvent
    data class Done(val finishReason: String?) : ChatEvent
    data class Error(val error: AppError) : ChatEvent
}

data class DiscoveredModel(
    val id: String, val name: String, val contextLength: Int = 128_000,
    val vision: Boolean = true, val tools: Boolean = true, val reasoning: Boolean = false,
    val imageGen: Boolean = false, val tts: Boolean = false, val stt: Boolean = false,
    val videoGen: Boolean = false, val musicGen: Boolean = false,
    val inputPricePer1M: Double = 0.0,
    val outputPricePer1M: Double = 0.0,
    val cacheReadPricePer1M: Double = 0.0,
    val currency: String = "IDR",
    val mediaJson: String? = null
)

class ApiClient(private val json: Json) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private fun cleanBase(baseUrl: String) = baseUrl.trim().trimEnd('/')

    private fun classifyHttp(code: Int, body: String, retryAfter: String?): AppError = when (code) {
        401, 403 -> AppError.Http(code, body, "API key ditolak ($code). Periksa kunci di Pengaturan › Penyedia AI.")
        402 -> AppError.Http(code, body, "Saldo penyedia tidak mencukupi (402). Coba turunkan Max Output Tokens di Pengaturan atau isi saldo.")
        429 -> AppError.RateLimited(retryAfter?.toIntOrNull()?.coerceIn(1, 30) ?: 3, "Terlalu banyak permintaan / batas kuota tercapai (429).")
        502, 503, 504 -> AppError.UpstreamBusy("Server penyedia sedang sibuk ($code).")
        else -> {
            val detail = runCatching {
                val o = json.parseToJsonElement(body) as? JsonObject
                ((o?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
                    ?: (o?.get("message") as? JsonPrimitive)?.contentOrNull
            }.getOrNull() ?: body.take(220)
            AppError.Http(code, body, "Gagal ($code): $detail")
        }
    }

    private fun parseUsage(u: JsonObject): UsageTokens {
        val p = (u["prompt_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (u["input_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
        val c = (u["completion_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (u["output_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
        val pDetails = u["prompt_tokens_details"] as? JsonObject
        val cDetails = u["completion_tokens_details"] as? JsonObject
        val cached = (pDetails?.get("cached_tokens") as? JsonPrimitive)?.intOrNull
            ?: (u["cache_read_input_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (u["cached_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
        val reasoning = (cDetails?.get("reasoning_tokens") as? JsonPrimitive)?.intOrNull
            ?: (u["reasoning_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
        return UsageTokens(p, c, reasoning, cached)
    }

    fun streamChat(baseUrl: String, apiKey: String, body: JsonObject): Flow<ChatEvent> = callbackFlow {
        val req = Request.Builder()
            .url("${cleanBase(baseUrl)}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(jsonMedia))
            .build()
        val call = http.newCall(req)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) trySend(ChatEvent.Error(AppError.Network("Koneksi gagal: ${e.message}")))
                close()
            }
            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        trySend(ChatEvent.Error(classifyHttp(res.code, runCatching { res.body?.string().orEmpty() }.getOrDefault(""), res.header("Retry-After"))))
                        close(); return
                    }
                    val src = res.body?.source() ?: run { close(); return }
                    var lastFinish: String? = null
                    try {
                        while (!src.exhausted()) {
                            val line = src.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            val el = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: continue
                            (el["usage"] as? JsonObject)?.let { u ->
                                val parsed = parseUsage(u)
                                if (parsed.prompt > 0 || parsed.completion > 0) trySend(ChatEvent.Usage(parsed))
                            }
                            val choice = (el["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: continue
                            (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { lastFinish = it }
                            val delta = choice["delta"] as? JsonObject ?: continue
                            val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                                ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
                            if (!reasoning.isNullOrEmpty()) trySend(ChatEvent.ReasoningDelta(reasoning))
                            val text = (delta["content"] as? JsonPrimitive)?.contentOrNull
                            if (!text.isNullOrEmpty()) trySend(ChatEvent.TextDelta(text))
                            (delta["tool_calls"] as? JsonArray)?.forEach { tcEl ->
                                val tc = tcEl as? JsonObject ?: return@forEach
                                val idx = (tc["index"] as? JsonPrimitive)?.intOrNull ?: 0
                                val id = (tc["id"] as? JsonPrimitive)?.contentOrNull
                                val fn = tc["function"] as? JsonObject
                                trySend(ChatEvent.ToolCallDelta(idx, id, (fn?.get("name") as? JsonPrimitive)?.contentOrNull, (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull))
                            }
                        }
                        trySend(ChatEvent.Done(lastFinish))
                    } catch (e: Exception) {
                        if (!call.isCanceled()) trySend(ChatEvent.Error(AppError.Network("Stream terputus: ${e.message}")))
                    } finally { close() }
                }
            }
        })
        awaitClose { call.cancel() }
    }.buffer(Channel.UNLIMITED) // tanpa ini, trySend membuang potongan teks/argumen alat saat pembaca lambat

    suspend fun complete(baseUrl: String, apiKey: String, body: JsonObject): CompleteResult = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${cleanBase(baseUrl)}/chat/completions")
            .header("Authorization", "Bearer $apiKey").post(body.toString().toRequestBody(jsonMedia)).build()
        http.await(req) { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
            val o = json.parseToJsonElement(raw) as JsonObject
            val msg = ((o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
            val u = (o["usage"] as? JsonObject)?.let { parseUsage(it) }
            CompleteResult((msg?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty(), (msg?.get("reasoning_content") as? JsonPrimitive)?.contentOrNull.orEmpty(), u)
        }
    }

    /** Cek saldo akun penyedia (NusaGate: GET /v1/balance, Kenari: GET /v1/balance atau /v1/account/balance). */
    suspend fun fetchBalance(baseUrl: String, apiKey: String, defaultCurrency: String): BalanceInfo = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        val endpoints = listOf("$base/balance", "$base/account/balance", "$base/credits")
        var lastErr = "Endpoint saldo tidak didukung penyedia ini."
        for (url in endpoints) {
            val req = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build()
            runCatching {
                http.newCall(req).execute().use { res ->
                    val raw = res.body?.string().orEmpty()
                    if (!res.isSuccessful) { lastErr = "HTTP ${res.code}"; return@use }
                    val root = json.parseToJsonElement(raw) as? JsonObject ?: return@use
                    val dataObj = (root["data"] as? JsonObject) ?: root
                    val cur = (dataObj["currency"] as? JsonPrimitive)?.contentOrNull?.uppercase() ?: defaultCurrency
                    val amt = firstNum(dataObj, "balance_idr", "balance", "saldo", "remaining_balance", "credits", "total_credits", "amount")
                    if (amt != null) {
                        val fmt = com.kaitaz.app.domain.Cost.formatCurrency(amt, cur)
                        return@withContext BalanceInfo(amt, cur, "Saldo: $fmt")
                    }
                }
            }.onFailure { lastErr = it.message ?: lastErr }
        }
        error(lastErr)
    }

    suspend fun downloadBytes(url: String): ByteArray = if (url.startsWith("data:")) android.util.Base64.decode(url.substringAfter(','), android.util.Base64.DEFAULT) else http.await(Request.Builder().url(url).get().build()) { res ->
        if (!res.isSuccessful) throw IOException("Gagal mengunduh (HTTP ${res.code})")
        res.body?.bytes() ?: throw IOException("Berkas kosong")
    }

    /** Unduh langsung ke berkas (video bisa besar). Mengembalikan Content-Type. */
    private suspend fun downloadTo(url: String, out: File, apiKey: String? = null): String {
        val b = Request.Builder().url(url).get()
        if (apiKey != null) b.header("Authorization", "Bearer $apiKey")
        return http.await(b.build()) { res ->
            if (!res.isSuccessful) throw IOException("Gagal mengunduh hasil (HTTP ${res.code})")
            out.parentFile?.mkdirs()
            res.body?.byteStream()?.use { i -> out.outputStream().use { o -> i.copyTo(o) } } ?: throw IOException("Hasil kosong")
            res.header("Content-Type").orEmpty()
        }
    }

    suspend fun generateImage(
        baseUrl: String, apiKey: String, model: String, prompt: String,
        size: String = "1024x1024", referenceImage: File? = null
    ): GeneratedImageResult = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl)
        if (referenceImage != null && referenceImage.exists()) {
            val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", model).addFormDataPart("prompt", prompt).addFormDataPart("size", size)
                .addFormDataPart("image", "acuan." + imageMime(referenceImage).substringAfter('/'), referenceImage.asRequestBody(imageMime(referenceImage).toMediaType()))
                .build()
            val editReq = Request.Builder().url("$base/images/edits").header("Authorization", "Bearer $apiKey").post(mp).build()
            val (code, raw) = http.await(editReq) { it.code to it.body?.string().orEmpty() }
            if (code in 200..299) { parseImagesResponse(raw)?.let { return@withContext it }; lateError(raw)?.let { throw it } }
            // Banyak model gambar mengedit lewat chat, bukan /images/edits. Jangan pernah diam-diam membuat gambar baru tanpa acuan.
            if (code in 200..299 || code in setOf(400, 404, 405, 422)) {
                attempt { generateImageViaChat(base, apiKey, model, prompt, referenceImage) }?.let { return@withContext it }
                throw AppError.Http(code, raw, "Model ini tidak bisa mengedit gambar acuan" + (errorDetail(raw)?.let { ": $it" } ?: ".") + " Pilih model lain, atau kirim lagi tanpa lampiran untuk membuat gambar baru.")
            }
            throw classifyHttp(code, raw, null)
        }
        suspend fun callGen(includeRespFormat: Boolean): Pair<Int, String> {
            val payload = buildJsonObject {
                put("model", model); put("prompt", prompt); put("n", 1); put("size", size)
                if (includeRespFormat) put("response_format", "b64_json")
            }
            val req = Request.Builder().url("$base/images/generations").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
            return http.await(req) { it.code to it.body?.string().orEmpty() }
        }
        var (code, raw) = callGen(true)
        if (code in setOf(400, 422) && raw.contains("response_format", ignoreCase = true)) {
            val retry = callGen(false); code = retry.first; raw = retry.second
        }
        if (code in 200..299) { parseImagesResponse(raw)?.let { return@withContext it }; lateError(raw)?.let { throw it }; throw IOException("Penyedia tidak mengembalikan gambar.") }
        if (code in setOf(400, 404, 405, 422)) {
            attempt { generateImageViaChat(base, apiKey, model, prompt, referenceImage) }?.let { return@withContext it }
        }
        throw classifyHttp(code, raw, null)
    }

    /** Permintaan lama dijawab 200 dulu; kegagalannya dikirim sebagai objek error di isi respons. */
    private fun lateError(raw: String): AppError? {
        val e = runCatching { (json.parseToJsonElement(raw) as? JsonObject)?.get("error") }.getOrNull() ?: return null
        if (e is JsonNull) return null
        return AppError.Http(200, raw, "Penyedia gagal memproses: " + (errorDetail(raw) ?: "tanpa keterangan"))
    }
    private fun imageMime(f: File): String { val b = ByteArray(12); f.inputStream().use { it.read(b) }; return when { b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "image/png"; b[8] == 'W'.code.toByte() && b[9] == 'E'.code.toByte() -> "image/webp"; else -> "image/jpeg" } }
    fun dataUrl(f: File): String = "data:${imageMime(f)};base64," + android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)

    private fun parseImagesResponse(raw: String): GeneratedImageResult? {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val first = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val b64 = (first["b64_json"] as? JsonPrimitive)?.contentOrNull
        val url = (first["url"] as? JsonPrimitive)?.contentOrNull
        val rev = (first["revised_prompt"] as? JsonPrimitive)?.contentOrNull
        return if (!b64.isNullOrBlank() || !url.isNullOrBlank()) GeneratedImageResult(b64, url, rev, (root["usage"] as? JsonObject)?.let { parseUsage(it) }) else null
    }

    private suspend fun <T> attempt(block: suspend () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun errorDetail(raw: String): String? = runCatching {
        val o = json.parseToJsonElement(raw) as? JsonObject
        ((o?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull ?: (o?.get("message") as? JsonPrimitive)?.contentOrNull
    }.getOrNull()?.take(200)

    private suspend fun generateImageViaChat(base: String, apiKey: String, model: String, prompt: String, refImage: File?): GeneratedImageResult? {
        val userContent = if (refImage != null && refImage.exists()) {
            val b64Ref = android.util.Base64.encodeToString(refImage.readBytes(), android.util.Base64.NO_WRAP)
            buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", prompt) })
                add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,$b64Ref") }) })
            }
        } else JsonPrimitive(prompt)
        val payload = buildJsonObject {
            put("model", model); put("stream", false)
            put("modalities", buildJsonArray { add(JsonPrimitive("image")); add(JsonPrimitive("text")) })
            put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", userContent) }) })
        }
        val req = Request.Builder().url("$base/chat/completions").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
        return http.await(req) { res ->
            if (!res.isSuccessful) return@await null
            val root = runCatching { json.parseToJsonElement(res.body?.string().orEmpty()) as? JsonObject }.getOrNull() ?: return@await null
            val msg = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject ?: return@await null
            val firstImgUrl = ((msg["images"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { item ->
                ((item["image_url"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull ?: (item["url"] as? JsonPrimitive)?.contentOrNull
            }
            if (!firstImgUrl.isNullOrBlank()) return@await if (firstImgUrl.startsWith("data:image/") && firstImgUrl.contains("base64,")) GeneratedImageResult(b64 = firstImgUrl.substringAfter("base64,").trim()) else GeneratedImageResult(url = firstImgUrl)
            val contentStr = (msg["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            Regex("""data:image/[a-zA-Z0-9+.-]+;base64,([A-Za-z0-9+/=\s]+)""").find(contentStr)?.let { return@await GeneratedImageResult(b64 = it.groupValues[1].replace("\\s".toRegex(), "")) }
            Regex("""!\[[^\]]*]\((https?://[^)\s]+)\)""").find(contentStr)?.let { return@await GeneratedImageResult(url = it.groupValues[1]) }
            null
        }
    }

    suspend fun generateSpeech(baseUrl: String, apiKey: String, model: String, input: String, voice: String = "alloy", speed: Float = 1f, outFile: File): File {
        outFile.parentFile?.mkdirs()
        // Teks panjang dipecah; potongan MP3 bisa disambung langsung.
        val parts = com.kaitaz.app.domain.ModelSupport.splitSpeech(input)
        if (parts.isEmpty()) throw IOException("Teks kosong")
        outFile.outputStream().use { out ->
            parts.forEach { part ->
                val payload = buildJsonObject { put("model", model); put("input", part); put("voice", voice); put("response_format", "mp3"); if (speed != 1f) put("speed", speed) }
                val req = Request.Builder().url("${cleanBase(baseUrl)}/audio/speech").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
                out.write(http.await(req) { res ->
                    if (!res.isSuccessful) throw classifyHttp(res.code, res.body?.string().orEmpty(), res.header("Retry-After"))
                    res.body?.bytes() ?: throw IOException("Audio kosong")
                })
            }
        }
        return outFile
    }

    /** language kosong = deteksi otomatis. */
    suspend fun transcribeAudio(baseUrl: String, apiKey: String, model: String, audioFile: File, language: String = ""): String {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("model", model)
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody("application/octet-stream".toMediaType()))
        if (language.isNotBlank()) mp.addFormDataPart("language", language)
        val req = Request.Builder().url("${cleanBase(baseUrl)}/audio/transcriptions").header("Authorization", "Bearer $apiKey").post(mp.build()).build()
        return http.await(req) { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
            (runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()?.get("text") as? JsonPrimitive)?.contentOrNull ?: raw
        }
    }

    /**
     * Video: buat pekerjaan, cek berkala, lalu unduh. Lagu: penyedia menahan koneksi sampai selesai dan mengirim audio sebagai base64.
     * [retry] dipakai sekali bila isi pertama ditolak (400) sebelum ada biaya.
     */
    suspend fun generateMedia(baseUrl: String, apiKey: String, isVideo: Boolean, payload: JsonObject, outBase: File, retry: JsonObject? = null, onStatus: (String) -> Unit): File = withContext(Dispatchers.IO) {
        val base = cleanBase(baseUrl); val t0 = System.currentTimeMillis()
        suspend fun send(url: String, body: JsonObject?): Triple<Int, String, String?> {
            val b = Request.Builder().url(url).header("Authorization", "Bearer $apiKey")
            return http.await((if (body != null) b.post(body.toString().toRequestBody(jsonMedia)) else b.get()).build()) { Triple(it.code, it.body?.string().orEmpty(), it.header("Retry-After")) }
        }
        var endpoint = ""; var first: JsonObject? = null; var lastErr: AppError? = null
        for (ep in if (isVideo) listOf("videos/generations", "videos", "video/generations") else listOf("music/generations", "audio/music", "audio/generations")) {
            var (code, raw, ra) = send("$base/$ep", payload)
            if (code == 400 && retry != null) { val r = send("$base/$ep", retry); code = r.first; raw = r.second; ra = r.third }
            if (code in 200..299) { lateError(raw)?.let { throw it }; endpoint = ep; first = runCatching { json.parseToJsonElement(raw.trim()) as? JsonObject }.getOrNull(); break }
            val err = classifyHttp(code, raw, ra)
            if (code !in setOf(404, 405)) throw err
            lastErr = err
        }
        var res = first ?: throw (lastErr ?: IOException("Penyedia ini tidak menyediakan pembuatan ${if (isVideo) "video" else "lagu"}."))
        MediaJson.inline(res)?.let { (b64, fmt) ->
            return@withContext File(outBase.path + "." + (fmt ?: if (isVideo) "mp4" else "mp3")).apply { parentFile?.mkdirs(); writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)) }
        }
        val id = MediaJson.jobId(res)
        val polls = listOf("$base/videos/$id", "$base/$endpoint/$id", "$base/tasks/$id", "$base/generations/$id").distinct().toMutableList()
        var known = false
        while (MediaJson.url(res) == null) {
            val st = MediaJson.status(res)
            if (MediaJson.failed(st)) throw IOException("Pembuatan gagal: " + (MediaJson.reason(res) ?: errorDetail(res.toString()) ?: st) + if (isVideo) " Menurut penyedia, biaya dikembalikan otomatis." else "")
            if (MediaJson.done(st) || id == null) break
            if (System.currentTimeMillis() - t0 > 70 * 60_000L) throw IOException("Belum selesai setelah 70 menit (id: $id). Cek di konsol penyedia.")
            onStatus((if (isVideo) "Membuat video" else "Menyusun lagu") + "… " + (MediaJson.progress(res)?.let { "$it%" } ?: "${(System.currentTimeMillis() - t0) / 1000} dtk"))
            delay(5000)
            while (true) {
                val url = polls.firstOrNull() ?: throw IOException("Permintaan diterima (id: $id), tetapi alamat pengecekan status penyedia ini tidak dikenal.")
                val (code, raw, _) = try { send(url, null) } catch (e: IOException) { break } // jaringan putus sebentar: coba lagi di putaran berikutnya
                if (code in 200..299) { known = true; (runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull())?.let { res = it }; break }
                if (!known && code in setOf(400, 404, 405)) { polls.removeAt(0); continue }
                if (code == 429 || code >= 500) break
                throw classifyHttp(code, raw, null)
            }
        }
        onStatus("Mengunduh hasil…")
        val url = MediaJson.url(res)
        val tmp = File(outBase.path + ".part")
        val type = when {
            url != null -> downloadTo(url, tmp, if (url.startsWith(base)) apiKey else null)
            id != null -> downloadTo("$base/videos/$id/content", tmp, apiKey)
            else -> throw IOException("Penyedia tidak mengembalikan berkas hasil.")
        }
        File(outBase.path + "." + MediaJson.extension(url, type, isVideo)).also { if (!tmp.renameTo(it)) { tmp.copyTo(it, true); tmp.delete() } }
    }

    /**
     * Ambil & normalisasi daftar model + harga multi-format (NusaGate, Kenari, OpenRouter, OpenAI-compatible).
     * Semua tarif dinormalisasi ke satuan per 1.000.000 token (per 1M) dalam mata uang IDR atau USD.
     */
    suspend fun fetchModels(baseUrl: String, apiKey: String, defaultCurrency: String = "IDR"): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${cleanBase(baseUrl)}/models").apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }.get().build()
        http.await(req) { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
            val parsedRoot = json.parseToJsonElement(raw)
            val arr = when (parsedRoot) {
                is JsonArray -> parsedRoot
                is JsonObject -> (parsedRoot["data"] as? JsonArray) ?: (parsedRoot["models"] as? JsonArray) ?: return@await emptyList()
                else -> return@await emptyList()
            }
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val low = id.lowercase()
                val caps = o["capabilities"] as? JsonObject
                val pricing = o["pricing"] as? JsonObject
                val arch = o["architecture"] as? JsonObject
                val mods = o["modalities"] as? JsonObject
                val eps = (o["endpoints"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val inMods = ((o["input_modalities"] as? JsonArray) ?: (arch?.get("input_modalities") as? JsonArray) ?: (mods?.get("input") as? JsonArray))
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }.orEmpty()
                val outMods = ((o["output_modalities"] as? JsonArray) ?: (arch?.get("output_modalities") as? JsonArray) ?: (mods?.get("output") as? JsonArray))
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }.orEmpty()

                val isImage = (caps?.get("image_generation") as? JsonPrimitive)?.booleanOrNull ?: ("image" in outMods)
                val imageByName = listOf(
                    "image", "flux", "dall-e", "imagen", "sdxl", "stable-diffusion",
                    "ideogram", "recraft", "seedream", "midjourney", "kandinsky",
                    "nano-banana", "gpt-image", "qwen-image", "playground-v"
                ).any { low.contains(it) }

                val (in1M, out1M, cache1M, currency) = parseModelPricing(o, pricing, id, defaultCurrency)

                DiscoveredModel(
                    id = id,
                    name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: (o["display_name"] as? JsonPrimitive)?.contentOrNull ?: id,
                    contextLength = (o["context_length"] as? JsonPrimitive)?.intOrNull
                        ?: (o["context_window"] as? JsonPrimitive)?.intOrNull
                        ?: (o["max_context_length"] as? JsonPrimitive)?.intOrNull ?: 128_000,
                    // Daftar modalitas hanya dipercaya bila memang ada; kalau penyedia tidak mencantumkannya, tebak dari nama.
                    vision = (caps?.get("vision") as? JsonPrimitive)?.booleanOrNull
                        ?: if (inMods.isNotEmpty()) "image" in inMods else (low.contains("vision") || low.contains("gpt-4") || low.contains("gpt-5") || low.contains("gpt-6") || low.contains("gemini") || low.contains("claude") || low.contains("qwen") || low.contains("glm")),
                    tools = (caps?.get("tools") as? JsonPrimitive)?.booleanOrNull ?: (o["tool_call"] as? JsonPrimitive)?.booleanOrNull ?: true,
                    reasoning = (caps?.get("reasoning") as? JsonPrimitive)?.booleanOrNull ?: (o["reasoning"] as? JsonPrimitive)?.booleanOrNull
                        ?: (low.contains("r1") || low.contains("reason") || low.contains("o1") || low.contains("o3") || low.contains("thinking") || low.contains("qwq") || low.contains("astra")),
                    imageGen = if (eps.isNotEmpty()) "images" in eps else isImage || imageByName,
                    tts = if (eps.isNotEmpty()) "audio_speech" in eps else low.contains("tts") || low.contains("speech"),
                    stt = if (eps.isNotEmpty()) "audio_transcription" in eps else low.contains("whisper") || low.contains("transcribe"),
                    videoGen = if (eps.isNotEmpty()) "videos" in eps else low.contains("video") || low.contains("veo") || low.contains("sora") || low.contains("kling"),
                    musicGen = if (eps.isNotEmpty()) "music" in eps else low.contains("music") || low.contains("suno") || low.contains("lyria") || low.contains("song"),
                    inputPricePer1M = in1M,
                    outputPricePer1M = out1M,
                    cacheReadPricePer1M = cache1M,
                    currency = currency,
                    mediaJson = MediaCaps.fromModel(o)
                )
            }
        }
    }

    private data class ParsedPrice(val input1M: Double, val output1M: Double, val cache1M: Double, val currency: String)

    private fun parseModelPricing(root: JsonObject, pricing: JsonObject?, modelId: String, defaultCurrency: String): ParsedPrice {
        val cur = ((pricing?.get("currency") as? JsonPrimitive)?.contentOrNull
            ?: (root["currency"] as? JsonPrimitive)?.contentOrNull
            ?: defaultCurrency).uppercase()
        if (modelId.endsWith(":free", ignoreCase = true)) return ParsedPrice(0.0, 0.0, 0.0, cur)

        val unitHint = ((pricing?.get("unit") as? JsonPrimitive)?.contentOrNull
            ?: (root["price_unit"] as? JsonPrimitive)?.contentOrNull).orEmpty().lowercase()

        // Cek field per-1M eksplisit (NusaGate / Kenari IDR)
        val rawIn = firstNum(pricing, "input_per_1m", "input_per_million", "input_idr", "input", "prompt", "prompt_price")
            ?: firstNum(root, "input_price_per_1m", "input_price", "price_input", "prompt_price") ?: 0.0
        val rawOut = firstNum(pricing, "output_per_1m", "output_per_million", "output_idr", "output", "completion", "completion_price")
            ?: firstNum(root, "output_price_per_1m", "output_price", "price_output", "completion_price") ?: 0.0
        val rawCache = firstNum(pricing, "cache_read_per_1m", "cache_hit_per_1m", "cache_read", "cache_hit", "input_cache_read", "cached_input")
            ?: firstNum(root, "cache_read_price", "cache_hit_price") ?: 0.0

        val hasExplicitPerTokenKey = pricing != null && (pricing.containsKey("prompt") || pricing.containsKey("completion"))
        val isPerMillionHint = unitHint.contains("1m") || unitHint.contains("million") ||
            unitHint.contains("juta") || unitHint.contains("1000000") ||
            unitHint.contains("1.000.000") || unitHint.contains("1,000,000") ||
            unitHint.contains("1_000_000")
        val isPerThousandHint = unitHint.contains("1k") || unitHint.contains("thousand") ||
            unitHint.contains("ribu") || unitHint.contains("1000") || unitHint.contains("1.000")
        fun normalize(v: Double): Double {
            if (v <= 0.0) return 0.0
            if (unitHint.contains("micro")) return v / 1_000_000.0
            val looksPerToken = if (cur == "IDR") v < 10.0 else v < 0.05
            val normalized = when {
                isPerMillionHint -> v
                isPerThousandHint -> if (cur == "IDR" && v >= 500.0) v else v * 1_000.0
                unitHint.contains("token") && looksPerToken -> v * 1_000_000.0
                // OpenRouter/OpenAI format: pricing.prompt = "0.0000005" (per 1 token USD)
                hasExplicitPerTokenKey && looksPerToken -> v * 1_000_000.0
                cur == "IDR" && v < 1.0 -> v * 1_000_000.0
                else -> v
            }
            return if (cur == "IDR" && normalized >= 50_000_000.0) normalized / 1_000_000.0 else normalized
        }
        return ParsedPrice(normalize(rawIn), normalize(rawOut), normalize(rawCache), cur)
    }

    private fun firstNum(obj: JsonObject?, vararg keys: String): Double? {
        if (obj == null) return null
        for (k in keys) {
            val el: JsonElement = obj[k] ?: continue
            val p = el as? JsonPrimitive ?: continue
            p.doubleOrNull?.let { return it }
            p.contentOrNull?.replace(",", "")?.trim()?.toDoubleOrNull()?.let { return it }
        }
        return null
    }
}
