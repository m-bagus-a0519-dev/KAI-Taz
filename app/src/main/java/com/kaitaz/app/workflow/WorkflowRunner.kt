package com.kaitaz.app.workflow

import android.util.Base64
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.remote.UsageTokens
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.domain.Tokens
import com.kaitaz.app.engine.StreamService
import com.kaitaz.app.tools.HttpTool
import com.kaitaz.app.tools.ToolContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class WorkflowRunner(private val c: AppContainer) {
    data class Policy(val scheduled: Boolean = false, val autoApprove: Set<String> = emptySet(), val onAsk: String = "pause", val budget: Long? = null)
    private val _active = MutableStateFlow<Map<String, WfRun>>(emptyMap())
    val active: StateFlow<Map<String, WfRun>> = _active.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val asks = ConcurrentHashMap<String, CompletableDeferred<Pair<String, String?>>>()
    private class StopRun(msg: String) : Exception(msg)

    fun current(runId: String): WfRun? = _active.value[runId] ?: c.workflows.run(runId)

    fun start(wf: Workflow, inputs: Map<String, String>, policy: Policy = Policy(), resumeFrom: WfRun? = null, trigger: String = if (policy.scheduled) "schedule" else "manual"): String {
        val runId = UUID.randomUUID().toString()
        val keep = resumeFrom?.nodes?.filter { it.value.status == "done" }.orEmpty()
        val run = WfRun(runId, wf.id, wf.name, trigger, inputs, wf.nodes.map { it.id }, wf.nodes.associate { it.id to it.title.ifBlank { it.id } }, wf.nodes.associate { it.id to it.type }, wf.nodes.associate { it.id to (keep[it.id] ?: NodeRun()) }, cost = keep.values.sumOf { it.cost })
        _active.update { it + (runId to run) }; c.workflows.saveRun(run)
        if (!policy.scheduled) StreamService.start(c.app)
        jobs[runId] = c.appScope.launch { execute(wf, runId, policy) }
        return runId
    }

    suspend fun runAndAwait(wf: Workflow, inputs: Map<String, String>, policy: Policy = Policy(), trigger: String = "tool"): WfRun {
        val id = start(wf, inputs, policy, trigger = trigger); jobs[id]?.join(); return current(id) ?: error("run hilang")
    }

    suspend fun testNode(wf: Workflow, node: WfNode, sampleInputs: Map<String, String>): String {
        val values = HashMap<String, String>().apply { putAll(WfTemplate.builtins(ZonedDateTime.now(ZoneId.of("Asia/Jakarta")))); putAll(sampleInputs) }
        return when (node.type) {
            "code" -> { val (v, err) = c.sandbox.value("const data={}; const input=${buildJsonObject { sampleInputs.forEach { (k, v) -> put(k, v) } }};\n" + node.s("code"), 10_000); err?.let { "Error: $it" } ?: v.orEmpty() }
            "tool" -> { val t = c.tools.enabledTools().firstOrNull { it.name == node.s("tool") } ?: return "Alat tidak aktif"; val a = WfJson.parseOrNull(WfTemplate.render(node.s("args").ifBlank { "{}" }, values, true)) as? JsonObject ?: JsonObject(emptyMap()); t.run(a, ToolContext(emptyMap())).text }
            "ai" -> { val p = c.providers.getActive() ?: return "Penyedia belum aktif"; val k = c.providers.keyFor(p) ?: return "API key belum diisi"; val m = node.s("model").ifBlank { p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: return "Pilih model" }; c.api.complete(p.baseUrl, k, buildJsonObject { put("model", m); put("stream", false); put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", WfTemplate.render(node.s("prompt"), values)) }) }) }).text }
            "output" -> WfTemplate.render(node.s("template"), values)
            else -> "Tes langkah ${WfNodeTypes.label(node.type)} valid."
        }
    }

    fun cancel(runId: String) { asks.remove(runId)?.complete("cancel" to null); jobs[runId]?.cancel() }
    fun answer(runId: String, action: String, text: String?) { asks.remove(runId)?.complete(action to text) }
    private fun update(runId: String, block: (WfRun) -> WfRun) { _active.update { m -> m[runId]?.let { r -> val n = block(r); c.workflows.saveRun(n); m + (runId to n) } ?: m } }
    private fun setNode(runId: String, id: String, block: (NodeRun) -> NodeRun) = update(runId) { r -> r.copy(nodes = r.nodes + (id to block(r.nodes[id] ?: NodeRun()))) }

    private suspend fun execute(wf: Workflow, runId: String, policy: Policy) {
        val budget = policy.budget ?: wf.budget
        val start0 = _active.value[runId]!!
        val outputs = ConcurrentHashMap<String, String>()
        start0.nodes.forEach { (k, v) -> if (v.status == "done") outputs[k] = v.output }
        val cost = AtomicLong(start0.cost); var estimated = false
        val base = HashMap<String, String>().apply {
            putAll(WfTemplate.builtins(ZonedDateTime.now(ZoneId.of("Asia/Jakarta"))))
            put("state", buildJsonObject { c.workflows.getState(wf.id).forEach { (k, v) -> put(k, v) } }.toString())
            putAll(start0.inputs)
        }
        val bodies = WfGraph.loopBodies(wf); val top = wf.nodes.filter { it.id !in bodies }; val byId = wf.nodes.associateBy { it.id }
        val done = top.associate { it.id to CompletableDeferred<String>() }; val branchSkip = ConcurrentHashMap.newKeySet<String>()
        val sem = Semaphore(wf.maxParallel.coerceIn(1, 6))
        fun values(extra: Map<String, String>) = HashMap(base).apply { putAll(outputs); putAll(extra) }

        suspend fun runAi(n: WfNode, extra: Map<String, String>): String {
            if (budget > 0 && cost.get() >= budget) throw StopRun("Batas biaya alur tercapai")
            val p = c.providers.getActive() ?: throw StopRun("Belum ada penyedia aktif")
            val key = c.providers.keyFor(p) ?: throw StopRun("API key belum diisi")
            val modelId = n.s("model").ifBlank { p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: throw StopRun("Pilih model dulu") }
            val model = c.models.get(p.id, modelId); val v = values(extra)
            val prompt = WfTemplate.render(n.s("prompt"), v) + if (n.b("json")) "\n\nJawab HANYA JSON valid." else ""
            val imgRegex = Regex("""img_file://([^\s"\n]+)"""); val imgs = imgRegex.findAll(prompt).map { it.groupValues[1] }.distinct().toList()
            val clean = if (imgs.isEmpty()) prompt else imgRegex.replace(prompt, "[gambar]")
            val userMsg = buildJsonObject {
                put("role", "user")
                if (imgs.isNotEmpty() && model?.vision == true) {
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", clean) })
                        imgs.forEach { path -> val f = File(path); if (f.exists()) add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,${Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)}") }) }) }
                    })
                } else put("content", clean)
            }
            val body = buildJsonObject {
                put("model", modelId); put("stream", false)
                put("messages", buildJsonArray { val sys = WfTemplate.render(n.s("system"), v); if (sys.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", sys) }); add(userMsg) })
            }
            val res = sem.withPermit { c.api.complete(p.baseUrl, key, body) }
            val u = res.usage ?: UsageTokens(Tokens.estimate(body.toString()), Tokens.estimate(res.text)).also { estimated = true }
            val rp = Cost.rupiah(u.prompt, u.completion, model, c.settings.state.value.usdToIdr) ?: 0L
            cost.addAndGet(rp); setNode(runId, n.id) { it.copy(cost = it.cost + rp) }
            c.chats.logUsage(UsageLogEntity(conversationTitle = "Alur: ${wf.name}", providerId = p.id, modelId = modelId, kind = "workflow", inputTokens = u.prompt, outputTokens = u.completion, costRupiah = rp, estimated = res.usage == null))
            return res.text.trim()
        }

        suspend fun runBody(n: WfNode, extra: Map<String, String>): String = when (n.type) {
            "ai" -> runAi(n, extra)
            "tool" -> {
                val t = c.tools.enabledTools().firstOrNull { it.name == n.s("tool") } ?: throw StopRun("Alat ${n.s("tool")} tidak aktif")
                val a = WfJson.parseOrNull(WfTemplate.render(n.s("args").ifBlank { "{}" }, values(extra), true)) as? JsonObject ?: JsonObject(emptyMap())
                val o = sem.withPermit { withTimeoutOrNull(90_000) { t.run(a, ToolContext(emptyMap())) } } ?: error("Timeout 90 detik")
                if (o.error) error(o.text.take(400)); o.text
            }
            "code" -> {
                val pre = "const data=${buildJsonObject { outputs.forEach { (k, v) -> put(k, WfJson.parseOrNull(v) ?: JsonPrimitive(v)) } }}; const input=${buildJsonObject { start0.inputs.forEach { (k, v) -> put(k, v) } }};\n"
                val (v, err) = sem.withPermit { c.sandbox.value(pre + n.s("code"), 15_000) }; if (err != null) error(err); v.orEmpty()
            }
            "note" -> {
                val title = WfTemplate.render(n.s("title").ifBlank { "${wf.name} - {{tanggal}}" }, values(extra))
                val content = WfTemplate.render(n.s("content"), values(extra))
                c.notes.save(NoteEntity(c.notes.newId(), title, content, pinnedToContext = n.b("pin")))
                "Tersimpan ke Catatan Lokal: $title"
            }
            "http" -> HttpTool.request(n.s("method").ifBlank { "POST" }, WfTemplate.render(n.s("url"), values(extra)), emptyMap(), WfTemplate.render(n.s("body"), values(extra)).ifBlank { null }, c.settings.state.value.allowLocalNetwork)
            "subflow" -> {
                val sub = c.workflows.get(n.s("workflowId")) ?: error("Sub-alur tidak ditemukan")
                val r = runAndAwait(sub, emptyMap(), policy, "subflow"); if (r.status != "done") error(r.error ?: "Sub-alur gagal"); r.result.orEmpty()
            }
            "delay" -> { val sec = n.i("seconds", 2).coerceIn(1, 120); delay(sec * 1000L); "Jeda $sec dtk selesai" }
            "output" -> WfTemplate.render(n.s("template"), values(extra))
            else -> ""
        }

        suspend fun runNode(n: WfNode) {
            if (start0.nodes[n.id]?.status == "done") { done[n.id]?.complete("done"); return }
            val deps = WfGraph.deps(n, wf) - bodies
            if (n.type != "join") deps.forEach { done[it]?.await() }
            if (n.id in branchSkip) { setNode(runId, n.id) { it.copy(status = "skipped") }; done[n.id]?.complete("skipped"); return }
            val t0 = System.currentTimeMillis()
            setNode(runId, n.id) { it.copy(status = "running", error = null) }
            try {
                val out = when (n.type) {
                    "if" -> {
                        val yes = if (n.s("mode") == "ai") runAi(n.copy(config = JsonObject(n.config + ("prompt" to JsonPrimitive(n.s("condition") + "\nJawab YA atau TIDAK.")))), emptyMap()).uppercase().startsWith("YA")
                        else c.sandbox.value("const data=${buildJsonObject { outputs.forEach { (k, v) -> put(k, WfJson.parseOrNull(v) ?: JsonPrimitive(v)) } }}; !!(" + n.s("condition") + ")", 8_000).first?.trim() == "true"
                        branchSkip.addAll(if (yes) n.list("else") else n.list("then")); if (yes) "ya" else "tidak"
                    }
                    "join" -> { val from = n.list("from").filter { it in done }; from.forEach { done[it]?.await() }; buildJsonObject { from.forEach { id -> outputs[id]?.let { put(id, WfJson.parseOrNull(it) ?: JsonPrimitive(it)) } } }.toString() }
                    "ask" -> {
                        val msg = WfTemplate.render(n.s("message"), values(emptyMap()))
                        if (policy.scheduled && policy.onAsk == "skip") msg else {
                            val d = CompletableDeferred<Pair<String, String?>>(); asks[runId] = d
                            update(runId) { it.copy(status = "waiting", ask = AskWait(n.id, msg)) }; setNode(runId, n.id) { it.copy(status = "waiting") }
                            val (act, txt) = withTimeoutOrNull(30 * 60_000L) { d.await() } ?: ("timeout" to null)
                            asks.remove(runId); update(runId) { it.copy(status = "running", ask = null) }
                            if (act != "continue") throw StopRun("Dibatalkan di ${n.id}"); txt ?: msg
                        }
                    }
                    "loop" -> {
                        val body = byId[n.s("body")] ?: error("Langkah loop tidak ada")
                        val items = WfTemplate.items(WfTemplate.render(n.s("items"), values(emptyMap()))).take(n.i("max", 10).coerceIn(1, 50))
                        buildJsonArray { items.forEachIndexed { idx, it -> setNode(runId, n.id) { nr -> nr.copy(progress = "${idx + 1}/${items.size}") }; add(JsonPrimitive(runBody(body, mapOf("item" to it, "index" to "${idx + 1}")))) } }.toString()
                    }
                    else -> runBody(n, emptyMap())
                }
                outputs[n.id] = out; setNode(runId, n.id) { it.copy(status = "done", output = out, ms = System.currentTimeMillis() - t0) }
                if (n.type == "output") update(runId) { it.copy(result = out) }
                update(runId) { it.copy(cost = cost.get()) }; done[n.id]?.complete("done")
            } catch (e: CancellationException) {
                setNode(runId, n.id) { it.copy(status = "cancelled") }; done[n.id]?.complete("skipped"); throw e
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                setNode(runId, n.id) { it.copy(status = "failed", error = msg, ms = System.currentTimeMillis() - t0) }
                when {
                    n.onError == "fallback" && byId[n.fallbackNodeId] != null -> { outputs[n.id] = runBody(byId[n.fallbackNodeId]!!, mapOf("error" to msg)); done[n.id]?.complete("done") }
                    n.onError == "continue" && e !is StopRun -> { outputs[n.id] = "[gagal: $msg]"; done[n.id]?.complete("failed") }
                    else -> { done[n.id]?.complete("failed"); throw StopRun("Langkah ${n.title.ifBlank { n.id }} gagal: $msg") }
                }
            }
        }

        var finalStatus = "done"; var finalError: String? = null
        try { coroutineScope { top.forEach { launch { runNode(it) } } } }
        catch (e: StopRun) { finalStatus = "failed"; finalError = e.message }
        catch (_: CancellationException) { finalStatus = "cancelled"; finalError = "Dibatalkan" }
        catch (e: Exception) { finalStatus = "failed"; finalError = e.message }

        withContext(NonCancellable) {
            val r0 = _active.value[runId] ?: return@withContext
            val result = r0.result ?: wf.nodes.lastOrNull { r0.nodes[it.id]?.status == "done" }?.let { r0.nodes[it.id]?.output }
            if (result != null) c.workflows.putState(wf.id, "last_result", result.take(2000))
            update(runId) { it.copy(status = finalStatus, error = finalError, result = result, finishedAt = System.currentTimeMillis(), cost = cost.get(), costEstimated = estimated, ask = null) }
            jobs.remove(runId); asks.remove(runId); delay(250); _active.update { it - runId }; StreamService.stop(c.app)
        }
    }

    suspend fun sendToChat(run: WfRun): String {
        val p = c.providers.getActive() ?: error("Penyedia belum aktif")
        val modelId = p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: "alur-kerja"
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(c.chats.newId(), "Alur: ${run.workflowName}", p.id, modelId, createdAt = now, updatedAt = now, autoTitled = true)
        c.chats.createConversation(conv)
        c.chats.upsertMessage(MessageEntity(c.chats.newId(), conv.id, "user", "▶ Alur kerja **${run.workflowName}**", createdAt = now))
        c.chats.upsertMessage(MessageEntity(c.chats.newId(), conv.id, "assistant", run.result ?: run.error ?: "(selesai)", providerId = p.id, modelId = "alur-kerja", costRupiah = run.cost, createdAt = now + 1))
        return conv.id
    }

    companion object {
        fun statusLabel(s: String) = when (s) { "running" -> "berjalan"; "waiting" -> "menunggu"; "done" -> "selesai"; "failed" -> "gagal"; "cancelled" -> "dibatalkan"; "skipped" -> "dilewati"; else -> "antre" }
        fun extractJson(text: String): String? {
            val s = text.indexOfFirst { it == '{' || it == '[' }; val e = text.indexOfLast { it == '}' || it == ']' }
            if (s < 0 || e <= s) return null; val sub = text.substring(s, e + 1); return WfJson.parseOrNull(sub)?.let { sub }
        }
    }
}
