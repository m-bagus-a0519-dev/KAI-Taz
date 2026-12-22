package com.kaitaz.app.engine

import android.app.Application
import android.util.Base64
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.remote.*
import com.kaitaz.app.data.repo.NUSAGATE_ID
import com.kaitaz.app.domain.*
import com.kaitaz.app.tools.ToolContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class StreamState(
    val msgId: String, val convId: String, val modelId: String = "",
    val text: String = "", val reasoning: String = "",
    val steps: List<ToolStep> = emptyList(), val status: String? = null
)

class ChatEngine(private val app: Application, private val c: AppContainer) {
    data class ConfirmRequest(
        val id: String, val convId: String, val key: String, val toolName: String,
        val toolTitle: String, val kind: String, val input: String, val runId: String? = null
    )

    @Volatile var appVisible: Boolean = true
    private val _streams = MutableStateFlow<Map<String, StreamState>>(emptyMap())
    val streams: StateFlow<Map<String, StreamState>> = _streams.asStateFlow()
    private val _convStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val convStatus: StateFlow<Map<String, String>> = _convStatus.asStateFlow()
    private val _confirms = MutableStateFlow<Map<String, ConfirmRequest>>(emptyMap())
    val confirms: StateFlow<Map<String, ConfirmRequest>> = _confirms.asStateFlow()

    private val confirmWaiters = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val chatApprovedTools = ConcurrentHashMap<String, MutableSet<String>>()
    private val jobs = ConcurrentHashMap<String, Job>() // key = msgId (dukung Bandingkan 2 model paralel)

    fun stop(convId: String) {
        _streams.value.values.filter { it.convId == convId }.forEach { jobs.remove(it.msgId)?.cancel() }
    }

    suspend fun askConfirm(req: ConfirmRequest, timeoutMs: Long = 300_000L): String {
        val d = CompletableDeferred<String>()
        confirmWaiters[req.id] = d
        _confirms.update { it + (req.id to req) }
        return try { withTimeoutOrNull(timeoutMs) { d.await() } ?: "deny" }
        finally { confirmWaiters.remove(req.id); _confirms.update { it - req.id } }
    }

    fun answerConfirm(id: String, decision: String) {
        val req = _confirms.value[id]
        if (decision == "chat" && req != null) chatApprovedTools.getOrPut(req.convId) { ConcurrentHashMap.newKeySet() }.add(req.toolName)
        confirmWaiters.remove(id)?.complete(decision)
    }

    private suspend fun utilityModelId(p: ProviderEntity, chatModelId: String): String =
        if (p.id == NUSAGATE_ID && c.models.get(p.id, "gpt-6-luna") != null) "gpt-6-luna" else chatModelId

