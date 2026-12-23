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
    val steps: List<ToolStep> = emptyList(), val status: String? = null, val agent: AgentState? = null
)

/** Pilihan jawaban untuk pertanyaan Agent. */
data class AskOption(val text: String, val note: String = "")

class ChatEngine(private val app: Application, private val c: AppContainer) {
    data class ConfirmRequest(
        val id: String, val convId: String, val key: String, val toolName: String,
        val toolTitle: String, val kind: String, val input: String, val runId: String? = null, val msgId: String? = null,
        /** Untuk kind "tanya" dan "biaya": pilihan yang ditampilkan; jawabannya boleh teks bebas. */
        val options: List<AskOption> = emptyList()
    ) { val isQuestion: Boolean get() = kind == "tanya" || kind == "biaya" }

    @Volatile var appVisible: Boolean = true
    private val _streams = MutableStateFlow<Map<String, StreamState>>(emptyMap())
    val streams: StateFlow<Map<String, StreamState>> = _streams.asStateFlow()
    private val _convStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val convStatus: StateFlow<Map<String, String>> = _convStatus.asStateFlow()
    private val _confirms = MutableStateFlow<Map<String, ConfirmRequest>>(emptyMap())
    val confirms: StateFlow<Map<String, ConfirmRequest>> = _confirms.asStateFlow()

    private val confirmWaiters = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val chatApprovedTools = ConcurrentHashMap<String, MutableSet<String>>()
    /** Arahan yang ditulis pengguna saat Agent sedang bekerja. */
    private val guidance = ConcurrentHashMap<String, java.util.concurrent.ConcurrentLinkedQueue<String>>()
    /** Gambar terakhir yang dibuat di tiap chat, termasuk yang jawabannya belum tersimpan. */
    private val lastGenerated = ConcurrentHashMap<String, String>()
    private val jobs = ConcurrentHashMap<String, Job>() // key = msgId (dukung Bandingkan 2 model paralel)

    suspend fun conversation(id: String): ConversationEntity? = c.chats.getConversation(id)
    fun isBusy(convId: String): Boolean = _streams.value.values.any { it.convId == convId }

    fun stop(convId: String) {
        _streams.value.values.filter { it.convId == convId }.forEach { jobs.remove(it.msgId)?.cancel() }
    }

    /** Kirim arahan ke Agent yang sedang bekerja. false bila tidak ada Agent yang berjalan di chat ini. */
    fun steer(convId: String, text: String): Boolean {
        val st = _streams.value.values.firstOrNull { it.convId == convId && it.agent != null } ?: return false
        val q = guidance.getOrPut(convId) { java.util.concurrent.ConcurrentLinkedQueue() }; q.add(text.trim())
        _streams.update { m -> m[st.msgId]?.let { m + (st.msgId to it.copy(agent = it.agent?.copy(pending = q.toList()))) } ?: m }
        return true
    }

    /** Gambar terakhir di chat: hasil AI atau lampiran, mana yang paling baru. */
    suspend fun lastImage(convId: String): File? {
        lastGenerated[convId]?.let { p -> File(p).takeIf { it.exists() }?.let { return it } }
        val atts = c.chats.getAttachments(convId).filter { it.kind == "image" }.groupBy { it.messageId }
        return c.chats.getMessages(convId).asReversed().firstNotNullOfOrNull { m ->
            (ArtifactJson.decode(m.artifactsJson).lastOrNull { it.kind == "image" }?.uriOrContent ?: atts[m.id]?.lastOrNull()?.localPath)?.let { File(it) }?.takeIf { it.exists() }
        }
    }

