package com.kaitaz.app.server

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kaitaz.app.AppContainer
import com.kaitaz.app.R
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.repo.isKenari
import com.kaitaz.app.domain.*
import com.kaitaz.app.engine.ChatEngine
import com.kaitaz.app.engine.Notifier
import com.kaitaz.app.workflow.WfGraph
import com.kaitaz.app.workflow.WfRun
import com.kaitaz.app.workflow.WfTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/** Server companion: HP menjalankan semuanya, browser/iPhone hanya menampilkan. API key tidak pernah keluar dari HP. */
class WebServer(private val ctx: Context, private val c: AppContainer) {
    val access = WebAccess(ctx)
    private val http = MiniHttpServer(c.appScope) { handle(it) }
    private val _running = MutableStateFlow(false); val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _error = MutableStateFlow<String?>(null); val error: StateFlow<String?> = _error.asStateFlow()
    private val uploads = ConcurrentHashMap<String, List<PendingAttachment>>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun start(): Boolean = try {
        http.start(access.port); access.regeneratePin(); _error.value = null; _running.value = true; WebServerService.start(ctx); true
    } catch (e: IOException) { _error.value = "Port ${access.port} gagal: ${e.message}"; _running.value = false; false }

    fun stop() { http.stop(); uploads.clear(); _running.value = false; WebServerService.stop(ctx) }

    // ---------------- Alamat ----------------

