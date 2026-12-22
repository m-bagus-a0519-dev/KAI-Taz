package com.kaitaz.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

data class WebSource(val url: String, val title: String? = null)
data class CompleteResult(val text: String, val reasoning: String = "", val usage: UsageTokens? = null)
data class GeneratedImageResult(val b64: String? = null, val url: String? = null, val revisedPrompt: String? = null)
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
    val currency: String = "IDR"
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
    }

    suspend fun complete(baseUrl: String, apiKey: String, body: JsonObject): CompleteResult = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${cleanBase(baseUrl)}/chat/completions")
            .header("Authorization", "Bearer $apiKey").post(body.toString().toRequestBody(jsonMedia)).build()
        http.newCall(req).execute().use { res ->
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

    suspend fun downloadBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Gagal mengunduh gambar (HTTP ${res.code})")
            res.body?.bytes() ?: throw IOException("Gambar kosong")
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
                .addFormDataPart("image", referenceImage.name, referenceImage.asRequestBody("image/jpeg".toMediaType()))
                .build()
            val editReq = Request.Builder().url("$base/images/edits").header("Authorization", "Bearer $apiKey").post(mp).build()
            runCatching {
                http.newCall(editReq).execute().use { res ->
                    if (res.isSuccessful) parseImagesResponse(res.body?.string().orEmpty())?.let { return@withContext it }
                }
            }
        }
        fun callGen(includeRespFormat: Boolean): Pair<Int, String> {
            val payload = buildJsonObject {
                put("model", model); put("prompt", prompt); put("n", 1); put("size", size)
                if (includeRespFormat) put("response_format", "b64_json")
            }
            val req = Request.Builder().url("$base/images/generations").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
            return http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
        }
        var (code, raw) = callGen(true)
        if (code in setOf(400, 422) && raw.contains("response_format", ignoreCase = true)) {
            val retry = callGen(false); code = retry.first; raw = retry.second
        }
        if (code in 200..299) parseImagesResponse(raw)?.let { return@withContext it }
        if (code in setOf(400, 404, 405, 422)) {
            runCatching { generateImageViaChat(base, apiKey, model, prompt, referenceImage) }.getOrNull()?.let { return@withContext it }
        }
        throw classifyHttp(code, raw, null)
    }

    private fun parseImagesResponse(raw: String): GeneratedImageResult? {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val first = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val b64 = (first["b64_json"] as? JsonPrimitive)?.contentOrNull
        val url = (first["url"] as? JsonPrimitive)?.contentOrNull
        val rev = (first["revised_prompt"] as? JsonPrimitive)?.contentOrNull
        return if (!b64.isNullOrBlank() || !url.isNullOrBlank()) GeneratedImageResult(b64, url, rev) else null
    }

    private fun generateImageViaChat(base: String, apiKey: String, model: String, prompt: String, refImage: File?): GeneratedImageResult? {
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
        return http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val root = runCatching { json.parseToJsonElement(res.body?.string().orEmpty()) as? JsonObject }.getOrNull() ?: return@use null
            val msg = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject ?: return@use null
            val firstImgUrl = ((msg["images"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { item ->
                ((item["image_url"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull ?: (item["url"] as? JsonPrimitive)?.contentOrNull
            }
            if (!firstImgUrl.isNullOrBlank()) return@use if (firstImgUrl.startsWith("data:image/") && firstImgUrl.contains("base64,")) GeneratedImageResult(b64 = firstImgUrl.substringAfter("base64,").trim()) else GeneratedImageResult(url = firstImgUrl)
            val contentStr = (msg["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            Regex("""data:image/[a-zA-Z0-9+.-]+;base64,([A-Za-z0-9+/=\s]+)""").find(contentStr)?.let { return@use GeneratedImageResult(b64 = it.groupValues[1].replace("\\s".toRegex(), "")) }
            Regex("""!\[[^\]]*]\((https?://[^)\s]+)\)""").find(contentStr)?.let { return@use GeneratedImageResult(url = it.groupValues[1]) }
            null
        }
    }

    suspend fun generateSpeech(baseUrl: String, apiKey: String, model: String, input: String, voice: String = "alloy", outFile: File): File =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject { put("model", model); put("input", input); put("voice", voice); put("response_format", "mp3") }
            val req = Request.Builder().url("${cleanBase(baseUrl)}/audio/speech").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw classifyHttp(res.code, res.body?.string().orEmpty(), res.header("Retry-After"))
                outFile.parentFile?.mkdirs(); outFile.writeBytes(res.body?.bytes() ?: throw IOException("Audio kosong")); outFile
            }
        }

    suspend fun transcribeAudio(baseUrl: String, apiKey: String, model: String, audioFile: File, language: String = "id"): String =
        withContext(Dispatchers.IO) {
            val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", model).addFormDataPart("language", language)
                .addFormDataPart("file", audioFile.name, audioFile.asRequestBody("audio/*".toMediaType())).build()
            val req = Request.Builder().url("${cleanBase(baseUrl)}/audio/transcriptions").header("Authorization", "Bearer $apiKey").post(mp).build()
            http.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
                (runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()?.get("text") as? JsonPrimitive)?.contentOrNull ?: raw
            }
        }

    suspend fun generateMediaAsync(baseUrl: String, apiKey: String, endpoint: String, payload: JsonObject): JsonObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url("${cleanBase(baseUrl)}/${endpoint.trimStart('/')}").header("Authorization", "Bearer $apiKey").post(payload.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
                json.parseToJsonElement(raw) as JsonObject
            }
        }

    /**
     * Ambil & normalisasi daftar model + harga multi-format (NusaGate, Kenari, OpenRouter, OpenAI-compatible).
     * Semua tarif dinormalisasi ke satuan per 1.000.000 token (per 1M) dalam mata uang IDR atau USD.
     */
    suspend fun fetchModels(baseUrl: String, apiKey: String, defaultCurrency: String = "IDR"): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${cleanBase(baseUrl)}/models").apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }.get().build()
        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw classifyHttp(res.code, raw, res.header("Retry-After"))
            val parsedRoot = json.parseToJsonElement(raw)
            val arr = when (parsedRoot) {
                is JsonArray -> parsedRoot
                is JsonObject -> (parsedRoot["data"] as? JsonArray) ?: (parsedRoot["models"] as? JsonArray) ?: return@use emptyList()
                else -> return@use emptyList()
            }
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val low = id.lowercase()
                val caps = o["capabilities"] as? JsonObject
                val pricing = o["pricing"] as? JsonObject
                val arch = o["architecture"] as? JsonObject
                val inMods = ((o["input_modalities"] as? JsonArray) ?: (arch?.get("input_modalities") as? JsonArray))
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }.orEmpty()
                val outMods = ((o["output_modalities"] as? JsonArray) ?: (arch?.get("output_modalities") as? JsonArray))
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
                    vision = (caps?.get("vision") as? JsonPrimitive)?.booleanOrNull
                        ?: ("image" in inMods)
                        ?: (low.contains("vision") || low.contains("gpt-4") || low.contains("gpt-5") || low.contains("gpt-6") || low.contains("gemini") || low.contains("claude") || low.contains("qwen") || low.contains("glm")),
                    tools = (caps?.get("tools") as? JsonPrimitive)?.booleanOrNull ?: true,
                    reasoning = (caps?.get("reasoning") as? JsonPrimitive)?.booleanOrNull
                        ?: (low.contains("r1") || low.contains("reason") || low.contains("o1") || low.contains("o3") || low.contains("thinking") || low.contains("qwq") || low.contains("astra")),
                    imageGen = isImage || imageByName,
                    tts = low.contains("tts") || low.contains("speech"),
                    stt = low.contains("whisper") || low.contains("transcribe"),
                    videoGen = low.contains("video") || low.contains("veo") || low.contains("sora") || low.contains("kling"),
                    musicGen = low.contains("music") || low.contains("suno") || low.contains("lyria") || low.contains("song"),
                    inputPricePer1M = in1M,
                    outputPricePer1M = out1M,
                    cacheReadPricePer1M = cache1M,
                    currency = currency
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