    /**
     * Auto-Summary: Bila >= 6 pesan lama terpotong oleh anggaran konteks, ringkas sekali dengan model utilitas
     * lalu simpan ke ConversationEntity agar obrolan panjang tetap nyambung dan hemat token.
     */
    suspend fun ensureSummary(conv: ConversationEntity, p: ProviderEntity, key: String, chatModelId: String): ConversationEntity {
        val s = c.settings.state.value
        if (!s.autoSummary || s.contextBudget <= 0 || conv.activeMode in setOf("image", "tts", "stt", "video", "music")) return conv
        val history = c.chats.getMessages(conv.id).filter { it.role == "user" || (it.role == "assistant" && it.status != "ERROR" && it.isSelected && it.content.isNotBlank()) }
        val sumIdx = conv.summaryUpToMessageId?.let { sid -> history.indexOfFirst { it.id == sid } } ?: -1
        val consider = if (!conv.summary.isNullOrBlank() && sumIdx >= 0) history.drop(sumIdx + 1) else history
        val budget = s.contextBudget.coerceAtLeast(4000)
        var used = Tokens.estimate(conv.summary)
        var keepCount = 0
        for (m in consider.asReversed()) {
            val est = Tokens.estimate(m.content)
            if (keepCount > 0 && used + est > budget) break
            used += est; keepCount++
        }
        val dropped = consider.dropLast(keepCount)
        if (dropped.size < 6) return conv
        val utilId = utilityModelId(p, chatModelId)
        return try {
            _convStatus.update { it + (conv.id to "Meringkas ${dropped.size} pesan lama…") }
            val transcript = dropped.joinToString("\n\n") { m -> (if (m.role == "user") "Pengguna: " else "Asisten: ") + m.content.trim() }.takeLast(36_000)
            val body = buildJsonObject {
                put("model", utilId); put("stream", false); put("max_tokens", 500)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", "Kamu meringkas percakapan agar bisa dilanjutkan tanpa membaca ulang. Tulis ringkasan padat (maks 220 kata) dalam bahasa percakapan: fakta penting, keputusan, angka, nama file, dan hal yang belum selesai. Jawab hanya ringkasannya.")
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", (conv.summary?.let { "Ringkasan sebelumnya:\n$it\n\n" } ?: "") + "Pesan yang diringkas:\n$transcript")
                    })
                })
            }
            val res = c.api.complete(p.baseUrl, key, body)
            val txt = res.text.trim()
            if (txt.isEmpty()) return conv
            val fresh = c.chats.getConversation(conv.id) ?: conv
            val updated = fresh.copy(summary = txt, summaryUpToMessageId = dropped.last().id)
            c.chats.updateConversation(updated)
            val u = res.usage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(txt))
            val utilModel = c.models.get(p.id, utilId)
            val br = Cost.calculate(u.prompt, u.completion, u.cached, utilModel, s.usdToIdr)
            c.chats.logUsage(UsageLogEntity(conversationId = conv.id, conversationTitle = if (conv.isPrivate) "" else conv.title, isPrivate = conv.isPrivate, providerId = p.id, modelId = utilId, kind = "summary", inputTokens = u.prompt, outputTokens = u.completion, cachedTokens = u.cached, costRupiah = br.rupiah, estimated = res.usage == null))
            updated
        } catch (_: Exception) {
            conv
        } finally {
            _convStatus.update { it - conv.id }
        }
    }

    fun generate(
        conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, model: ModelEntity?,
        imageSize: String = "1024x1024", groupId: String? = null, selected: Boolean = true
    ) {
        if (groupId == null) stop(conv.id)
        val msgId = c.chats.newId()
        val placeholder = MessageEntity(
            msgId, conv.id, "assistant", "", status = "STREAMING",
            providerId = p.id, modelId = modelId, currency = model?.currency ?: p.currency,
            compareGroupId = groupId, isSelected = selected,
            createdAt = System.currentTimeMillis()
        )
        jobs[msgId] = c.appScope.launch {
            StreamService.start(app)
            c.chats.upsertMessage(placeholder, conv.isPrivate)
            _streams.update { it + (msgId to StreamState(msgId, conv.id, modelId, status = "Menyiapkan…")) }
            try {
                when (conv.activeMode) {
                    "image" -> handleImageMode(conv, p, key, modelId, imageSize, placeholder)
                    "tts" -> handleTtsMode(conv, p, key, modelId, placeholder)
                    "stt" -> handleSttMode(conv, p, key, modelId, placeholder)
                    "video", "music" -> handleAsyncMediaMode(conv, p, key, modelId, placeholder)
                    else -> handleChatAgentLoop(conv, p, key, modelId, model, placeholder, selected)
                }
            } catch (_: CancellationException) {
                val cur = _streams.value[msgId]
                c.chats.upsertMessage(placeholder.copy(content = cur?.text.orEmpty(), reasoning = cur?.reasoning?.ifBlank { null }, toolTraceJson = ToolTrace.encode(cur?.steps.orEmpty()), status = "STOPPED"), conv.isPrivate)
            } catch (e: Exception) {
                val cur = _streams.value[msgId]
                c.chats.upsertMessage(placeholder.copy(content = cur?.text.orEmpty(), reasoning = cur?.reasoning?.ifBlank { null }, toolTraceJson = ToolTrace.encode(cur?.steps.orEmpty()), status = "ERROR", errorMessage = e.message ?: e.javaClass.simpleName), conv.isPrivate)
            } finally {
                _streams.update { it - msgId }
                jobs.remove(msgId)
                if (_streams.value.isEmpty()) StreamService.stop(app)
                c.chats.touch(conv.id)
            }
        }
    }

    private suspend fun handleImageMode(
        conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, imageSize: String, msg: MessageEntity
    ) {
        val t0 = System.currentTimeMillis()
        val lastUserMsg = c.chats.getMessages(conv.id).lastOrNull { it.role == "user" }
        val prompt = lastUserMsg?.content.orEmpty()
        val refImage = lastUserMsg?.let { u ->
            c.chats.getAttachments(conv.id).lastOrNull { it.messageId == u.id && it.kind == "image" }?.let { File(it.localPath) }
        }
        _streams.update { it + (msg.id to StreamState(msg.id, conv.id, modelId, status = if (refImage != null) "Mengedit gambar…" else "Membuat gambar…")) }
        val res = c.api.generateImage(p.baseUrl, key, modelId, prompt, size = imageSize, referenceImage = refImage)
        val outFile = File(app.filesDir, "generated/gen_${System.currentTimeMillis()}.png").apply { parentFile?.mkdirs() }
        val savedPath = when {
            !res.b64.isNullOrBlank() -> { outFile.writeBytes(Base64.decode(res.b64, Base64.DEFAULT)); outFile.absolutePath }
            !res.url.isNullOrBlank() -> runCatching { outFile.writeBytes(c.api.downloadBytes(res.url)); outFile.absolutePath }.getOrElse { res.url }
            else -> error("Penyedia tidak mengembalikan data gambar.")
        }
        val art = ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "image", prompt.take(40).ifBlank { "Gambar AI" }, savedPath)
        val caption = buildString {
            append("Gambar selesai dibuat ($imageSize).")
            if (!res.revisedPrompt.isNullOrBlank()) append("\n\n*Prompt:* ${res.revisedPrompt}")
        }
        c.chats.upsertMessage(msg.copy(content = caption, durationMs = System.currentTimeMillis() - t0, artifactsJson = ArtifactJson.encode(listOf(art)), status = "DONE"), conv.isPrivate)
    }

    private suspend fun handleTtsMode(conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, msg: MessageEntity) {
        val t0 = System.currentTimeMillis()
        val text = c.chats.getMessages(conv.id).lastOrNull { it.role == "user" }?.content.orEmpty()
        _streams.update { it + (msg.id to StreamState(msg.id, conv.id, modelId, status = "Menghasilkan suara…")) }
        val out = File(app.filesDir, "generated/tts_${System.currentTimeMillis()}.mp3")
        c.api.generateSpeech(p.baseUrl, key, modelId, text, outFile = out)
        val art = ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "audio", "Suara: ${text.take(32)}", out.absolutePath)
        c.chats.upsertMessage(msg.copy(content = "Audio selesai dibuat (${out.length() / 1024} KB). Buka tab **Hasil** untuk memutar.", durationMs = System.currentTimeMillis() - t0, artifactsJson = ArtifactJson.encode(listOf(art)), status = "DONE"), conv.isPrivate)
    }

    private suspend fun handleSttMode(conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, msg: MessageEntity) {
        val t0 = System.currentTimeMillis()
        val audio = c.chats.getAttachments(conv.id).lastOrNull { it.kind == "audio" } ?: error("Lampirkan file audio dulu untuk mode Transkrip.")
        _streams.update { it + (msg.id to StreamState(msg.id, conv.id, modelId, status = "Mentranskrip audio…")) }
        val t = c.api.transcribeAudio(p.baseUrl, key, modelId, File(audio.localPath))
        c.chats.upsertMessage(msg.copy(content = "### Hasil Transkrip (${audio.fileName})\n\n$t", durationMs = System.currentTimeMillis() - t0, status = "DONE"), conv.isPrivate)
    }

    private suspend fun handleAsyncMediaMode(conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, msg: MessageEntity) {
        val t0 = System.currentTimeMillis()
        val prompt = c.chats.getMessages(conv.id).lastOrNull { it.role == "user" }?.content.orEmpty()
        val isVideo = conv.activeMode == "video"
        _streams.update { it + (msg.id to StreamState(msg.id, conv.id, modelId, status = if (isVideo) "Memproses video…" else "Menyusun lagu…")) }
        val res = c.api.generateMediaAsync(p.baseUrl, key, if (isVideo) "videos/generations" else "audio/music", buildJsonObject { put("model", modelId); put("prompt", prompt) })
        val url = (res["url"] as? JsonPrimitive)?.contentOrNull ?: res.toString()
        val art = ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", conv.activeMode, prompt.take(40), url)
        c.chats.upsertMessage(msg.copy(content = "${if (isVideo) "Video" else "Lagu"} telah diminta.\n\nTautan: `$url`", durationMs = System.currentTimeMillis() - t0, artifactsJson = ArtifactJson.encode(listOf(art)), status = "DONE"), conv.isPrivate)
    }

    private suspend fun handleChatAgentLoop(
        conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, model: ModelEntity?,
        msg: MessageEntity, selected: Boolean
    ) {
        val tStart = System.currentTimeMillis()
        val settings = c.settings.state.value
        val activeTools = c.tools.forRequest(conv, p, model)
        val rawHistory = c.chats.getMessages(conv.id).filter {
            it.id != msg.id && it.status != "ERROR" && (it.role == "user" || (it.role == "assistant" && it.isSelected && it.content.isNotBlank()))
        }
        val sumIdx = conv.summaryUpToMessageId?.let { sid -> rawHistory.indexOfFirst { it.id == sid } } ?: -1
        val useSummary = !conv.summary.isNullOrBlank() && sumIdx >= 0
        val history = if (useSummary) rawHistory.drop(sumIdx + 1) else rawHistory

        val allAttachments = c.chats.getAttachments(conv.id)
        val attByMsg = allAttachments.groupBy { it.messageId }
        val attTextMap = allAttachments.filter { !it.extractedText.isNullOrBlank() }.associate { it.fileName to it.extractedText.orEmpty() }
        val ws = conv.workspaceId?.let { c.workspaces.get(it) }
        val pinnedNotes = c.notes.getAll().filter { it.pinnedToContext && (it.conversationId == conv.id || (conv.workspaceId != null && it.workspaceId == conv.workspaceId) || (it.conversationId == null && it.workspaceId == null)) }.take(4)
        val memories = c.notes.getAllMemories().take(15)

        val sysPrompt = buildString {
            append(AgentPrompts.guide(activeTools.any { it.name == AgentPrompts.CALCULATOR }, activeTools.any { it.name == AgentPrompts.RUN_JS }, activeTools.any { it.name == AgentPrompts.RUN_PY }, activeTools.any { it.kind == "note" || it.kind == "memory" }))
            ws?.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("\n\n[Ruang Kerja: ${ws.name}]\n$it") }
            conv.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("\n\n$it") }
            if (memories.isNotEmpty()) { append("\n\n[Memori Kunci]\n"); memories.forEach { append("- ${it.key}: ${it.value}\n") } }
            if (pinnedNotes.isNotEmpty()) { append("\n\n[Catatan Lokal Aktif]\n"); pinnedNotes.forEach { append("### ${it.title}\n${it.content.take(4000)}\n\n") } }
            if (useSummary) { append("\n\n[Ringkasan Percakapan Sebelumnya]\n").append(conv.summary!!.trim()) }
        }

        val modelMaxCtx = (model?.contextLength?.takeIf { it > 4096 } ?: 128_000) - 2048
        val effectiveBudget = minOf(settings.contextBudget.coerceAtLeast(4000), modelMaxCtx)
        var usedTokens = Tokens.estimate(sysPrompt)
        val trimmedHistory = ArrayList<MessageEntity>()
        for (m in history.asReversed()) {
            val files = attByMsg[m.id].orEmpty()
            val est = Tokens.estimate(m.content) + files.sumOf { it.estTokens.coerceAtLeast(Tokens.estimate(it.extractedText)) }
            if (trimmedHistory.isNotEmpty() && usedTokens + est > effectiveBudget) break
            trimmedHistory.add(m)
            usedTokens += est
        }
        trimmedHistory.reverse()
        while (trimmedHistory.isNotEmpty() && trimmedHistory.first().role == "assistant") trimmedHistory.removeAt(0)

        val lastUserId = trimmedHistory.lastOrNull { it.role == "user" }?.id
        val apiMessages = ArrayList<JsonObject>().apply { add(buildJsonObject { put("role", "system"); put("content", sysPrompt) }) }
        trimmedHistory.forEach { m ->
            val files = attByMsg[m.id].orEmpty()
            val imgFiles = files.filter { it.kind == "image" }
            val docText = files.filter { !it.extractedText.isNullOrBlank() }.joinToString("\n\n") { "[Lampiran: ${it.fileName}]\n${it.extractedText}" }
            val combined = listOf(m.content, docText).filter { it.isNotBlank() }.joinToString("\n\n")
            if (m.role == "user" && imgFiles.isNotEmpty() && model?.vision == true && m.id == lastUserId) {
                apiMessages.add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", combined.ifBlank { "Lihat gambar ini." }) })
                        imgFiles.forEach { img ->
                            val f = File(img.localPath)
                            if (f.exists()) add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,${Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)}") }) })
                        }
                    })
                })
            } else apiMessages.add(buildJsonObject { put("role", m.role); put("content", combined) })
        }

        val steps = ArrayList<ToolStep>()
        val allSources = ArrayList<WebSource>()
        val artifacts = ArrayList<ArtifactItem>()
        val textBuf = StringBuilder(); val reasonBuf = StringBuilder()
        var totalPrompt = 0; var totalCompletion = 0; var totalReasoning = 0; var totalCached = 0
        var usageEstimated = false
        var allowToolsThisTurn = activeTools.isNotEmpty()
        var round = 0
        val maxRounds = settings.maxAgentSteps.coerceIn(1, 20)

        while (true) {
            round++
            val toolsPayload = if (allowToolsThisTurn && round <= maxRounds) buildJsonArray { activeTools.forEach { add(it.definition()) } } else null
            val body = buildJsonObject {
                put("model", modelId); put("stream", true)
                put("stream_options", buildJsonObject { put("include_usage", true) })
                if (settings.maxOutputTokens > 0) put("max_tokens", settings.maxOutputTokens)
                put("messages", JsonArray(apiMessages))
                if (toolsPayload != null && toolsPayload.isNotEmpty()) put("tools", toolsPayload)
                if (p.baseUrl.contains("kenari.id", ignoreCase = true) && settings.kenariWebSearch) put("enable_search", true)
                val eff = conv.reasoningEffort.ifBlank { settings.reasoningEffort }
                if (eff in setOf("none", "low", "medium", "high") && (model?.reasoning == true || eff != "auto")) put("reasoning_effort", eff)
            }
            val acc = ToolCallAccumulator(); val roundText = StringBuilder()
            var roundUsage: UsageTokens? = null; var roundError: AppError? = null; var lastUiPush = 0L
            fun pushUi(status: String? = null, force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastUiPush < 45L) return
                lastUiPush = now
                val (cleanTxt, extractedThink) = splitThinkTags(textBuf.toString())
                val mergedReason = listOf(reasonBuf.toString(), extractedThink).filter { it.isNotBlank() }.joinToString("\n")
                _streams.update { it + (msg.id to StreamState(msg.id, conv.id, modelId, cleanTxt, mergedReason, steps.toList(), status)) }
            }

            // Auto-Retry otomatis untuk 429 (Rate Limit) & 502/503/504 (Upstream Busy) sebelum token pertama diterima
            var attempt = 0
            while (true) {
                roundError = null
                c.api.streamChat(p.baseUrl, key, body).collect { ev ->
                    when (ev) {
                        is ChatEvent.TextDelta -> { textBuf.append(ev.text); roundText.append(ev.text); pushUi() }
                        is ChatEvent.ReasoningDelta -> { reasonBuf.append(ev.text); pushUi("Berpikir…") }
                        is ChatEvent.ToolCallDelta -> acc.add(ev)
                        is ChatEvent.Usage -> roundUsage = ev.tokens
                        is ChatEvent.Error -> roundError = ev.error
                        is ChatEvent.Done -> Unit
                    }
                }
                val err = roundError ?: break
                val nothingYet = roundText.isEmpty() && acc.isEmpty()
                if (nothingYet && err is AppError.RateLimited && attempt < 2) {
                    attempt++
                    for (sec in err.retryAfterSec.coerceIn(1, 15) downTo 1) {
                        pushUi("Batas laju (429). Mencoba lagi dalam ${sec} dtk…", force = true)
                        delay(1000)
                    }
                    continue
                }
                if (nothingYet && err is AppError.UpstreamBusy && attempt < 3) {
                    attempt++
                    pushUi("Server sibuk, mencoba lagi ($attempt/3)…", force = true)
                    delay(1800L * attempt)
                    continue
                }
                break
            }

            if (roundError != null) {
                val err = roundError!!
                if (allowToolsThisTurn && err is AppError.Http && err.code in setOf(400, 422) && (err.body.contains("does not support tools", true) || err.body.contains("tool_use", true))) {
                    allowToolsThisTurn = false; pushUi("Melanjutkan tanpa alat…", force = true); continue
                }
                throw err
            }
            val u = roundUsage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(roundText.toString())).also { usageEstimated = true }
            totalPrompt += u.prompt; totalCompletion += u.completion; totalReasoning += u.reasoning; totalCached += u.cached
            if (acc.isEmpty()) break

            val calls = acc.result()
            apiMessages.add(buildJsonObject {
                put("role", "assistant"); put("content", roundText.toString())
                put("tool_calls", buildJsonArray { calls.forEach { tc -> add(buildJsonObject { put("id", tc.id); put("type", "function"); put("function", buildJsonObject { put("name", tc.name); put("arguments", tc.arguments) }) }) } })
            })
            for (tc in calls) {
                val tool = activeTools.firstOrNull { it.name == tc.name }
                val argsObj = runCatching { Json.parseToJsonElement(tc.arguments) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
                if (tool == null) { apiMessages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", tc.id); put("content", "Error: alat tidak ada") }); continue }
                val idx = steps.size
                steps.add(ToolStep(tool.name, tool.inputDisplay(argsObj), running = true, kind = tool.kind, title = tool.title))
                pushUi("Menjalankan ${tool.title}…", force = true)
                val needsConfirm = when (settings.confirmPolicy) { "auto_approve" -> false; "read_only" -> tool.confirm && !tool.readOnly; else -> tool.confirm } && (tool.name !in chatApprovedTools[conv.id].orEmpty())
                val denied = if (needsConfirm) askConfirm(ConfirmRequest(UUID.randomUUID().toString(), conv.id, conv.id, tool.name, tool.title, tool.kind, tool.inputDisplay(argsObj))) == "deny" else false
                val t0 = System.currentTimeMillis()
                val out = if (denied) com.kaitaz.app.tools.ToolOutput("Ditolak pengguna.", true)
                else runCatching { tool.run(argsObj, ToolContext(attTextMap, conv.id, conv.workspaceId)) }.getOrElse { com.kaitaz.app.tools.ToolOutput("Error: ${it.message}", true) }
                steps[idx] = steps[idx].copy(output = out.text, error = out.error, ms = System.currentTimeMillis() - t0, running = false, images = out.images)
                allSources.addAll(out.sources)
                out.images.forEach { artifacts.add(ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "image", tool.title, it)) }
                pushUi(force = true)
                apiMessages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", tc.id); put("content", out.text.take(settings.maxToolOutputChars)) })
            }
            if (round >= maxRounds) apiMessages.add(buildJsonObject { put("role", "system"); put("content", AgentPrompts.LIMIT_NOTE) })
        }

        val (finalText, thinkFromTags) = splitThinkTags(textBuf.toString())
        val finalReasoning = listOf(reasonBuf.toString(), thinkFromTags).filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }
        Regex("```(svg|mermaid|chart|html)\\s*\\n([\\s\\S]*?)```").findAll(finalText).forEachIndexed { i, m ->
            if (m.groupValues[2].isNotBlank()) artifacts.add(ArtifactItem("art_${msg.id.take(6)}_$i", m.groupValues[1], "${m.groupValues[1].uppercase()} #${i + 1}", m.groupValues[2].trim()))
        }
        val breakdown = Cost.calculate(totalPrompt, totalCompletion, totalCached, model, settings.usdToIdr)
        val durationMs = System.currentTimeMillis() - tStart
        val sourcesJson = if (allSources.isEmpty()) null else buildJsonArray { allSources.distinctBy { it.url }.forEach { s -> add(buildJsonObject { put("url", s.url); s.title?.let { put("title", it) } }) } }.toString()
        c.chats.upsertMessage(
            msg.copy(
                content = finalText, reasoning = finalReasoning, status = "DONE",
                promptTokens = totalPrompt, completionTokens = totalCompletion,
                reasoningTokens = totalReasoning.takeIf { it > 0 }, cachedTokens = totalCached.takeIf { it > 0 },
                durationMs = durationMs, costAmount = breakdown.total, currency = breakdown.currency,
                costRupiah = breakdown.rupiah, costEstimated = usageEstimated,
                toolTraceJson = ToolTrace.encode(steps), sourcesJson = sourcesJson, artifactsJson = ArtifactJson.encode(artifacts)
            ),
            conv.isPrivate
        )
        c.chats.logUsage(
            UsageLogEntity(
                conversationId = conv.id, conversationTitle = if (conv.isPrivate) "" else conv.title, isPrivate = conv.isPrivate,
                providerId = p.id, modelId = modelId, kind = "chat",
                inputTokens = totalPrompt, outputTokens = totalCompletion, cachedTokens = totalCached,
                costRupiah = breakdown.rupiah, estimated = usageEstimated
            )
        )
        // Auto-Title setelah balasan pertama selesai
        if (selected && settings.autoTitle && !conv.autoTitled && finalText.isNotBlank()) {
            maybeAutoTitle(conv, p, key, modelId, finalText)
        }
    }

    private fun maybeAutoTitle(conv: ConversationEntity, p: ProviderEntity, key: String, chatModelId: String, firstAnswer: String) {
        c.appScope.launch {
            val fresh = c.chats.getConversation(conv.id) ?: return@launch
            if (fresh.autoTitled) return@launch
            c.chats.updateConversation(fresh.copy(autoTitled = true))
            val firstUser = c.chats.getMessages(conv.id).firstOrNull { it.role == "user" }?.content.orEmpty()
            if (firstUser.isBlank()) return@launch
            val utilId = utilityModelId(p, chatModelId)
            runCatching {
                val body = buildJsonObject {
                    put("model", utilId); put("stream", false); put("max_tokens", 36)
                    put("messages", buildJsonArray {
                        add(buildJsonObject { put("role", "system"); put("content", "Buat judul singkat 3-6 kata dalam bahasa yang sama dengan percakapan. Jawab hanya judulnya, tanpa tanda kutip atau titik.") })
                        add(buildJsonObject { put("role", "user"); put("content", "Pengguna:\n${firstUser.take(800)}\n\nJawaban:\n${firstAnswer.take(800)}") })
                    })
                }
                val res = c.api.complete(p.baseUrl, key, body)
                val cleaned = res.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                    .trim().trim('"', '\'', '“', '”', '*', '#', ' ', '.').take(60)
                if (cleaned.isNotBlank()) {
                    c.chats.getConversation(conv.id)?.let { latest -> c.chats.updateConversation(latest.copy(title = cleaned, autoTitled = true)) }
                }
                val u = res.usage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(cleaned))
                val br = Cost.calculate(u.prompt, u.completion, u.cached, c.models.get(p.id, utilId), c.settings.state.value.usdToIdr)
                c.chats.logUsage(UsageLogEntity(conversationId = conv.id, conversationTitle = if (conv.isPrivate) "" else cleaned, isPrivate = conv.isPrivate, providerId = p.id, modelId = utilId, kind = "title", inputTokens = u.prompt, outputTokens = u.completion, cachedTokens = u.cached, costRupiah = br.rupiah, estimated = res.usage == null))
            }
        }
    }

    suspend fun draftWorkflow(request: String, currentJson: String?, availableTools: String): String {
        val p = c.providers.getActive() ?: error("Belum ada penyedia aktif")
        val key = c.providers.keyFor(p) ?: throw AppError.MissingKey
        val modelId = p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: error("Pilih model dulu")
        val sys = """Kamu merancang Alur Kerja (DAG JSON) untuk KAI Taz. Tipe langkah: ai, tool, code, if, loop, join, ask, note, http, subflow, delay, output. Alat aktif: $availableTools. Balas HANYA 1 objek JSON valid."""
        val user = if (currentJson != null) "Ubah alur ini:\n$currentJson\n\nPermintaan:\n$request" else "Buatkan alur untuk:\n$request"
        return c.api.complete(p.baseUrl, key, buildJsonObject {
            put("model", modelId); put("stream", false)
            put("messages", buildJsonArray { add(buildJsonObject { put("role", "system"); put("content", sys) }); add(buildJsonObject { put("role", "user"); put("content", user) }) })
        }).text
    }

    companion object {
        private val THINK_CLOSED = Regex("<think>([\\s\\S]*?)</think>", RegexOption.IGNORE_CASE)

        fun splitThinkTags(raw: String): Pair<String, String> {
            if (!raw.contains("<think>", ignoreCase = true)) return raw to ""
            val thinks = ArrayList<String>()
            var cleaned = THINK_CLOSED.replace(raw) { m -> thinks.add(m.groupValues[1].trim()); "" }
            val openIdx = cleaned.indexOf("<think>", ignoreCase = true)
            if (openIdx >= 0) {
                thinks.add(cleaned.substring(openIdx + 7).trim())
                cleaned = cleaned.substring(0, openIdx)
            }
            return cleaned.trim() to thinks.filter { it.isNotBlank() }.joinToString("\n")
        }

        fun parseSources(raw: String?): List<WebSource> = if (raw.isNullOrBlank()) emptyList() else runCatching {
            (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                WebSource((o["url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (o["title"] as? JsonPrimitive)?.contentOrNull)
            }
        }.getOrDefault(emptyList())
    }
}