    private suspend fun handle(req: HttpRequest): HttpResponse {
        if (!IpFilter.isAllowed(req.remote)) return HttpResponse.text(403, "Hanya jaringan lokal / Tailscale")
        if (req.method == "GET") {
            STATIC[req.path]?.let { (file, type) -> return asset(file, type) }
            if (req.path.startsWith("/lib/")) { val n = req.path.removePrefix("/lib/"); return if (n in LIB_FILES) asset("web/lib/$n", "application/javascript; charset=utf-8", "public, max-age=86400") else HttpResponse.text(404, "Tidak ditemukan") }
        }
        if (req.path == "/api/pair" && req.method == "POST") {
            val b = body(req)
            val (tok, info) = access.pairWithApproval(b.s("pin").orEmpty(), b.s("name") ?: "Browser", req.remote.hostAddress ?: "lokal")
            return if (tok != null) ok { put("token", tok); put("scope", info ?: "full") } else err(400, "pair", info ?: "Ditolak")
        }
        if (!req.path.startsWith("/api/")) return HttpResponse.text(404, "Tidak ditemukan")
        val device = access.verify(req.header("authorization")?.removePrefix("Bearer ")?.trim()) ?: return err(401, "unauthorized", "Perangkat belum dipasangkan.")
        val full = device.scope == "full"; val p = req.path; val post = req.method == "POST"; val get = req.method == "GET"
        fun id(prefix: String, suffix: String = "") = p.removePrefix(prefix).removeSuffix(suffix)
        // Perangkat "Hanya Chat" tidak bisa menghapus, mengubah catatan, atau menjalankan alur.
        val fullOnly = p.startsWith("/api/notes") || p.startsWith("/api/workflows") || p.startsWith("/api/runs") || p.startsWith("/api/wf/") || req.method == "DELETE"
        if (fullOnly && !full) return err(403, "scope", "Perangkat ini hanya diizinkan untuk chat. Ubah izinnya dengan memasangkan ulang.")
        return when {
            p == "/api/me" -> ok { put("device", device.name); put("scope", device.scope) }
            p == "/api/state" -> state(full)
            p == "/api/conversations" && get -> ok { put("conversations", buildJsonArray { conversations(req.query["q"].orEmpty()).forEach { add(convJson(it)) } }) }
            p.startsWith("/api/conversations/") && get -> conversation(id("/api/conversations/"))
            p.startsWith("/api/conversations/") && req.method == "DELETE" -> withConv(id("/api/conversations/")) { c.engine.stop(it.id); c.chats.deleteConversation(it.id); done() }
            p == "/api/chat" && post -> chat(body(req))
            p == "/api/upload" && post -> upload(req)
            p.startsWith("/api/media/") && get -> media(id("/api/media/"))
            p == "/api/stop" && post -> { body(req).s("conversationId")?.let { c.engine.stop(it) }; done() }
            p == "/api/model" && post -> { val pr = c.providers.getActive() ?: return err(400, "no_provider", "Penyedia belum aktif"); body(req).s("modelId")?.let { c.providers.setLastModel(pr.id, it) }; done() }
            p == "/api/apptools" && get -> appTools(req.query["conversationId"])
            p == "/api/apptools" && post -> { val b = body(req); withConv(b.s("conversationId").orEmpty()) { cv -> val n = b.s("name").orEmpty(); val cur = c.toolStore.disabledFor(cv.id); c.toolStore.setDisabledFor(cv.id, if (b.b("enabled") == true) cur - n else cur + n); done() } }
            p == "/api/confirm" && post -> confirm(body(req))
            p == "/api/usage" -> usage(req.query["period"]?.toIntOrNull() ?: 2)
            p == "/api/notes" && get -> ok { put("notes", buildJsonArray { val q = req.query["q"].orEmpty(); (if (q.isBlank()) c.notes.all.first() else c.notes.searchRanked(q, 50)).forEach { add(noteJson(it)) } }) }
            p == "/api/notes" && post -> saveNote(body(req))
            p.startsWith("/api/notes/") && req.method == "DELETE" -> { c.notes.delete(id("/api/notes/")); done() }
            p == "/api/workflows" && get -> workflows()
            p.startsWith("/api/workflows/") && p.endsWith("/run") && post -> runWorkflow(id("/api/workflows/", "/run"), (body(req)["inputs"] as? JsonObject).orEmpty(), "manual")
            p.startsWith("/api/wf/") && p.endsWith("/run") && post -> runWorkflow(id("/api/wf/", "/run"), body(req), "webhook")
            p.startsWith("/api/runs/") && p.endsWith("/answer") && post -> { val b = body(req); c.wfRunner.answer(id("/api/runs/", "/answer"), b.s("action") ?: "continue", b.s("text")); done() }
            p.startsWith("/api/runs/") && p.endsWith("/cancel") && post -> { c.wfRunner.cancel(id("/api/runs/", "/cancel")); done() }
            p.startsWith("/api/runs/") && p.endsWith("/tochat") && post -> {
                val r = c.wfRunner.current(id("/api/runs/", "/tochat")) ?: return err(404, "not_found", "Riwayat tidak ditemukan")
                if (!r.finished) return err(409, "busy", "Alur masih berjalan"); ok { put("conversationId", c.wfRunner.sendToChat(r)) }
            }
            p.startsWith("/api/runs/") && get -> { val r = c.wfRunner.current(id("/api/runs/")) ?: return err(404, "not_found", "Riwayat tidak ditemukan"); HttpResponse.json(200, json.encodeToString(WfRun.serializer(), r)) }
            else -> err(404, "not_found", "Alamat API tidak ada")
        }
    }

    private fun asset(path: String, type: String, cache: String = "no-cache"): HttpResponse = try {
        HttpResponse.Bytes(200, type, ctx.assets.open(path).use { it.readBytes() }, mapOf("Referrer-Policy" to "no-referrer", "Cache-Control" to cache))
    } catch (e: IOException) { HttpResponse.text(404, "Aset tidak ada") }

    private inline fun ok(b: JsonObjectBuilder.() -> Unit): HttpResponse = HttpResponse.json(200, buildJsonObject(b).toString())
    private fun done() = ok { put("ok", true) }
    private fun err(status: Int, code: String, message: String): HttpResponse = HttpResponse.json(status, buildJsonObject { put("error", code); put("message", message) }.toString())
    private fun body(req: HttpRequest): JsonObject = runCatching { json.parseToJsonElement(req.bodyText()) as JsonObject }.getOrDefault(JsonObject(emptyMap()))
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