    suspend fun askConfirm(req: ConfirmRequest, timeoutMs: Long = 300_000L): String {
        if (!appVisible) c.notifier.workflow(req.convId, if (req.isQuestion) "Agent menunggu jawabanmu" else "Menunggu izin: ${req.toolTitle}", req.input.take(240))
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
        val history = c.chats.getMessages(conv.id).filter { it.role == "user" || (it.role == "assistant" && it.status !in SKIP_STATUS && it.isSelected && it.content.isNotBlank()) }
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            conv
        } finally {
            _convStatus.update { it - conv.id }
        }
    }

    /** Semua yang terkumpul selama satu jawaban, supaya hasil & biaya tetap tersimpan walau dihentikan atau gagal. */
    private class Turn(val msg: MessageEntity, val conv: ConversationEntity, val p: ProviderEntity, val modelId: String, val model: ModelEntity?) {
        val t0 = System.currentTimeMillis()
        val text = StringBuilder(); val reason = StringBuilder()
        val steps = ArrayList<ToolStep>(); val sources = ArrayList<WebSource>(); val artifacts = ArrayList<ArtifactItem>()
        var prompt = 0; var completion = 0; var reasoning = 0; var cached = 0; var estimated = false
        var toolCostRp = 0L
        /** Perkiraan token masukan putaran yang sedang berjalan; > 0 hanya setelah penyedia mulai menjawab. */
        var openPrompt = 0; var openTextStart = 0; var openReasonStart = 0
        var lastSave = System.currentTimeMillis()
        var agent: AgentState? = null
        val docRefs = ArrayList<DocChunk>()
        /** Pemakaian sebelum tugas dilanjutkan; sudah tercatat, jadi tidak dicatat dua kali. */
        var basePrompt = 0; var baseCompletion = 0; var baseCached = 0; var baseMs = 0L; var blocked: Set<String> = emptySet()
        fun extras(): List<ArtifactItem> = artifacts + listOfNotNull(agent?.toArtifact())
    }
    private fun spent(t: Turn): Long = Cost.calculate(t.prompt, t.completion, t.cached, t.model, c.settings.state.value.usdToIdr).rupiah + t.toolCostRp
    private fun agentNow(t: Turn): AgentState? = t.agent?.copy(spent = spent(t), activeMs = t.baseMs + System.currentTimeMillis() - t.t0, pending = guidance[t.conv.id]?.toList().orEmpty())
    /** Simpan kemajuan ke database supaya tidak hilang bila app dimatikan sistem. */
    private suspend fun persist(t: Turn) {
        t.lastSave = System.currentTimeMillis(); val (txt, think) = shownText(t); t.agent = agentNow(t)
        c.chats.upsertMessage(t.msg.copy(content = txt, reasoning = think.ifBlank { null }, toolTraceJson = ToolTrace.encode(t.steps), artifactsJson = ArtifactJson.encode(t.extras()),
            promptTokens = t.prompt.takeIf { it > 0 }, completionTokens = t.completion.takeIf { it > 0 }, cachedTokens = t.cached.takeIf { it > 0 }, costRupiah = spent(t).takeIf { it > 0 }), t.conv.isPrivate)
    }

    private fun shownText(t: Turn): Pair<String, String> {
        val (clean, think) = splitThinkTags(t.text.toString())
        return clean to listOf(t.reason.toString(), think).filter { it.isNotBlank() }.joinToString("\n")
    }

    private suspend fun finishTurn(t: Turn, status: String, error: String? = null): String {
        if (t.openPrompt > 0) { // putaran terputus di tengah: token tetap ditagih penyedia, jadi catat perkiraannya
            t.prompt += t.openPrompt
            t.completion += Tokens.estimate(t.text.substring(t.openTextStart)) + Tokens.estimate(t.reason.substring(t.openReasonStart))
            t.estimated = true; t.openPrompt = 0
        }
        val (text, think) = shownText(t)
        val s = c.settings.state.value
        t.agent = agentNow(t)?.let { a -> a.copy(pending = emptyList(), loggedPrompt = t.prompt, loggedCompletion = t.completion, loggedCached = t.cached, status = when (status) { "DONE" -> "selesai"; "STOPPED" -> "berhenti"; else -> "gagal" }, steps = if (status == "DONE") a.steps.map { if (it.status == "jalan") it.copy(status = "selesai") else it } else a.steps) }
        guidance.remove(t.conv.id)
        // Hanya potongan dokumen yang benar-benar dirujuk [n] yang jadi sumber.
        t.docRefs.forEachIndexed { i, ch -> if (text.contains("[${i + 1}]")) t.sources.add(WebSource("doc:${i + 1}", ch.title, ch.text.take(1200))) }
        Regex("```(svg|mermaid|chart|html)\\s*\\n([\\s\\S]*?)```").findAll(text).forEachIndexed { i, m ->
            if (m.groupValues[2].isNotBlank()) t.artifacts.add(ArtifactItem("art_${t.msg.id.take(6)}_$i", m.groupValues[1], "${m.groupValues[1].uppercase()} #${i + 1}", m.groupValues[2].trim()))
        }
        val br = Cost.calculate(t.prompt, t.completion, t.cached, t.model, s.usdToIdr)
        val used = t.prompt + t.completion > 0
        val sourcesJson = if (t.sources.isEmpty()) null else buildJsonArray { t.sources.distinctBy { it.url }.forEach { x -> add(buildJsonObject { put("url", x.url); x.title?.let { put("title", it) }; x.excerpt?.let { put("excerpt", it) } }) } }.toString()
        c.chats.upsertMessage(
            t.msg.copy(
                content = text, reasoning = think.ifBlank { null }, status = status, errorMessage = error,
                promptTokens = t.prompt.takeIf { used }, completionTokens = t.completion.takeIf { used },
                reasoningTokens = t.reasoning.takeIf { it > 0 }, cachedTokens = t.cached.takeIf { it > 0 },
                durationMs = t.baseMs + System.currentTimeMillis() - t.t0,
                costAmount = if (t.toolCostRp > 0L) null else br.total.takeIf { used }, currency = br.currency,
                costRupiah = (br.rupiah + t.toolCostRp).takeIf { used || t.toolCostRp > 0L }, costEstimated = t.estimated,
                toolTraceJson = ToolTrace.encode(t.steps.map { if (it.running) it.copy(running = false, error = true, output = it.output.ifBlank { "Dihentikan" }) else it }),
                sourcesJson = sourcesJson, artifactsJson = ArtifactJson.encode(t.extras())
            ), t.conv.isPrivate
        )
        val dp = t.prompt - t.basePrompt; val dc = t.completion - t.baseCompletion; val dk = (t.cached - t.baseCached).coerceAtLeast(0)
        if (dp + dc > 0) c.chats.logUsage(
            UsageLogEntity(
                conversationId = t.conv.id, conversationTitle = if (t.conv.isPrivate) "" else t.conv.title, isPrivate = t.conv.isPrivate,
                providerId = t.p.id, modelId = t.modelId, kind = "chat", inputTokens = dp, outputTokens = dc, cachedTokens = dk,
                costRupiah = Cost.calculate(dp, dc, dk, t.model, s.usdToIdr).rupiah, estimated = t.estimated
            )
        )
        return text
    }

    /** Catat pemakaian media. Tarif: pricePerUnit (per gambar/audio/video) + token bila penyedia melaporkannya. */
    suspend fun logMedia(conv: ConversationEntity?, p: ProviderEntity, modelId: String, model: ModelEntity?, kind: String, usage: UsageTokens? = null, estimateRp: Long? = null): Long {
        val rate = c.settings.state.value.usdToIdr
        val tok = usage?.let { Cost.calculate(it.prompt, it.completion, it.cached, model, rate).rupiah } ?: 0L
        val unit = (model?.pricePerUnit ?: 0.0).let { if (model?.currency.equals("USD", true)) it * rate else it }
        val rp = if (unit > 0.0) Math.round(unit) else estimateRp ?: if (kind == "image") MediaCaps.decode(model?.mediaJson).estimate("image") ?: tok else if (kind == "music") MediaCaps.decode(model?.mediaJson).estimate("music") ?: tok else tok
        c.chats.logUsage(UsageLogEntity(conversationId = conv?.id, conversationTitle = if (conv == null || conv.isPrivate) "" else conv.title, isPrivate = conv?.isPrivate == true, providerId = p.id, modelId = modelId, kind = kind, inputTokens = usage?.prompt ?: 0, outputTokens = usage?.completion ?: 0, costRupiah = rp, estimated = usage == null))
        return rp
    }

    /** Mengembalikan id pesan jawaban. */
    fun generate(
        conv: ConversationEntity, p: ProviderEntity, key: String, modelId: String, model: ModelEntity?,
        imageSize: String = "1024x1024", groupId: String? = null, selected: Boolean = true,
        /** Pesan Agent yang terputus; pekerjaannya diteruskan di pesan yang sama. */
        resume: MessageEntity? = null, repeatOutward: Boolean = false
    ): String {
        if (groupId == null) stop(conv.id)
        val msgId = resume?.id ?: c.chats.newId()
        val placeholder = resume?.copy(status = "STREAMING", errorMessage = null, providerId = p.id, modelId = modelId) ?: MessageEntity(
            msgId, conv.id, "assistant", "", status = "STREAMING",
            providerId = p.id, modelId = modelId, currency = model?.currency ?: p.currency,
            compareGroupId = groupId, isSelected = selected,
            createdAt = System.currentTimeMillis()
        )
        val turn = Turn(placeholder, conv, p, modelId, model)
        if (resume != null) {
            turn.text.append(resume.content); if (resume.content.isNotBlank()) turn.text.append("\n\n")
            turn.reason.append(resume.reasoning.orEmpty()); turn.steps.addAll(ToolTrace.decode(resume.toolTraceJson).map { if (it.running) it.copy(running = false, error = true, output = "Dihentikan") else it })
            turn.artifacts.addAll(ArtifactJson.decode(resume.artifactsJson).filter { it.kind !in setOf(AgentState.KIND, "svg", "mermaid", "chart", "html") }); turn.sources.addAll(parseSources(resume.sourcesJson).filter { !it.url.startsWith("doc:") })
            turn.prompt = resume.promptTokens ?: 0; turn.completion = resume.completionTokens ?: 0; turn.cached = resume.cachedTokens ?: 0
            AgentState.of(resume.artifactsJson)?.let { turn.basePrompt = it.loggedPrompt; turn.baseCompletion = it.loggedCompletion; turn.baseCached = it.loggedCached }
            turn.baseMs = resume.durationMs ?: AgentState.of(resume.artifactsJson)?.activeMs ?: 0L
            turn.toolCostRp = ((resume.costRupiah ?: 0L) - Cost.calculate(turn.prompt, turn.completion, turn.cached, model, c.settings.state.value.usdToIdr).rupiah).coerceAtLeast(0L)
            turn.agent = AgentState.of(resume.artifactsJson)?.copy(status = "jalan")
            if (!repeatOutward) turn.blocked = AgentState.unsure(turn.steps).map { it.name + "|" + it.code }.toSet()
        }
        _streams.update { it + (msgId to StreamState(msgId, conv.id, modelId, status = "Menyiapkan…")) }
        val job = c.appScope.launch(start = CoroutineStart.LAZY) {
            StreamService.start(app)
            try {
                c.chats.upsertMessage(placeholder, conv.isPrivate)
                when (conv.activeMode) {
                    "image" -> handleImageMode(turn, key, imageSize)
                    "tts" -> handleTtsMode(turn, key)
                    "stt" -> handleSttMode(turn, key)
                    "video", "music" -> handleAsyncMediaMode(turn, key)
                    else -> handleChatAgentLoop(turn, key, selected, resume != null, repeatOutward)
                }
            } catch (_: CancellationException) {
                // Coroutine ini sudah batal; tanpa NonCancellable, penyimpanan ikut batal dan teks hilang.
                withContext(NonCancellable) { finishTurn(turn, "STOPPED") }
            } catch (e: Exception) {
                withContext(NonCancellable) { finishTurn(turn, "ERROR", e.message ?: e.javaClass.simpleName) }
            } finally {
                withContext(NonCancellable) {
                    runCatching { c.chats.touch(conv.id) }
                    jobs.remove(msgId); lastGenerated.remove(conv.id)
                    _streams.update { it - msgId }
                    StreamService.stopIfIdle(c)
                }
            }
        }
        jobs[msgId] = job
        job.start()
        return msgId
    }

    private fun setStatus(t: Turn, status: String) = _streams.update { it + (t.msg.id to StreamState(t.msg.id, t.conv.id, t.modelId, steps = t.steps.toList(), status = status)) }
    private suspend fun options(t: Turn, kind: String): MediaOptions? = MediaOptions.of(lastUser(t)?.artifactsJson)?.takeIf { it.kind == kind }
    private suspend fun lastUser(t: Turn) = c.chats.getMessages(t.conv.id).lastOrNull { it.role == "user" }

    private suspend fun finishMedia(t: Turn, caption: String, art: ArtifactItem?, kind: String, usage: UsageTokens? = null, estimateRp: Long? = null) = withContext(NonCancellable) {
        val rp = logMedia(t.conv, t.p, t.modelId, t.model, kind, usage, estimateRp)
        c.chats.upsertMessage(
            t.msg.copy(content = caption, durationMs = System.currentTimeMillis() - t.t0, artifactsJson = art?.let { ArtifactJson.encode(listOf(it)) }, status = "DONE",
                promptTokens = usage?.prompt, completionTokens = usage?.completion, costRupiah = rp, costEstimated = usage == null), t.conv.isPrivate
        )
    }

    /** Buat/edit gambar lalu simpan ke berkas. Dipakai mode Gambar dan alat buat_gambar. */
    suspend fun createImage(p: ProviderEntity, key: String, modelId: String, prompt: String, size: String, ref: File?): Pair<String, GeneratedImageResult> {
        val res = c.api.generateImage(p.baseUrl, key, modelId, prompt, size = size, referenceImage = ref)
        val out = File(app.filesDir, "generated/gen_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}.png").apply { parentFile?.mkdirs() }
        withContext(Dispatchers.IO) {
            when {
                !res.b64.isNullOrBlank() -> out.writeBytes(Base64.decode(res.b64, Base64.DEFAULT))
                !res.url.isNullOrBlank() -> out.writeBytes(c.api.downloadBytes(res.url))
                else -> error("Penyedia tidak mengembalikan data gambar.")
            }
        }
        return out.absolutePath to res
    }

    private suspend fun handleImageMode(t: Turn, key: String, imageSize: String) {
        val u = lastUser(t); val prompt = u?.content.orEmpty()
        val ref = u?.let { m -> c.chats.getAttachments(t.conv.id).lastOrNull { it.messageId == m.id && it.kind == "image" }?.localPath ?: MediaOptions.of(m.artifactsJson)?.image }?.let { File(it) }?.takeIf { it.exists() }
        setStatus(t, if (ref != null) "Mengedit gambar…" else "Membuat gambar…")
        val (path, res) = createImage(t.p, key, t.modelId, prompt, if (ref != null) sizeOf(ref) else imageSize, ref)
        val caption = (if (ref != null) "Diedit dari gambar sebelumnya." else "Gambar selesai dibuat ($imageSize).") + if (res.revisedPrompt.isNullOrBlank()) "" else "\n\n*Prompt:* ${res.revisedPrompt}"
        finishMedia(t, caption, ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "image", prompt.take(40).ifBlank { "Gambar AI" }, path), "image", res.usage)
    }

    /** Ukuran hasil edit mengikuti bentuk gambar asalnya. */
    fun sizeOf(f: File): String {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeFile(f.path, o)
        val r = if (o.outHeight > 0) o.outWidth.toDouble() / o.outHeight else 1.0
        return if (r > 1.25) "1792x1024" else if (r < 0.8) "1024x1792" else "1024x1024"
    }

    private suspend fun handleTtsMode(t: Turn, key: String) {
        val text = lastUser(t)?.content.orEmpty(); val s = c.settings.state.value
        setStatus(t, "Menghasilkan suara…")
        val out = File(app.filesDir, "generated/tts_${System.currentTimeMillis()}.mp3")
        try { c.api.generateSpeech(t.p.baseUrl, key, t.modelId, text, s.ttsVoice, s.ttsSpeed, out) } catch (e: Throwable) { out.delete(); throw e }
        finishMedia(t, "Audio selesai dibuat (suara ${s.ttsVoice}, ${out.length() / 1024} KB).", ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "audio", text.take(40), out.absolutePath), "tts")
    }

    private suspend fun handleSttMode(t: Turn, key: String) {
        val atts = c.chats.getAttachments(t.conv.id).filter { it.kind == "audio" }; val u = lastUser(t)
        val audio = atts.lastOrNull { it.messageId == u?.id } ?: atts.lastOrNull() ?: error("Rekam suara atau lampirkan file audio dulu untuk mode Transkrip.")
        setStatus(t, "Mentranskrip audio…")
        val txt = c.api.transcribeAudio(t.p.baseUrl, key, t.modelId, File(audio.localPath), c.settings.state.value.sttLanguage)
        finishMedia(t, "### Hasil Transkrip (${audio.fileName})\n\n$txt", null, "stt")
    }

    private suspend fun handleAsyncMediaMode(t: Turn, key: String) {
        val kind = t.conv.activeMode; val isVideo = kind == "video"
        val o = options(t, kind) ?: MediaOptions(kind, lastUser(t)?.content.orEmpty())
        setStatus(t, if (isVideo) "Mengirim permintaan video…" else "Menyusun lagu, biasanya 2–3 menit…")
        val img = o.image?.let { File(it) }?.takeIf { it.exists() }?.let { withContext(Dispatchers.IO) { c.api.dataUrl(it) } }
        val body = if (isVideo) MediaPayload.video(t.modelId, o, img) else MediaPayload.music(t.modelId, o, MediaCaps.decode(t.model?.mediaJson).lyricsRequired)
        // Tidak semua model menerima berkas gambar sebagai bingkai pertama; bila ditolak (gratis), kirim sebagai gambar acuan.
        val retry = if (isVideo && img != null) MediaPayload.video(t.modelId, o, img, asReference = true) else null
        val f = c.api.generateMedia(t.p.baseUrl, key, isVideo, body, File(app.filesDir, "generated/${kind}_${System.currentTimeMillis()}"), retry) { setStatus(t, it) }
        val caps = MediaCaps.decode(t.model?.mediaJson)
        val est = o.estimateRp ?: caps.estimate(kind, o.duration ?: caps.durations.firstOrNull() ?: 6, o.resolution ?: caps.resolutions.firstOrNull().orEmpty())
        finishMedia(t, "${if (isVideo) "Video" else "Lagu"} selesai dibuat.", ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", if (isVideo) "video" else "audio", o.prompt.ifBlank { if (isVideo) "Video AI" else "Lagu AI" }.take(40), f.absolutePath), kind, estimateRp = est)
        if (!appVisible) c.notifier.workflow(t.msg.id, if (isVideo) "Videonya sudah jadi" else "Lagunya sudah jadi", o.prompt.take(120))
    }

    /** Permintaan teks singkat, misalnya membantu menulis lirik. */
    suspend fun quickText(p: ProviderEntity, system: String, user: String): String {
        val key = c.providers.keyFor(p) ?: throw AppError.MissingKey
        val all = c.models.getAll(p.id).filter { !it.imageGen && !it.tts && !it.stt && !it.videoGen && !it.musicGen }
        val m = all.firstOrNull { it.id == p.lastModelId } ?: all.firstOrNull() ?: error("Tidak ada model teks di penyedia ini")
        val body = buildJsonObject { put("model", m.id); put("stream", false); put("messages", buildJsonArray { add(buildJsonObject { put("role", "system"); put("content", system) }); add(buildJsonObject { put("role", "user"); put("content", user) }) }) }
        val res = c.api.complete(p.baseUrl, key, body); val u = res.usage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(res.text))
        c.chats.logUsage(UsageLogEntity(providerId = p.id, modelId = m.id, kind = "chat", conversationTitle = "Bantuan lirik", inputTokens = u.prompt, outputTokens = u.completion, costRupiah = Cost.calculate(u.prompt, u.completion, u.cached, m, c.settings.state.value.usdToIdr).rupiah, estimated = res.usage == null))
        return splitThinkTags(res.text).first
    }

    private class Context(val messages: ArrayList<JsonObject>, val attachments: Map<String, String>)

    private suspend fun buildContext(t: Turn, tools: List<com.kaitaz.app.tools.AgentTool>, agent: Boolean, docs: List<RefDoc>): Context {
        val conv = t.conv; val s = c.settings.state.value
        val raw = c.chats.getMessages(conv.id).filter {
            it.id != t.msg.id && it.status !in SKIP_STATUS && (it.role == "user" || (it.role == "assistant" && it.isSelected && it.content.isNotBlank()))
        }
        val sumIdx = conv.summaryUpToMessageId?.let { sid -> raw.indexOfFirst { it.id == sid } } ?: -1
        val useSummary = !conv.summary.isNullOrBlank() && sumIdx >= 0
        val history = if (useSummary) raw.drop(sumIdx + 1) else raw
        val atts = c.chats.getAttachments(conv.id); val attByMsg = atts.groupBy { it.messageId }
        val ws = conv.workspaceId?.let { c.workspaces.get(it) }
        val texts = docs.associate { it.name to it.text } + atts.filter { !it.extractedText.isNullOrBlank() }.associate { it.fileName to it.extractedText.orEmpty() }
        val pinned = c.notes.getAll().filter { it.pinnedToContext && (it.conversationId == conv.id || (conv.workspaceId != null && it.workspaceId == conv.workspaceId) || (it.conversationId == null && it.workspaceId == null)) }.take(4)
        // Pertanyaan sekarang + sebelumnya, supaya "kalau yang kedua?" tetap menemukan topiknya.
        val query = history.filter { it.role == "user" }.takeLast(2).asReversed().joinToString(" ") { it.content.take(600) }
        val (memories, moreMem) = c.notes.memoriesForQuery(conv.workspaceId, query)
        val found = docs.filter { !DocIndex.isWhole(it) }.let { long -> if (long.isEmpty()) emptyList() else withContext(Dispatchers.Default) { DocIndex.search(long, query, 8) } }

        val sys = buildString {
            append(AgentPrompts.guide(tools.map { it.name }.toSet()))
            if (agent) append("\n\n").append(if (tools.isEmpty()) AgentPrompts.AGENT_NO_TOOLS else AgentPrompts.AGENT)
            append("\n\nHari ini: ").append(com.kaitaz.app.tools.DateTimeTool.today())
            ws?.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("\n\n[Ruang Kerja: ${ws.name}]\n$it") }
            conv.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("\n\n$it") }
            if (memories.isNotEmpty()) { append("\n\n[Memori Kunci]\n"); memories.forEach { append("- ${it.key}: ${it.value}\n") }; if (moreMem > 0) append("($moreMem fakta lain tersimpan; cari dengan cari_catatan bila perlu)\n") }
            if (pinned.isNotEmpty()) { append("\n\n[Catatan Lokal Aktif]\n"); pinned.forEach { append("### ${it.title}\n${it.content.take(4000)}\n\n") } }
            if (docs.isNotEmpty()) {
                append("\n\n").append(AgentPrompts.DOCS).append("\n")
                docs.filter { DocIndex.isWhole(it) }.forEach { d -> t.docRefs.add(DocChunk(d.name, "utuh", d.text)); append("\n[${t.docRefs.size}] ${d.name} (utuh)\n${d.text}\n") }
                val long = docs.filter { !DocIndex.isWhole(it) }
                if (long.isNotEmpty()) append("\nDokumen panjang yang bisa dicari: ${long.joinToString { it.name }}\n")
                found.forEach { ch -> t.docRefs.add(ch); append("\n[${t.docRefs.size}] ${ch.title}\n${ch.text}\n") }
            }
            if (useSummary) append("\n\n[Ringkasan Percakapan Sebelumnya]\n").append(conv.summary!!.trim())
        }

        val maxCtx = (t.model?.contextLength?.takeIf { it > 4096 } ?: 128_000) - 2048
        val budget = minOf(s.contextBudget.coerceAtLeast(4000), maxCtx)
        var used = Tokens.estimate(sys)
        val kept = ArrayList<MessageEntity>()
        for (m in history.asReversed()) {
            val est = Tokens.estimate(m.content) + attByMsg[m.id].orEmpty().sumOf { it.estTokens.coerceAtLeast(Tokens.estimate(it.extractedText)) }
            if (kept.isNotEmpty() && used + est > budget) break
            kept.add(m); used += est
        }
        kept.reverse()
        while (kept.isNotEmpty() && kept.first().role == "assistant") kept.removeAt(0)

        // Gambar dari beberapa pesan terakhir ikut dikirim lagi, supaya pertanyaan lanjutan tetap bisa melihatnya.
        val sendImages = if (t.model?.vision == true) kept.asReversed().flatMap { m -> attByMsg[m.id].orEmpty().filter { it.kind == "image" } }.take(MAX_IMAGES).map { it.id }.toSet() else emptySet()
        val out = ArrayList<JsonObject>()
        out.add(buildJsonObject { put("role", "system"); put("content", sys) })
        kept.forEach { m ->
            val files = attByMsg[m.id].orEmpty()
            val imgs = files.filter { it.id in sendImages && File(it.localPath).exists() }
            val note = files.filter { it.kind == "image" && it !in imgs }.joinToString("\n") { "[Gambar terlampir, tidak dikirim${if (t.model?.vision == true) " ulang" else ": model ini tidak bisa melihat gambar"}: ${it.fileName}]" }
            val doc = files.filter { !it.extractedText.isNullOrBlank() }.joinToString("\n\n") { "[Lampiran: ${it.fileName}]\n${it.extractedText}" }
            val text = listOf(m.content, doc, note).filter { it.isNotBlank() }.joinToString("\n\n")
            if (imgs.isEmpty()) out.add(buildJsonObject { put("role", m.role); put("content", text) })
            else {
                val parts = withContext(Dispatchers.IO) { imgs.map { Base64.encodeToString(File(it.localPath).readBytes(), Base64.NO_WRAP) } }
                out.add(buildJsonObject {
                    put("role", m.role)
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", text.ifBlank { "Lihat gambar ini." }) })
                        parts.forEach { b64 -> add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,$b64") }) }) }
                    })
                })
            }
        }
        return Context(out, texts)
    }

    private class InnerTool(name: String, title: String, kind: String, private val desc: String, private val schema: JsonObject, timeoutMs: Long = 60_000L, private val block: suspend (JsonObject) -> com.kaitaz.app.tools.ToolOutput) :
        com.kaitaz.app.tools.AgentTool(name, title, kind, false, false, true, timeoutMs) {
        override fun definition() = com.kaitaz.app.tools.ToolJson.function(name, desc, schema)
        override fun inputDisplay(args: JsonObject) = argStr(args, "query", "pertanyaan", "id").ifEmpty { prettyArgs(args) }
        override suspend fun run(args: JsonObject, ctx: ToolContext) = block(args)
    }
    private fun schemaOf(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun out(s: String, err: Boolean = false) = com.kaitaz.app.tools.ToolOutput(s, err)

    private fun docTool(t: Turn, docs: List<RefDoc>) = InnerTool(AgentPrompts.SEARCH_DOCS, "Cari dokumen", "doc", "Cari di dokumen acuan proyek. Pakai kata kunci yang mungkin tertulis di dokumennya, bukan kalimat tanya. Hasil bernomor [n] untuk dirujuk di jawaban.",
        schemaOf("""{"type":"object","properties":{"query":{"type":"string"},"dokumen":{"type":"string","description":"Nama dokumen, kosongkan untuk semua"}},"required":["query"]}""")) { a ->
        val q = com.kaitaz.app.tools.AgentTool.argStr(a, "query"); val name = com.kaitaz.app.tools.AgentTool.argStr(a, "dokumen")
        val hits = DocIndex.search(docs.filter { name.isBlank() || it.name.contains(name, true) }.ifEmpty { docs }, q, 6)
        if (hits.isEmpty()) out("Tidak ada bagian yang cocok dengan \"$q\". Coba kata kunci lain.") else out(hits.joinToString("\n\n") { ch -> val i = t.docRefs.indexOf(ch).let { if (it >= 0) it else { t.docRefs.add(ch); t.docRefs.lastIndex } }; "[${i + 1}] ${ch.title}\n${ch.text}" })
    }

    private fun agentTools(t: Turn, push: () -> Unit): List<com.kaitaz.app.tools.AgentTool> = listOf(
        InnerTool(AgentPrompts.PLAN, "Rencana", "agent", "Buat atau perbarui rencana di panel tugas. Selalu kirim SEMUA langkah beserta status terbarunya.",
            schemaOf("""{"type":"object","properties":{"langkah":{"type":"array","items":{"type":"object","properties":{"teks":{"type":"string"},"status":{"type":"string","enum":["belum","jalan","selesai","gagal"]},"catatan":{"type":"string","description":"Hasil singkat, opsional"}},"required":["teks","status"]}}},"required":["langkah"]}""")) { a ->
            val s = AgentState.parseSteps(a); if (s.isEmpty()) out("Error: isi `langkah` dengan daftar langkah.", true) else { t.agent = t.agent?.copy(steps = s); push(); out("Rencana diperbarui.") }
        },
        InnerTool(AgentPrompts.CHECK, "Pemeriksaan akhir", "agent", "Catat hasil pemeriksaan akhir terhadap tiap permintaan pengguna.",
            schemaOf("""{"type":"object","properties":{"pemeriksaan":{"type":"array","items":{"type":"object","properties":{"teks":{"type":"string"},"lolos":{"type":"boolean"},"catatan":{"type":"string"}},"required":["teks","lolos"]}}},"required":["pemeriksaan"]}""")) { a ->
            val ch = AgentState.parseChecks(a); if (ch.isEmpty()) out("Error: isi `pemeriksaan`.", true) else { t.agent = t.agent?.copy(checks = ch); push(); out(if (ch.all { it.ok }) "Semua lolos. Tulis jawaban akhirnya sekarang." else "Ada yang tidak lolos. Perbaiki bila masih bisa; kalau tidak, sebutkan apa adanya di jawaban akhir.") }
        },
        InnerTool(AgentPrompts.ASK, "Bertanya", "agent", "Tanyakan satu hal ke pengguna dan tunggu jawabannya. Hanya bila jawabannya benar-benar menentukan hasil.",
            schemaOf("""{"type":"object","properties":{"pertanyaan":{"type":"string"},"pilihan":{"type":"array","items":{"type":"object","properties":{"teks":{"type":"string"},"keterangan":{"type":"string"}},"required":["teks"]}}},"required":["pertanyaan"]}"""), 31 * 60_000L) { a ->
            val q = com.kaitaz.app.tools.AgentTool.argStr(a, "pertanyaan")
            val opts = (a["pilihan"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonPrimitive)?.contentOrNull?.let { AskOption(it) } ?: (e as? JsonObject)?.let { o -> AskOption(com.kaitaz.app.tools.AgentTool.argStr(o, "teks", "text").ifBlank { return@mapNotNull null }, com.kaitaz.app.tools.AgentTool.argStr(o, "keterangan")) } }.take(5)
            if (q.isBlank()) return@InnerTool out("Error: pertanyaan kosong", true)
            t.agent = t.agent?.copy(status = "tanya"); push(); persist(t)
            val r = askConfirm(ConfirmRequest(UUID.randomUUID().toString(), t.conv.id, t.conv.id, AgentPrompts.ASK, "Pertanyaan", "tanya", q, msgId = t.msg.id, options = opts), 30 * 60_000L)
            t.agent = t.agent?.copy(status = "jalan", guidance = if (r == "deny") t.agent!!.guidance else t.agent!!.guidance + "$q → $r"); push()
            out(if (r == "deny") "Pengguna tidak menjawab. Putuskan sendiri dengan asumsi yang wajar dan sebutkan asumsinya." else "Jawaban pengguna: $r")
        },
        InnerTool(AgentPrompts.OPEN_RESULT, "Buka hasil", "agent", "Baca lagi hasil alat sebelumnya yang dipersingkat.",
            schemaOf("""{"type":"object","properties":{"id":{"type":"string","description":"mis. h3"},"mulai":{"type":"integer","description":"posisi huruf awal, bawaan 0"}},"required":["id"]}""")) { a ->
            val i = com.kaitaz.app.tools.AgentTool.argStr(a, "id").removePrefix("h").toIntOrNull(); val from = (a["mulai"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
            val o = i?.let { t.steps.getOrNull(it) }?.output; if (o == null) out("Hasil itu tidak ada.", true) else out(o.drop(from).take(8000) + if (o.length > from + 8000) "\n…(lanjutkan dengan mulai=${from + 8000})" else "")
        }
    )

    private suspend fun handleChatAgentLoop(t: Turn, key: String, selected: Boolean, resumed: Boolean = false, repeatOutward: Boolean = false) {
        val conv = t.conv; val p = t.p; val model = t.model; val settings = c.settings.state.value
        val agent = conv.activeMode == "agent"
        var pushNow: () -> Unit = {}
        val docs = RefDoc.decode(conv.workspaceId?.let { c.workspaces.get(it) }?.refDocsJson)
        var tools = c.tools.forRequest(conv, p, model)
        if (model?.tools != false) {
            if (docs.any { !DocIndex.isWhole(it) }) tools = tools + docTool(t, docs)
            if (agent) tools = tools + agentTools(t) { pushNow() }
        }
        val hidden = setOf(AgentPrompts.PLAN, AgentPrompts.CHECK, AgentPrompts.OPEN_RESULT)
        val ctx = buildContext(t, tools, agent, docs)
        val messages = ctx.messages; val toolMsgs = ArrayList<Pair<Int, Int>>()
        if (agent && t.agent == null) t.agent = AgentState(goal = lastUser(t)?.content.orEmpty().take(600), cap = settings.agentCostCapRp * 3)
        if (resumed) messages.add(buildJsonObject { put("role", "user"); put("content", AgentState.resumeNote(t.agent ?: AgentState(), t.steps, shownText(t).first, repeatOutward)) })
        // Batas biaya dihitung ulang sejak dilanjutkan, supaya tidak langsung berhenti lagi.
        if (resumed) t.agent = t.agent?.let { if (it.cap > 0 && spent(t) >= it.cap * 8 / 10) it.copy(cap = spent(t) + settings.agentCostCapRp.coerceAtLeast(500)) else it }
        val maxRounds = if (agent) (settings.maxAgentSteps * 2).coerceIn(20, 40) else settings.maxAgentSteps.coerceIn(1, 20)
        val maxCalls = if (agent) maxOf(40, settings.maxToolCalls) else settings.maxToolCalls.coerceAtLeast(1)
        var useReasoning = model?.reasoning == true
        var round = 0; var calls = 0; var lastRound = false; var finish: String? = null

        while (true) {
            round++
            val body = buildJsonObject {
                put("model", t.modelId); put("stream", true)
                put("stream_options", buildJsonObject { put("include_usage", true) })
                if (settings.maxOutputTokens > 0) put("max_tokens", settings.maxOutputTokens)
                put("messages", JsonArray(messages))
                if (tools.isNotEmpty() && !lastRound) put("tools", buildJsonArray { tools.forEach { add(it.definition()) } })
                if (p.baseUrl.contains("kenari.id", ignoreCase = true) && settings.kenariWebSearch) put("enable_search", true)
                val eff = conv.reasoningEffort.ifBlank { settings.reasoningEffort }
                if (useReasoning && eff in setOf("none", "low", "medium", "high")) put("reasoning_effort", eff)
            }
            val promptEst = Tokens.estimate(body.toString().replace(Regex("base64,[A-Za-z0-9+/=]+"), "")) + 850 * Regex("\"image_url\":\\{").findAll(body.toString()).count()
            val acc = ToolCallAccumulator(); val roundText = StringBuilder()
            var roundUsage: UsageTokens? = null; var roundError: AppError? = null; var lastPush = 0L
            t.openPrompt = 0; t.openTextStart = t.text.length; t.openReasonStart = t.reason.length
            fun pushUi(status: String? = null, force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastPush < 45L) return
                lastPush = now
                val (txt, think) = shownText(t)
                _streams.update { it + (t.msg.id to StreamState(t.msg.id, conv.id, t.modelId, txt, think, t.steps.toList(), status, agentNow(t))) }
            }
            pushNow = { pushUi(force = true) }

            var attempt = 0
            while (true) {
                roundError = null
                c.api.streamChat(p.baseUrl, key, body).collect { ev ->
                    if (ev !is ChatEvent.Error && ev !is ChatEvent.Done) t.openPrompt = promptEst
                    when (ev) {
                        is ChatEvent.TextDelta -> {
                            t.text.append(ev.text); roundText.append(ev.text); pushUi()
                            // Simpan berkala: kalau app dimatikan sistem, teks yang sudah keluar tidak hilang.
                            val now = System.currentTimeMillis()
                            if (now - t.lastSave > 4000L) persist(t)
                        }
                        is ChatEvent.ReasoningDelta -> { t.reason.append(ev.text); pushUi("Berpikir…") }
                        is ChatEvent.ToolCallDelta -> acc.add(ev)
                        is ChatEvent.Usage -> roundUsage = ev.tokens
                        is ChatEvent.Error -> roundError = ev.error
                        is ChatEvent.Done -> finish = ev.finishReason
                    }
                }
                val err = roundError ?: break
                val nothingYet = roundText.isEmpty() && acc.isEmpty()
                if (nothingYet && err is AppError.RateLimited && attempt < 2) {
                    attempt++
                    for (sec in err.retryAfterSec.coerceIn(1, 15) downTo 1) { pushUi("Batas laju (429). Mencoba lagi dalam $sec dtk…", force = true); delay(1000) }
                    continue
                }
                if (nothingYet && err is AppError.UpstreamBusy && attempt < 3) {
                    attempt++
                    pushUi("Server sibuk, mencoba lagi ($attempt/3)…", force = true); delay(1800L * attempt)
                    continue
                }
                break
            }
            roundError?.let { err ->
                if (err is AppError.Http && roundText.isEmpty()) {
                    if (useReasoning && ModelSupport.rejectsReasoning(err.code, err.body)) { useReasoning = false; round--; pushUi("Melanjutkan tanpa pengaturan penalaran…", force = true); return@let }
                    if (tools.isNotEmpty() && ModelSupport.rejectsTools(err.code, err.body)) {
                        if (agent) messages[0] = buildJsonObject { put("role", "system"); put("content", (messages[0]["content"] as JsonPrimitive).content.replace(AgentPrompts.AGENT, AgentPrompts.AGENT_NO_TOOLS)) }
                        tools = emptyList(); round--; pushUi("Model ini tidak mendukung alat, melanjutkan tanpa alat…", force = true)
                        // Hanya diingat bila belum ada alat yang pernah berhasil di jawaban ini.
                        if (t.steps.isEmpty()) runCatching { c.models.setTools(p.id, t.modelId, false) }
                        return@let
                    }
                }
                throw err
            }
            if (roundError != null) continue

            val u = roundUsage ?: UsageTokens(promptEst, Tokens.estimate(roundText.toString()) + Tokens.estimate(t.reason.substring(t.openReasonStart))).also { t.estimated = true }
            t.prompt += u.prompt; t.completion += u.completion; t.reasoning += u.reasoning; t.cached += u.cached
            t.openPrompt = 0
            val steer = guidance.remove(conv.id)?.toList().orEmpty()
            fun addGuidance() { if (steer.isEmpty()) return; messages.add(buildJsonObject { put("role", "user"); put("content", "Arahan baru dari pengguna (ikuti mulai langkah berikutnya, sesuaikan rencana bila perlu):\n" + steer.joinToString("\n") { "- $it" }) }); t.agent = t.agent?.copy(guidance = t.agent!!.guidance + steer) }
            if (acc.isEmpty() && steer.isNotEmpty() && !lastRound && round < maxRounds) {
                messages.add(buildJsonObject { put("role", "assistant"); put("content", roundText.toString()) }); addGuidance(); t.text.append("\n\n"); continue
            }
            if (acc.isEmpty() || lastRound) break

            val requested = acc.result()
            val parsed = requested.map { tc -> runCatching { Json.parseToJsonElement(tc.arguments) as JsonObject }.getOrNull() }
            messages.add(buildJsonObject {
                put("role", "assistant"); put("content", roundText.toString())
                put("tool_calls", buildJsonArray { requested.forEachIndexed { i, tc -> add(buildJsonObject { put("id", tc.id); put("type", "function"); put("function", buildJsonObject { put("name", tc.name); put("arguments", if (parsed[i] == null) "{}" else tc.arguments) }) }) } })
            })
            if (t.text.isNotEmpty() && !t.text.endsWith("\n")) t.text.append("\n\n")
            requested.forEachIndexed { i, tc ->
                fun reply(text: String) = messages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", tc.id); put("content", text) })
                val tool = tools.firstOrNull { it.name == tc.name }
                val args = parsed[i]
                when {
                    tool == null -> reply("Error: alat \"${tc.name}\" tidak ada. Alat yang tersedia: ${tools.joinToString { it.name }}")
                    args == null -> {
                        t.steps.add(ToolStep(tool.name, tc.arguments.take(500), "Isian alat bukan JSON yang valid; model diminta mengulang.", true, kind = tool.kind, title = tool.title))
                        reply("Error: argumen bukan JSON valid (mungkin terpotong). Panggil lagi alat ini dengan objek JSON yang lengkap dan benar.")
                    }
                    tool.name in hidden -> reply(runTool(tool, args, ToolContext(emptyMap(), conv.id, conv.workspaceId)).text)
                    calls >= maxCalls -> reply("Error: batas $maxCalls pemakaian alat per jawaban tercapai.")
                    else -> {
                        val idx = t.steps.size; val input = tool.inputDisplay(args)
                        if ("${tool.name}|$input" in t.blocked) { reply("Permintaan ini sudah sempat dikirim sebelum tugas terputus. Pengguna memilih tidak mengirim ulang; anggap langkah ini selesai dan lanjutkan."); return@forEachIndexed }
                        calls++
                        t.steps.add(ToolStep(tool.name, input, running = true, kind = tool.kind, title = tool.title))
                        val needsConfirm = when (settings.confirmPolicy) { "auto_approve" -> false; "read_only" -> tool.confirm && !tool.readOnly; else -> tool.confirm } && (tool.name !in chatApprovedTools[conv.id].orEmpty())
                        pushUi(if (needsConfirm) "Menunggu izin: ${tool.title}" else "Menjalankan ${tool.title}…", force = true)
                        val denied = needsConfirm && askConfirm(ConfirmRequest(UUID.randomUUID().toString(), conv.id, conv.id, tool.name, tool.title, tool.kind, input, msgId = t.msg.id)) == "deny"
                        if (needsConfirm && !denied) pushUi("Menjalankan ${tool.title}…", force = true)
                        if (agent && !denied) persist(t) // bila app mati saat alat berjalan, kita tahu langkah ini belum pasti selesai
                        val t1 = System.currentTimeMillis()
                        val out = if (denied) com.kaitaz.app.tools.ToolOutput("Ditolak pengguna.", true) else runTool(tool, args, com.kaitaz.app.tools.ToolContext(ctx.attachments, conv.id, conv.workspaceId))
                        t.steps[idx] = t.steps[idx].copy(output = out.text, error = out.error, ms = System.currentTimeMillis() - t1, running = false, images = out.images)
                        t.toolCostRp += out.costRp
                        t.sources.addAll(out.sources)
                        out.images.lastOrNull()?.let { lastGenerated[conv.id] = it }
                        out.images.forEach { t.artifacts.add(ArtifactItem("art_${UUID.randomUUID().toString().take(6)}", "image", tool.title, it)) }
                        pushUi(force = true)
                        toolMsgs.add(messages.size to idx)
                        reply(out.text.let { if (it.length > settings.maxToolOutputChars) it.take(settings.maxToolOutputChars) + "\n…(dipotong)" else it })
                    }
                }
            }
            addGuidance()
            if (agent) { AgentContext.compact(messages, toolMsgs); persist(t) }
            val spentRp = spent(t); val cap = if (agent) t.agent?.cap ?: 0L else settings.agentCostCapRp
            var stopForCost = cap > 0 && spentRp >= cap
            if (agent && cap > 0 && spentRp >= cap * 9 / 10 && round < maxRounds) {
                val add = settings.agentCostCapRp.coerceAtLeast(500)
                t.agent = t.agent?.copy(status = "biaya"); pushUi(force = true); persist(t)
                val rest = t.agent?.copy(spent = spentRp)?.remainingEstimate()?.let { " Sisa langkah diperkirakan perlu ${Cost.format(it)}." }.orEmpty()
                val ans = askConfirm(ConfirmRequest(UUID.randomUUID().toString(), conv.id, conv.id, "biaya", "Batas biaya hampir habis", "biaya", "Sudah terpakai ${Cost.format(spentRp)} dari ${Cost.format(cap)}.$rest", msgId = t.msg.id,
                    options = listOf(AskOption("Selesaikan seadanya"), AskOption("Tambah ${Cost.format(add)}"))), 30 * 60_000L)
                stopForCost = !ans.startsWith("Tambah")
                t.agent = t.agent?.copy(status = "jalan", cap = if (stopForCost) cap else cap + add); pushUi(force = true)
            }
            val limit = when {
                round >= maxRounds -> "batas $maxRounds langkah"
                calls >= maxCalls -> "batas $maxCalls pemakaian alat"
                stopForCost -> "batas biaya ${Cost.format(cap)}"
                else -> null
            }
            if (limit != null) {
                lastRound = true
                messages.add(buildJsonObject { put("role", "system"); put("content", "Tercapai $limit. " + AgentPrompts.LIMIT_NOTE) })
            }
        }
        if (finish == "length") t.text.append("\n\n_(Jawaban terpotong oleh batas Max Output Tokens. Naikkan di Pengaturan, atau minta \"lanjutkan\".)_")
        if (shownText(t).first.isBlank() && t.artifacts.isEmpty()) t.text.append("_Model tidak menulis jawaban. Coba Ulangi atau ganti model._")
        val finalText = withContext(NonCancellable) { finishTurn(t, "DONE") }
        if (selected && settings.autoTitle && !conv.autoTitled && finalText.isNotBlank()) maybeAutoTitle(conv, p, key, t.modelId, finalText)
    }

    private suspend fun runTool(tool: com.kaitaz.app.tools.AgentTool, args: JsonObject, ctx: ToolContext): com.kaitaz.app.tools.ToolOutput = try {
        withTimeoutOrNull(tool.timeoutMs) { tool.run(args, ctx) } ?: com.kaitaz.app.tools.ToolOutput("Error: alat tidak selesai dalam ${tool.timeoutMs / 1000} detik.", true)
    } catch (e: CancellationException) { throw e } // Stop harus menghentikan semuanya, bukan dianggap hasil alat
    catch (e: Exception) { com.kaitaz.app.tools.ToolOutput("Error: ${e.message ?: e.javaClass.simpleName}", true) }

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
        val sys = com.kaitaz.app.workflow.WfPrompt.system(availableTools)
        val user = if (currentJson != null) "Ubah alur ini:\n$currentJson\n\nPermintaan:\n$request" else "Buatkan alur untuk:\n$request"
        return c.api.complete(p.baseUrl, key, buildJsonObject {
            put("model", modelId); put("stream", false)
            put("messages", buildJsonArray { add(buildJsonObject { put("role", "system"); put("content", sys) }); add(buildJsonObject { put("role", "user"); put("content", user) }) })
        }).text
    }

    /**
     * Rancangan AI diperiksa dulu; bila ada masalah, AI diminta memperbaiki satu kali. Mengembalikan alur dan sisa masalahnya.
     * Dengan [current], alur itu yang diubah: id, jadwal, dan chat-nya dipertahankan.
     */
    suspend fun draftWorkflowChecked(request: String, toolNames: Set<String>, current: com.kaitaz.app.workflow.Workflow? = null): Pair<com.kaitaz.app.workflow.Workflow, List<String>> {
        suspend fun attempt(req: String, cur: String?): com.kaitaz.app.workflow.Workflow? {
            val raw = splitThinkTags(draftWorkflow(req, cur, toolNames.joinToString())).first
            val obj = com.kaitaz.app.workflow.WorkflowRunner.extractJson(raw)?.let { com.kaitaz.app.workflow.WfJson.parseOrNull(it) as? JsonObject } ?: return null
            val named = if (current != null && obj["name"] == null) JsonObject(obj + ("name" to JsonPrimitive(current.name))) else obj
            val wf = com.kaitaz.app.workflow.WfJson.decode(JsonObject(named - "id" - "chatId"), c.workflows::newId)?.takeIf { it.nodes.isNotEmpty() } ?: return null
            return if (current == null) wf.copy(schedule = wf.schedule.copy(enabled = false))
            else current.copy(name = wf.name, description = wf.description.ifBlank { current.description }, inputs = if (named["inputs"] == null) current.inputs else wf.inputs, nodes = wf.nodes,
                schedule = if (named["schedule"] == null) current.schedule else wf.schedule.copy(enabled = current.schedule.enabled, inputs = current.schedule.inputs, autoApprove = current.schedule.autoApprove, onAsk = current.schedule.onAsk, missed = current.schedule.missed, budget = current.schedule.budget, toChat = current.schedule.toChat, toNote = current.schedule.toNote, notify = current.schedule.notify))
        }
        val cur = current?.let { com.kaitaz.app.workflow.WfJson.encode(it, false).toString() }
        val req = if (current == null) request else "$request\n\nBalas alur LENGKAP setelah diubah. Pertahankan id dan isi langkah yang tidak perlu berubah."
        val first = attempt(req, cur) ?: attempt("$req\n\n(Balas hanya JSON alur yang valid.)", cur) ?: error("AI belum menghasilkan alur yang valid. Coba perjelas permintaannya atau ganti model.")
        val errs = com.kaitaz.app.workflow.WfGraph.validate(first, toolNames)
        if (errs.isEmpty()) return first to errs
        val second = try { attempt("Perbaiki masalah berikut tanpa mengubah tujuannya:\n- ${errs.joinToString("\n- ")}", com.kaitaz.app.workflow.WfJson.encode(first, false).toString()) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return first to errs
        val errs2 = com.kaitaz.app.workflow.WfGraph.validate(second, toolNames)
        return if (errs2.size <= errs.size) second to errs2 else first to errs
    }

    /** Ubah tugas Agent yang sudah selesai menjadi alur yang bisa diulang. */
    suspend fun workflowFromAgent(m: MessageEntity, toolNames: Set<String>): Pair<com.kaitaz.app.workflow.Workflow, List<String>> {
        val st = AgentState.of(m.artifactsJson) ?: error("Pesan ini bukan tugas Agent")
        val used = ToolTrace.decode(m.toolTraceJson).filter { !it.error }.joinToString("\n") { "- ${it.name}: ${it.code.replace('\n', ' ').take(240)}" }
        return draftWorkflowChecked("""Buat alur yang bisa diulang dari tugas yang baru selesai ini. Percobaan yang gagal jangan disalin.
Tugas: ${st.goal}
Langkah: ${st.steps.filter { it.status == "selesai" }.joinToString("; ") { it.text }}
Alat yang berhasil dipakai:
$used
Bagian yang wajar berubah tiap kali dijalankan (nama barang, batas harga, tempat, tanggal) jadikan `inputs`, dengan `default` berisi nilai dari tugas ini. Pakai langkah bertipe agent bila langkahnya butuh menilai banyak hasil.""", toolNames)
    }

    /** Agent tanpa tampilan untuk langkah alur kerja: tidak bertanya, hanya memakai alat yang dipilih. */
    suspend fun runHeadlessAgent(goal: String, toolNames: List<String>, modelId0: String, capRp: Long, maxRounds: Int, label: String, onCost: (Long) -> Unit = {}, onProgress: (String) -> Unit): Pair<String, Long> {
        val p = c.providers.getActive() ?: error("Belum ada penyedia aktif"); val key = c.providers.keyFor(p) ?: throw AppError.MissingKey
        val modelId = modelId0.ifBlank { p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: error("Pilih model dulu") }; val model = c.models.get(p.id, modelId)
        if (model?.tools == false) error("Model $modelId tidak mendukung alat. Pilih model lain untuk langkah Agent.")
        val s = c.settings.state.value; val tools = c.tools.enabledTools().filter { it.name in toolNames }
        val missing = toolNames - tools.map { it.name }.toSet(); if (missing.isNotEmpty()) error("Alat tidak aktif: ${missing.joinToString()}")
        val messages = arrayListOf(buildJsonObject { put("role", "system"); put("content", AgentPrompts.guide(toolNames.toSet()) + "\n\nKamu berjalan sebagai satu langkah di alur kerja otomatis: tidak ada pengguna yang bisa ditanya. Kerjakan tujuannya sampai selesai, periksa hasilnya, lalu balas HANYA hasil akhirnya.\nHari ini: " + com.kaitaz.app.tools.DateTimeTool.today()) }, buildJsonObject { put("role", "user"); put("content", goal) })
        var prompt = 0; var completion = 0; var cached = 0; var toolRp = 0L; var est = false; var text = ""; val results = ArrayList<Pair<Int, Int>>(); val outputs = ArrayList<String>()
        fun rp() = Cost.calculate(prompt, completion, cached, model, s.usdToIdr).rupiah
        try {
            var round = 0; var last = false
            while (true) {
                round++; onProgress("putaran $round")
                val body = buildJsonObject { put("model", modelId); put("stream", true); put("stream_options", buildJsonObject { put("include_usage", true) }); put("messages", JsonArray(messages)); if (tools.isNotEmpty() && !last) put("tools", buildJsonArray { tools.forEach { add(it.definition()) } }) }
                val sb = StringBuilder(); var usage: UsageTokens? = null; var attempt = 0; var acc: ToolCallAccumulator
                while (true) {
                    var err: AppError? = null; acc = ToolCallAccumulator()
                    c.api.streamChat(p.baseUrl, key, body).collect { ev -> when (ev) { is ChatEvent.TextDelta -> sb.append(ev.text); is ChatEvent.ToolCallDelta -> acc.add(ev); is ChatEvent.Usage -> usage = ev.tokens; is ChatEvent.Error -> err = ev.error; else -> {} } }
                    val e = err ?: break
                    if (sb.isEmpty() && acc.isEmpty() && (e is AppError.RateLimited || e is AppError.UpstreamBusy) && attempt++ < 3) { delay(2500L * attempt); continue }
                    throw e
                }
                val u = usage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(sb.toString())).also { est = true }
                prompt += u.prompt; completion += u.completion; cached += u.cached; text = splitThinkTags(sb.toString()).first
                if (acc.isEmpty() || last) break
                val calls = acc.result(); val parsed = calls.map { tc -> runCatching { Json.parseToJsonElement(tc.arguments) as JsonObject }.getOrNull() }
                messages.add(buildJsonObject { put("role", "assistant"); put("content", sb.toString()); put("tool_calls", buildJsonArray { calls.forEachIndexed { i, tc -> add(buildJsonObject { put("id", tc.id); put("type", "function"); put("function", buildJsonObject { put("name", tc.name); put("arguments", if (parsed[i] == null) "{}" else tc.arguments) }) }) } }) })
                calls.forEachIndexed { i, tc ->
                    val tool = tools.firstOrNull { it.name == tc.name }; val args = parsed[i]
                    onProgress("putaran $round · ${tool?.title ?: tc.name}")
                    val o = if (tool == null) out("Error: alat ${tc.name} tidak ada", true) else if (args == null) out("Error: argumen bukan JSON valid", true) else runTool(tool, args, ToolContext(emptyMap()))
                    toolRp += o.costRp; results.add(messages.size to outputs.size); outputs.add(o.text)
                    messages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", tc.id); put("content", (o.text + o.images.joinToString("") { "\nimg_file://$it" }).take(s.maxToolOutputChars)) })
                }
                AgentContext.compact(messages, results)
                if (round >= maxRounds || (capRp > 0 && rp() + toolRp >= capRp)) { last = true; messages.add(buildJsonObject { put("role", "system"); put("content", AgentPrompts.LIMIT_NOTE) }) }
            }
        } finally {
            onCost(rp() + toolRp)
            withContext(NonCancellable) { if (prompt + completion > 0) c.chats.logUsage(UsageLogEntity(conversationTitle = "Alur: $label", providerId = p.id, modelId = modelId, kind = "workflow", inputTokens = prompt, outputTokens = completion, cachedTokens = cached, costRupiah = rp(), estimated = est)) }
        }
        if (text.isBlank()) error("Agent tidak menghasilkan jawaban")
        return text to rp() + toolRp
    }

    companion object {
        /** Jawaban yang tidak boleh ikut jadi konteks. */
        private const val MAX_IMAGES = 4
        private val SKIP_STATUS = setOf("ERROR", "STREAMING")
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
                WebSource((o["url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (o["title"] as? JsonPrimitive)?.contentOrNull, (o["excerpt"] as? JsonPrimitive)?.contentOrNull)
            }
        }.getOrDefault(emptyList())
    }
}