    /** Chat privat tidak pernah dibuka lewat web. */
    private suspend fun withConv(id: String, block: suspend (ConversationEntity) -> HttpResponse): HttpResponse {
        val cv = c.chats.getConversation(id) ?: return err(404, "not_found", "Percakapan tidak ditemukan")
        return if (cv.isPrivate) err(403, "private_locked", "Chat privat hanya bisa dibuka di HP.") else block(cv)
    }

    // ---------------- Data ----------------

    private fun modeFor(m: ModelEntity?): String? = when { m == null -> null; m.imageGen -> "image"; m.tts -> "tts"; m.stt -> "stt"; m.videoGen -> "video"; m.musicGen -> "music"; else -> null }

    private suspend fun state(full: Boolean): HttpResponse {
        val p = c.providers.getActive(); val s = c.settings.state.value
        return ok {
            putJsonObject("provider") { put("id", p?.id); put("name", p?.name); put("isKenari", p?.isKenari() == true) }
            put("hasKey", p?.let { c.providers.keyFor(it) != null } == true)
            put("defaultModel", p?.lastModelId); put("full", full); put("palette", s.themePalette)
            put("models", buildJsonArray {
                p?.let { c.models.getAll(it.id) }.orEmpty().forEach { m ->
                    val k = if (m.currency.equals("USD", true)) s.usdToIdr.toDouble() else 1.0
                    add(buildJsonObject { put("id", m.id); put("name", m.name); put("input", (m.inputPricePer1M * k).toLong()); put("output", (m.outputPricePer1M * k).toLong()); put("vision", m.vision); put("context", m.contextLength); put("mode", modeFor(m)); put("free", m.inputPricePer1M == 0.0 && m.outputPricePer1M == 0.0 && m.isPriceManual) })
                }
            })
        }
    }

    private suspend fun conversations(q: String): List<ConversationEntity> =
        (if (q.isBlank()) c.chats.observeNormal().first() else c.chats.searchFiltered(q)).filter { !it.isPrivate }.take(300)

    private fun convJson(cv: ConversationEntity) = buildJsonObject { put("id", cv.id); put("title", cv.title); put("updatedAt", cv.updatedAt); put("pinned", cv.pinned); put("modelId", cv.modelId); put("mode", cv.activeMode); put("isPrivate", cv.isPrivate) }
    private fun noteJson(n: NoteEntity) = buildJsonObject { put("id", n.id); put("title", n.title); put("content", n.content); put("tags", n.tags); put("pinned", n.pinnedToContext); put("updatedAt", n.updatedAt) }

    private fun stepsJson(steps: List<ToolStep>) = buildJsonArray { steps.forEach { st -> add(buildJsonObject { put("name", st.name); put("code", st.code); put("output", st.output.take(8000)); put("error", st.error); put("ms", st.ms); put("running", st.running); put("kind", st.kind); put("title", st.title) }) } }

    private fun msgJson(m: MessageEntity, atts: List<AttachmentEntity>) = buildJsonObject {
        put("id", m.id); put("role", m.role); put("content", m.content); put("reasoning", m.reasoning); put("modelId", m.modelId); put("status", m.status); put("error", m.errorMessage)
        put("tokens", (m.promptTokens ?: 0) + (m.completionTokens ?: 0)); put("cost", m.costRupiah); put("costEstimated", m.costEstimated); put("createdAt", m.createdAt); put("isSelected", m.isSelected)
        put("toolTrace", stepsJson(ToolTrace.decode(m.toolTraceJson)))
        put("sources", buildJsonArray { ChatEngine.parseSources(m.sourcesJson).forEach { s -> add(buildJsonObject { put("url", s.url); put("title", s.title); if (s.url.startsWith("doc:")) put("excerpt", s.excerpt) }) } })
        put("media", buildJsonArray { ArtifactJson.decode(m.artifactsJson).filter { it.kind in setOf("image", "audio", "video") }.forEach { a -> add(buildJsonObject { put("ref", "${m.id}~${a.id}"); put("kind", a.kind); put("title", a.title) }) } })
        put("attachments", buildJsonArray { atts.forEach { a -> add(buildJsonObject { put("name", a.fileName); put("kind", a.kind); put("tokens", a.estTokens); if (a.kind == "image") put("ref", "${m.id}~${a.id}") }) } })
    }

    private suspend fun conversation(id: String): HttpResponse = withConv(id) { cv ->
        val atts = c.chats.getAttachments(id).groupBy { it.messageId }; val live = c.engine.streams.value.values.filter { it.convId == id }.associateBy { it.msgId }
        ok {
            put("conversation", convJson(cv)); put("busy", live.isNotEmpty())
            put("messages", buildJsonArray { c.chats.getMessages(id).forEach { m -> val st = live[m.id]; add(msgJson(if (st != null) m.copy(content = st.text, reasoning = st.reasoning, status = "STREAMING") else m, atts[m.id].orEmpty())) } })
            c.engine.confirms.value.values.firstOrNull { it.convId == id }?.let { cf -> put("confirm", confirmJson(cf)) }
        }
    }

    private fun confirmJson(cf: ChatEngine.ConfirmRequest) = buildJsonObject { put("type", "confirm"); put("id", cf.id); put("tool", cf.toolName); put("title", cf.toolTitle); put("kind", cf.kind); put("input", cf.input); if (cf.isQuestion) { put("question", true); put("options", buildJsonArray { cf.options.forEach { o -> add(buildJsonObject { put("text", o.text); put("note", o.note) }) } }) } }

    /** Gambar, audio, video. Path diambil dari database, bukan dari alamat yang diminta. */
    private suspend fun media(ref: String): HttpResponse {
        val m = c.chats.getMessage(ref.substringBefore('~')) ?: return err(404, "not_found", "Berkas tidak ada"); val aid = ref.substringAfter('~', "")
        return withConv(m.conversationId) { cv ->
            val path = ArtifactJson.decode(m.artifactsJson).firstOrNull { it.id == aid }?.uriOrContent ?: c.chats.getAttachments(cv.id).firstOrNull { it.id == aid && it.messageId == m.id }?.localPath
            val f = path?.takeIf { it.startsWith("/") }?.let { File(it) }
            if (f == null || !f.exists() || !f.canonicalPath.startsWith(ctx.filesDir.canonicalPath)) err(404, "not_found", "Berkas tidak ada")
            else if (f.length() > 80L * 1024 * 1024) err(413, "too_big", "Berkas terlalu besar untuk dibuka di sini. Buka di HP.")
            else HttpResponse.Bytes(200, MIME[f.extension.lowercase()] ?: "application/octet-stream", f.readBytes(), mapOf("Cache-Control" to "private, max-age=3600"))
        }
    }

    private suspend fun upload(req: HttpRequest): HttpResponse {
        val name = req.query["name"].orEmpty().ifBlank { "lampiran.txt" }.take(100)
        if (req.body.isEmpty()) return err(400, "empty", "Berkas kosong")
        return try {
            val list = c.files.fromBytes(name, req.header("content-type").orEmpty().substringBefore(';'), req.body)
            if (uploads.size > 20) uploads.keys.take(uploads.size - 20).forEach { k -> uploads.remove(k)?.forEach { File(it.localPath).delete() } }
            val id = c.chats.newId(); uploads[id] = list
            ok { put("id", id); put("name", list.first().fileName); put("kind", list.first().kind); put("tokens", list.sumOf { it.estTokens }) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { err(400, "file", e.message ?: "Berkas tidak bisa dibaca") }
    }

    private suspend fun appTools(convId: String?): HttpResponse {
        val off = convId?.let { c.toolStore.disabledFor(it) }.orEmpty()
        return ok { put("tools", buildJsonArray { c.tools.availableFor(false, c.providers.getActive()).forEach { t -> add(buildJsonObject { put("name", t.name); put("title", t.title); put("kind", t.kind); put("on", t.name !in off) }) } }) }
    }

    private suspend fun confirm(b: JsonObject): HttpResponse {
        val r = c.engine.confirms.value[b.s("id").orEmpty()] ?: return err(404, "not_found", "Permintaan izin sudah tidak ada")
        // Pertanyaan Agent boleh dijawab dengan teks bebas; permintaan izin hanya tiga pilihan.
        val d = b.s("decision")?.trim()?.take(4000)?.takeIf { if (r.isQuestion) it.isNotEmpty() else it in setOf("once", "chat", "deny") } ?: return err(400, "bad_request", "Pilihan tidak valid")
        return withConv(r.convId) { c.engine.answerConfirm(r.id, d); done() }
    }

    private suspend fun saveNote(b: JsonObject): HttpResponse {
        val old = b.s("id")?.let { c.notes.get(it) }
        val n = (old ?: NoteEntity(b.s("id") ?: c.notes.newId(), "Catatan dari web", "")).let { it.copy(title = b.s("title")?.ifBlank { null } ?: it.title, content = b.s("content") ?: it.content, tags = b.s("tags") ?: it.tags, pinnedToContext = b.b("pinned") ?: it.pinnedToContext) }
        c.notes.save(n); return HttpResponse.json(if (old == null) 201 else 200, buildJsonObject { put("id", n.id) }.toString())
    }

    // ---------------- Alur kerja ----------------

    private fun workflows(): HttpResponse = ok {
        put("workflows", buildJsonArray {
            c.workflows.workflows.value.forEach { w ->
                add(buildJsonObject {
                    put("id", w.id); put("name", w.name); put("description", w.description); put("steps", w.nodes.size); put("schedule", if (w.schedule.enabled) WfTime.describe(w.schedule) else null)
                    put("inputs", buildJsonArray { w.inputs.forEach { i -> add(buildJsonObject { put("name", i.name); put("label", i.label); put("type", i.type); put("default", i.default); put("required", i.required); put("options", buildJsonArray { i.options.forEach { add(JsonPrimitive(it)) } }) }) } })
                })
            }
        })
        put("runs", buildJsonArray { c.workflows.runs.value.take(15).forEach { r -> add(buildJsonObject { put("id", r.id); put("workflowId", r.workflowId); put("name", r.workflowName); put("status", r.status); put("startedAt", r.startedAt); put("cost", r.cost) }) } })
    }

    private fun runWorkflow(id: String, given: Map<String, JsonElement>, trigger: String): HttpResponse {
        val wf = c.workflows.get(id) ?: return err(404, "not_found", "Alur tidak ditemukan")
        val inputs = given.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }
        wf.inputs.firstOrNull { it.required && it.default.isBlank() && inputs[it.name].isNullOrBlank() }?.let { return err(400, "missing_input", "Isi dulu: ${it.label.ifBlank { it.name }}") }
        val errs = WfGraph.validate(wf, c.tools.enabledTools().map { it.name }.toSet())
        if (errs.isNotEmpty()) return err(400, "invalid", errs.joinToString("; "))
        return ok { put("runId", c.wfRunner.start(wf, inputs, trigger = trigger)) }
    }

    // ---------------- Pemakaian ----------------

    private fun periodStart(p: Int): Long = if (p >= 3) 0L else Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (p == 1) add(Calendar.DAY_OF_YEAR, -6); if (p == 2) set(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

    private suspend fun usage(period: Int): HttpResponse {
        val logs = c.chats.usageSince(periodStart(period)); val s = c.settings.state.value
        fun rows(g: Map<String, List<UsageLogEntity>>, label: (List<UsageLogEntity>) -> String) = buildJsonArray {
            g.entries.sortedByDescending { e -> e.value.sumOf { it.costRupiah ?: 0L } }.take(60).forEach { (k, l) -> add(buildJsonObject { put("key", k); put("label", label(l)); put("requests", l.size); put("input", l.sumOf { it.inputTokens.toLong() }); put("output", l.sumOf { it.outputTokens.toLong() }); put("cost", l.sumOf { it.costRupiah ?: 0L }); put("estimated", l.any { it.estimated }); put("private", l.any { it.isPrivate }) }) }
        }
        return ok {
            put("total", logs.sumOf { it.costRupiah ?: 0L }); put("requests", logs.size); put("input", logs.sumOf { it.inputTokens.toLong() }); put("output", logs.sumOf { it.outputTokens.toLong() })
            put("byModel", rows(logs.groupBy { it.modelId }) { it.first().modelId })
            put("byConversation", rows(logs.groupBy { if (it.isPrivate) "privat" else it.conversationId.orEmpty() }) { l -> if (l.first().isPrivate) "Chat privat" else l.last().conversationTitle.ifBlank { "Lainnya" } })
            put("monthlyLimit", s.monthlyLimitRp); put("dailyLimit", s.dailyLimitRp)
        }
    }

    private suspend fun limitMessage(): String? {
        val s = c.settings.state.value
        if (s.dailyLimitRp > 0 && c.chats.totalCostSince(periodStart(0)) >= s.dailyLimitRp) return "Perkiraan biaya hari ini sudah mencapai batas harian ${Cost.format(s.dailyLimitRp)}."
        if (s.monthlyLimitRp > 0 && c.chats.totalCostSince(periodStart(2)) >= s.monthlyLimitRp) return "Perkiraan biaya bulan ini sudah mencapai batas bulanan ${Cost.format(s.monthlyLimitRp)}."
        return null
    }

    // ---------------- Kirim pesan (NDJSON mengalir) ----------------

    private suspend fun chat(b: JsonObject): HttpResponse {
        val text = b.s("text").orEmpty().trim()
        val fileIds = (b["fileIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (text.isEmpty() && fileIds.isEmpty()) return err(400, "empty", "Pesan kosong")
        val existing = b.s("conversationId")?.let { id -> c.chats.getConversation(id) ?: return err(404, "not_found", "Percakapan tidak ditemukan") }
        if (existing?.isPrivate == true) return err(403, "private_locked", "Chat privat hanya bisa dibuka di HP.")
        if (existing != null && c.engine.isBusy(existing.id)) return err(409, "busy", "Jawaban sebelumnya masih ditulis.")
        // Chat lama memakai penyedianya sendiri, bukan penyedia yang kebetulan aktif di HP.
        val p = existing?.let { c.providers.get(it.providerId) } ?: c.providers.getActive() ?: return err(400, "no_provider", "Penyedia belum aktif di HP")
        val key = c.providers.keyFor(p) ?: return err(400, "no_key", "API key ${p.name} belum diisi di HP")
        val asked = b.s("modelId")?.takeIf { c.models.get(p.id, it) != null }
        val modelId = asked ?: existing?.modelId ?: p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: return err(400, "no_model", "Pilih model dulu.")
        if (b.b("force") != true) limitMessage()?.let { return err(409, "limit", it) }
        val model = c.models.get(p.id, modelId)
        val base = existing?.activeMode?.takeIf { it == "text" || it == "agent" } ?: "text"
        val mode = modeFor(model) ?: if (b["agent"] != null) (if (b.b("agent") == true) "agent" else "text") else base

        val files = fileIds.flatMap { uploads.remove(it).orEmpty() }
        val now = System.currentTimeMillis()
        val conv = existing?.copy(providerId = p.id, modelId = modelId, activeMode = mode)?.also { c.chats.updateConversation(it) }
            ?: ConversationEntity(id = c.chats.newId(), title = text.lineSequence().firstOrNull()?.take(48)?.ifBlank { null } ?: files.firstOrNull()?.fileName ?: "Percakapan baru", providerId = p.id, modelId = modelId, activeMode = mode, reasoningEffort = c.settings.state.value.reasoningEffort, createdAt = now, updatedAt = now).also {
                c.chats.createConversation(it)
                val off = (b["toolsOff"] as? JsonArray).orEmpty().mapNotNull { x -> (x as? JsonPrimitive)?.contentOrNull }.toSet(); if (off.isNotEmpty()) c.toolStore.setDisabledFor(it.id, off)
            }
        val user = MessageEntity(c.chats.newId(), conv.id, "user", text, createdAt = now)
        c.chats.upsertMessage(user)
        val atts = files.map { a -> AttachmentEntity(a.id, user.id, conv.id, a.fileName, a.mimeType, a.localPath, a.kind, a.text, a.pageCount, a.estTokens) }
        if (atts.isNotEmpty()) c.chats.insertAttachments(atts)
        val ready = c.engine.ensureSummary(conv, p, key, modelId)
        val msgId = c.engine.generate(ready, p, key, modelId, model) // tetap berjalan di HP walau koneksi putus

        return HttpResponse.Stream("application/x-ndjson; charset=utf-8") { w ->
            var alive = true
            fun send(o: JsonObject) { if (alive) try { w.line(o.toString()) } catch (e: IOException) { alive = false } }
            fun ev(type: String, b: JsonObjectBuilder.() -> Unit = {}) = send(buildJsonObject { put("type", type); b() })
            ev("conv") { put("conversation", convJson(conv)); put("userMessage", msgJson(user, atts)) }
            ev("start") { put("messageId", msgId); put("modelId", modelId) }
            var text0 = ""; var reason0 = ""; var status0: String? = null; var steps0: List<ToolStep> = emptyList(); var confirm0: String? = null; var beat = System.currentTimeMillis()
            fun diff(type: String, old: String, new: String) { if (new.startsWith(old)) ev(type) { put("text", new.substring(old.length)) } else ev(type) { put("text", new); put("replace", true) } }
            while (alive) {
                val st = c.engine.streams.value[msgId] ?: break
                val cf = c.engine.confirms.value.values.firstOrNull { it.msgId == msgId || (it.msgId == null && it.convId == conv.id) }
                if (cf?.id != confirm0) { confirm0 = cf?.id; if (cf != null) send(confirmJson(cf)) else ev("confirm_done") }
                if (st.steps != steps0) { steps0 = st.steps; ev("steps") { put("steps", stepsJson(st.steps)) } }
                if (st.reasoning != reason0) { diff("reasoning", reason0, st.reasoning); reason0 = st.reasoning }
                if (st.text != text0) { diff("delta", text0, st.text); text0 = st.text }
                if (st.status != status0) { status0 = st.status; ev("status") { put("text", st.status) } }
                if (System.currentTimeMillis() - beat > 10_000) { beat = System.currentTimeMillis(); ev("ping") } // jaga koneksi saat model lama berpikir
                delay(90)
            }
            if (alive) { val f = c.chats.getMessage(msgId); if (f != null) ev("done") { put("message", msgJson(f, emptyList())) } else ev("error") { put("message", "Jawaban tidak ditemukan") } }
        }
    }

    private companion object {
        val LIB_FILES = setOf("chart.umd.min.js", "mermaid.min.js", "kai-visual.js")
        val STATIC = mapOf(
            "/" to ("web/index.html" to "text/html; charset=utf-8"), "/index.html" to ("web/index.html" to "text/html; charset=utf-8"),
            "/manifest.json" to ("web/manifest.json" to "application/manifest+json"), "/sw.js" to ("web/sw.js" to "application/javascript; charset=utf-8"),
            "/icon.svg" to ("web/icon.svg" to "image/svg+xml"), "/icon-192.png" to ("web/icon-192.png" to "image/png"), "/icon-512.png" to ("web/icon-512.png" to "image/png")
        )
        val MIME = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav", "ogg" to "audio/ogg", "opus" to "audio/ogg", "flac" to "audio/flac", "aac" to "audio/aac", "mp4" to "video/mp4", "webm" to "video/webm", "mov" to "video/quicktime")
    }
}

class WebServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(102, NotificationCompat.Builder(this, Notifier.CH_CHAT).setSmallIcon(R.drawable.ic_launcher).setContentTitle("Server Companion KAI Taz aktif").setOngoing(true).build())
        return START_NOT_STICKY
    }
    companion object {
        fun start(ctx: Context) = runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, WebServerService::class.java)) }
        fun stop(ctx: Context) = runCatching { ctx.stopService(Intent(ctx, WebServerService::class.java)) }
    }
}
