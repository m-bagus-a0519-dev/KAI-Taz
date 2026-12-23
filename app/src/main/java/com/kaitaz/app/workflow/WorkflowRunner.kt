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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class WorkflowRunner(private val c: AppContainer) {
    data class Policy(val scheduled: Boolean = false, val autoApprove: Set<String> = emptySet(), val onAsk: String = "pause", val budget: Long? = null, val depth: Int = 0, val trial: Boolean = false)
    private val _active = MutableStateFlow<Map<String, WfRun>>(emptyMap())
    val active: StateFlow<Map<String, WfRun>> = _active.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val asks = ConcurrentHashMap<String, CompletableDeferred<Pair<String, String?>>>()
    private class StopRun(msg: String) : Exception(msg)

    fun current(runId: String): WfRun? = _active.value[runId] ?: c.workflows.run(runId)

    fun start(wf: Workflow, inputs: Map<String, String>, policy: Policy = Policy(), resumeFrom: WfRun? = null, trigger: String = if (policy.scheduled) "schedule" else "manual"): String {
        val runId = UUID.randomUUID().toString()
        val reuse = resumeFrom?.let { WfGraph.reusable(wf, it) }.orEmpty()
        val keep = resumeFrom?.nodes.orEmpty().filterKeys { it in reuse }
        // Langkah Ulangi yang belum tuntas: item yang sudah berhasil tidak dikerjakan lagi, asal bahannya tidak berubah.
        val partial = if (resumeFrom == null) emptyMap() else wf.nodes.filter { it.type == "loop" && it.id !in keep && (WfGraph.deps(it, wf) - WfGraph.loopBodies(wf)).all { d -> d in reuse || resumeFrom.nodes[d]?.status == "skipped" } }
            .associate { it.id to NodeRun(items = resumeFrom.nodes[it.id]?.items.orEmpty().filter { x -> x.status == "done" }) }
        val filled = LinkedHashMap(inputs)
        wf.inputs.forEach { i -> if (filled[i.name].isNullOrBlank()) filled[i.name] = i.default }
        val run = WfRun(runId, wf.id, wf.name, trigger, filled, WfGraph.loopBodies(wf).let { inner -> wf.nodes.map { it.id }.filter { it !in inner } }, wf.nodes.associate { it.id to it.title.ifBlank { it.id } }, wf.nodes.associate { it.id to it.type }, wf.nodes.associate { it.id to (keep[it.id] ?: partial[it.id] ?: NodeRun()) }, cost = keep.values.sumOf { it.cost })
        synchronized(_active) { _active.value = _active.value + (runId to run) }; c.workflows.saveRun(run)
        if (!policy.scheduled) StreamService.start(c.app)
        jobs[runId] = c.appScope.launch { execute(wf, runId, policy) }
        return runId
    }

    suspend fun runAndAwait(wf: Workflow, inputs: Map<String, String>, policy: Policy = Policy(), trigger: String = "tool"): WfRun {
        val id = start(wf, inputs, policy, trigger = trigger)
        try { jobs[id]?.join() } catch (e: CancellationException) { cancel(id); throw e }
        return current(id) ?: error("Riwayat alur hilang")
    }

    private fun pick(s: String): JsonElement = WfJson.parseOrNull(s)?.takeIf { it !is JsonPrimitive || !it.isString } ?: JsonPrimitive(s)
    private fun jsPrefix(outputs: Map<String, String>, inputs: Map<String, String>, extra: Map<String, String>, state: Map<String, String>): String =
        "const data=${buildJsonObject { (outputs + extra.filterKeys { it != "item" && it != "index" }).forEach { (k, v) -> put(k, pick(v)) } }}; const input=${buildJsonObject { inputs.forEach { (k, v) -> put(k, v) } }}; const state=${buildJsonObject { state.forEach { (k, v) -> put(k, v) } }}; const item=${extra["item"]?.let { pick(it) } ?: JsonNull}; const index=${extra["index"] ?: "0"};\n"

    private suspend fun runHttp(n: WfNode, v: Map<String, String>): String {
        fun secrets(s: String) = SECRET.replace(s) { m -> c.keys.getSecret(m.groupValues[1]) ?: throw StopRun("Rahasia ${m.groupValues[1]} belum diisi") }
        val headers = n.s("headers").lines().mapNotNull { l -> val i = l.indexOf(':'); if (i > 0) l.substring(0, i).trim() to secrets(WfTemplate.render(l.substring(i + 1).trim(), v)) else null }.toMap()
        val tpl = n.s("body"); val isJson = tpl.trimStart().let { (it.startsWith("{") && !it.startsWith("{{")) || it.startsWith("[") }
        val method = n.s("method").ifBlank { "POST" }
        val body = if (method == "GET") null else secrets(WfTemplate.render(tpl, v, isJson)).ifBlank { null }
        return HttpTool.request(method, secrets(WfTemplate.renderUrl(n.s("url").trim(), v)), headers, body, c.settings.state.value.allowLocalNetwork)
    }

    /** Uji satu langkah. Hasil langkah sebelumnya diambil dari jalan terakhir alur ini bila ada. */
    suspend fun testNode(wf: Workflow, node: WfNode, sampleInputs: Map<String, String>): String {
        val last = c.workflows.runs.value.firstOrNull { it.workflowId == wf.id }
        val outputs = last?.nodes?.filter { it.value.status == "done" }?.mapValues { it.value.output }.orEmpty()
        val extra = mapOf("item" to "contoh", "index" to "1")
        val state = c.workflows.getState(wf.id)
        val values = HashMap<String, String>().apply { putAll(WfTemplate.builtins(ZonedDateTime.now(ZoneId.of("Asia/Jakarta")))); putAll(sampleInputs); putAll(extra); putAll(outputs) }
        val missing = (WfGraph.deps(node, wf) - outputs.keys)
        if (missing.isNotEmpty()) return "Butuh hasil dari ${missing.joinToString()}. Jalankan alur sekali dulu, lalu tes lagi."
        return when (node.type) {
            "code", "if" -> {
                if (node.type == "if" && node.s("mode") == "ai") return "Syarat yang dinilai AI hanya bisa dites dengan menjalankan alur."
                val body = if (node.type == "if") "!!(${node.s("condition")})" else node.s("code")
                val (v, err) = c.sandbox.value(jsPrefix(outputs, sampleInputs, extra, state) + body, 10_000); err?.let { "Error: $it" } ?: v.orEmpty()
            }
            "tool" -> { val t = c.tools.enabledTools().firstOrNull { it.name == node.s("tool") } ?: return "Alat tidak aktif"; val a = WfJson.parseOrNull(WfTemplate.render(node.s("args").ifBlank { "{}" }, values, true)) as? JsonObject ?: return "Isian alat bukan JSON yang valid."; t.run(a, ToolContext(emptyMap())).text }
            "ai" -> { val p = c.providers.getActive() ?: return "Penyedia belum aktif"; val k = c.providers.keyFor(p) ?: return "API key belum diisi"; val m = node.s("model").ifBlank { p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: return "Pilih model" }; c.api.complete(p.baseUrl, k, buildJsonObject { put("model", m); put("stream", false); put("messages", buildJsonArray { node.s("system").takeIf { it.isNotBlank() }?.let { s -> add(buildJsonObject { put("role", "system"); put("content", WfTemplate.render(s, values)) }) }; add(buildJsonObject { put("role", "user"); put("content", WfTemplate.render(node.s("prompt"), values)) }) }) }).text }
            "http" -> runHttp(node, values)
            "output" -> WfTemplate.render(node.s("template"), values)
            "note" -> WfTemplate.render(node.s("title"), values) + "\n\n" + WfTemplate.render(node.s("content"), values)
            "loop" -> WfTemplate.items(WfTemplate.render(node.s("items"), values)).let { "${it.size} item: " + it.take(10).joinToString(" | ") { s -> s.take(60) } }
            else -> "Langkah ${WfNodeTypes.label(node.type)} hanya bisa dites dengan menjalankan alurnya."
        }
    }

    fun cancel(runId: String) { asks.remove(runId)?.complete("cancel" to null); jobs[runId]?.cancel() }
    fun answer(runId: String, action: String, text: String?) { asks.remove(runId)?.complete(action to text) }
    private fun update(runId: String, block: (WfRun) -> WfRun) { synchronized(_active) { val r = _active.value[runId] ?: return; val n = block(r); _active.value = _active.value + (runId to n); c.workflows.saveRun(n) } }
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
        val done = top.associate { it.id to CompletableDeferred<String>() }; val status = ConcurrentHashMap<String, String>(); val askLock = Mutex()
        val state = c.workflows.getState(wf.id)
        fun finish(id: String, s: String) { status[id] = s; done[id]?.complete(s) }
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
            "agent" -> {
                val left = if (budget > 0) (budget - cost.get()).also { if (it <= 0) throw StopRun("Batas biaya alur tercapai") } else 0L
                val own = n.i("budget", 0).toLong(); val cap = listOf(left, own).filter { it > 0 }.minOrNull() ?: 0L
                val names = n.list("tools")
                if (policy.scheduled && policy.autoApprove.isNotEmpty()) c.tools.enabledTools().firstOrNull { it.name in names && it.confirm && it.name !in policy.autoApprove }?.let { throw StopRun("Alat ${it.name} tidak diizinkan untuk jadwal ini") }
                sem.withPermit { c.engine.runHeadlessAgent(WfTemplate.render(n.s("goal"), values(extra)), names, n.s("model"), cap, n.i("rounds", 12).coerceIn(2, 40), wf.name, onCost = { rp -> cost.addAndGet(rp); setNode(runId, n.id) { it.copy(cost = it.cost + rp) } }) { note -> setNode(runId, n.id) { it.copy(progress = note) } } }.first
            }
            "tool" -> {
                val t = c.tools.enabledTools().firstOrNull { it.name == n.s("tool") } ?: throw StopRun("Alat ${n.s("tool")} tidak aktif")
                if (policy.scheduled && policy.autoApprove.isNotEmpty() && t.confirm && t.name !in policy.autoApprove) throw StopRun("Alat ${t.name} tidak diizinkan untuk jadwal ini")
                val a = WfJson.parseOrNull(WfTemplate.render(n.s("args").ifBlank { "{}" }, values(extra), true)) as? JsonObject ?: error("Isian alat bukan JSON yang valid")
                val limit = maxOf(90_000L, t.timeoutMs)
                val o = sem.withPermit { withTimeoutOrNull(limit) { t.run(a, ToolContext(emptyMap())) } } ?: error("Tidak selesai dalam ${limit / 1000} detik")
                if (o.costRp > 0) { cost.addAndGet(o.costRp); setNode(runId, n.id) { it.copy(cost = it.cost + o.costRp) } }
                if (o.error) error(o.text.take(400)); o.text + o.images.joinToString("") { "\nimg_file://$it" }
            }
            "code" -> {
                val pre = jsPrefix(outputs, start0.inputs, extra, state)
                val (v, err) = sem.withPermit { c.sandbox.value(pre + n.s("code"), 15_000) }; if (err != null) error(err); v.orEmpty()
            }
            "note" -> {
                val title = WfTemplate.render(n.s("title").ifBlank { "${wf.name} - {{tanggal}}" }, values(extra))
                val content = WfTemplate.render(n.s("content"), values(extra))
                c.notes.save(NoteEntity(c.notes.newId(), title, content, pinnedToContext = n.b("pin")))
                "Tersimpan ke Catatan Lokal: $title"
            }
            "http" -> sem.withPermit { runHttp(n, values(extra)) }
            "subflow" -> {
                val sub = c.workflows.get(n.s("workflowId")) ?: error("Sub-alur tidak ditemukan")
                if (policy.depth >= 4) throw StopRun("Sub-alur terlalu dalam (maks 4 tingkat); periksa apakah saling memanggil")
                val left = if (budget > 0) (budget - cost.get()).also { if (it <= 0) throw StopRun("Batas biaya alur tercapai") } else 0L
                val given = (n.config["inputs"] as? JsonObject).orEmpty().mapValues { (_, x) -> WfTemplate.render((x as? JsonPrimitive)?.contentOrNull.orEmpty(), values(extra)) }
                val r = runAndAwait(sub, given, policy.copy(depth = policy.depth + 1, budget = left), "subflow")
                cost.addAndGet(r.cost); setNode(runId, n.id) { it.copy(cost = it.cost + r.cost) }
                if (r.status != "done") error(r.error ?: "Sub-alur gagal"); r.result.orEmpty()
            }
            "delay" -> { val sec = n.i("seconds", 2).coerceIn(1, 120); delay(sec * 1000L); "Jeda $sec dtk selesai" }
            "output" -> WfTemplate.render(n.s("template"), values(extra))
            else -> ""
        }

        /** Jalankan dengan percobaan ulang; pembatalan dan batas biaya tidak diulang. */
        suspend fun withRetry(n: WfNode, extra: Map<String, String>): String {
            var attempt = 0
            while (true) {
                try { return runBody(n, extra) }
                catch (e: CancellationException) { throw e }
                catch (e: StopRun) { throw e }
                catch (e: Exception) { if (attempt++ >= n.retries) throw e; setNode(runId, n.id) { it.copy(progress = "coba lagi $attempt/${n.retries}") }; delay(1000L shl attempt) }
            }
        }

        /** Langkah di dalam Ulangi, dengan perilaku gagalnya sendiri. */
        suspend fun runInner(n: WfNode, extra: Map<String, String>): String = try { withRetry(n, extra) }
            catch (e: CancellationException) { throw e } catch (e: StopRun) { throw e }
            catch (e: Exception) {
                val fb = byId[n.fallbackNodeId].takeIf { n.onError == "fallback" }
                when { fb != null -> withRetry(fb, extra + ("error" to (e.message ?: ""))); n.onError == "continue" -> "[gagal: ${e.message}]"; else -> error("${n.title.ifBlank { n.id }}: ${e.message ?: e.javaClass.simpleName}") }
            }

        suspend fun runLoop(n: WfNode): String {
            val steps = WfGraph.bodiesOf(n).mapNotNull { byId[it] }.ifEmpty { error("Langkah yang diulang tidak ada") }
            val items = WfTemplate.items(WfTemplate.render(n.s("items"), values(emptyMap()))).take(n.i("max", 10).coerceIn(1, 50))
            val before = start0.nodes[n.id]?.items.orEmpty().filter { it.status == "done" }.toMutableList()
            val initial = items.map { x -> before.indexOfFirst { it.item == x }.let { i -> if (i >= 0) before.removeAt(i) else ItemRun(x) } }
            fun set(i: Int, block: (ItemRun) -> ItemRun) = setNode(runId, n.id) { nr ->
                val list = nr.items.toMutableList(); if (i in list.indices) list[i] = block(list[i])
                nr.copy(items = list, progress = "${list.count { it.status == "done" }}/${list.size}" + list.count { it.status == "failed" }.let { if (it > 0) ", $it gagal" else "" })
            }
            setNode(runId, n.id) { it.copy(items = initial, progress = "${initial.count { x -> x.status == "done" }}/${items.size}") }
            val skip = n.s("onItemError") == "skip"; val todo = items.indices.filter { initial[it].status != "done" }; val next = java.util.concurrent.atomic.AtomicInteger()
            // Beberapa pekerja mengambil item berurutan, jadi item awal selalu dikerjakan lebih dulu.
            coroutineScope { repeat(n.i("concurrency", 1).coerceIn(1, 3)) { launch {
                while (true) {
                    val i = todo.getOrNull(next.getAndIncrement()) ?: break; val item = items[i]
                    val extra = HashMap<String, String>().apply { put("item", item); put("index", "${i + 1}") }; var out = ""
                    try {
                        steps.forEach { st -> set(i) { it.copy(status = "running", note = if (steps.size > 1) st.title.ifBlank { st.id } else "") }; out = runInner(st, extra); extra[st.id] = out }
                        set(i) { it.copy(status = "done", output = out, note = "") }
                    } catch (e: CancellationException) { set(i) { it.copy(status = "cancelled", note = "") }; throw e }
                    catch (e: StopRun) { set(i) { it.copy(status = "failed", error = e.message, note = "") }; throw e }
                    catch (e: Exception) { set(i) { it.copy(status = "failed", error = e.message, note = "") }; if (!skip) throw IllegalStateException("Item ${i + 1} gagal. ${e.message}") }
                }
            } } }
            val result = _active.value[runId]?.nodes?.get(n.id)?.items.orEmpty(); val ok = result.filter { it.status == "done" }
            if (items.isNotEmpty() && ok.isEmpty()) error("Semua item gagal. ${result.firstOrNull { it.error != null }?.error.orEmpty()}")
            return buildJsonArray { ok.forEach { add(pick(it.output)) } }.toString()
        }

        suspend fun runNode(n: WfNode) {
            if (start0.nodes[n.id]?.status == "done") { finish(n.id, "done"); return }
            val deps = WfGraph.deps(n, wf) - bodies
            deps.forEach { done[it]?.await() }
            if (WfGraph.shouldSkip(n, wf, status, outputs)) { outputs[n.id] = ""; setNode(runId, n.id) { it.copy(status = "skipped") }; finish(n.id, "skipped"); return }
            val t0 = System.currentTimeMillis()
            setNode(runId, n.id) { it.copy(status = "running", error = null) }
            try {
                val out = when (n.type) {
                    "if" -> {
                        val yes = if (n.s("mode") == "ai") runAi(n.copy(config = JsonObject(n.config + ("prompt" to JsonPrimitive(n.s("condition") + "\nJawab YA atau TIDAK.")))), emptyMap()).uppercase().startsWith("YA")
                        else c.sandbox.value(jsPrefix(outputs, start0.inputs, emptyMap(), state) + "!!(" + WfTemplate.render(n.s("condition"), values(emptyMap())) + ")", 8_000).let { (v, err) -> if (err != null) error("Syarat error: $err"); v?.trim() == "true" }
                        if (yes) "ya" else "tidak"
                    }
                    "join" -> { val from = n.list("from").filter { it in done && status[it] != "skipped" }; buildJsonObject { from.forEach { id -> outputs[id]?.let { put(id, pick(it)) } } }.toString() }
                    "ask" -> {
                        val msg = WfTemplate.render(n.s("message"), values(emptyMap()))
                        if (policy.scheduled && policy.onAsk == "skip") msg else askLock.withLock {
                            val d = CompletableDeferred<Pair<String, String?>>(); asks[runId] = d
                            update(runId) { it.copy(status = "waiting", ask = AskWait(n.id, msg)) }; setNode(runId, n.id) { it.copy(status = "waiting") }
                            if (policy.scheduled) c.notifier.workflow(wf.id, "${wf.name} menunggu jawabanmu", msg.take(280))
                            val (act, txt) = withTimeoutOrNull(30 * 60_000L) { d.await() } ?: ("timeout" to null)
                            asks.remove(runId); update(runId) { it.copy(status = "running", ask = null) }
                            if (act == "timeout") throw StopRun("Tidak dijawab selama 30 menit"); if (act != "continue") throw StopRun("Dibatalkan di ${n.title.ifBlank { n.id }}"); txt ?: msg
                        }
                    }
                    "loop" -> runLoop(n)
                    else -> withRetry(n, emptyMap())
                }
                outputs[n.id] = out; setNode(runId, n.id) { it.copy(status = "done", output = out, progress = null, ms = System.currentTimeMillis() - t0) }
                if (n.type == "output") update(runId) { it.copy(result = out) }
                update(runId) { it.copy(cost = cost.get()) }; finish(n.id, "done")
            } catch (e: CancellationException) {
                setNode(runId, n.id) { it.copy(status = "cancelled") }; done[n.id]?.complete("cancelled"); throw e
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                setNode(runId, n.id) { it.copy(status = "failed", error = msg, ms = System.currentTimeMillis() - t0) }
                when {
                    n.onError == "fallback" && byId[n.fallbackNodeId] != null && cost.get().let { budget <= 0 || it < budget } -> {
                        val fb = byId[n.fallbackNodeId]!!
                        val out = try { withRetry(fb, mapOf("error" to msg)) } catch (x: CancellationException) { throw x } catch (x: Exception) { done[n.id]?.complete("failed"); throw StopRun("Langkah ${n.title.ifBlank { n.id }} dan cadangannya gagal: ${x.message}") }
                        outputs[n.id] = out; setNode(runId, n.id) { it.copy(status = "done", output = out, error = "Gagal, memakai cadangan ${fb.id}: $msg") }; finish(n.id, "done")
                    }
                    n.onError == "continue" && e !is StopRun -> { outputs[n.id] = "[gagal: $msg]"; finish(n.id, "failed") }
                    else -> { done[n.id]?.complete("failed"); throw StopRun("Langkah ${n.title.ifBlank { n.id }} gagal: $msg") }
                }
            }
        }

        var finalStatus = "done"; var finalError: String? = null
        try {
            wf.inputs.firstOrNull { it.required && start0.inputs[it.name].isNullOrBlank() }?.let { throw StopRun("Masukan \"${it.label.ifBlank { it.name }}\" belum diisi") }
            if (WfGraph.levels(wf) == null) throw StopRun("Alur ini melingkar. Perbaiki dulu di editor.")
            coroutineScope { top.forEach { launch { runNode(it) } } }
        }
        catch (e: StopRun) { finalStatus = "failed"; finalError = e.message }
        catch (_: CancellationException) { finalStatus = "cancelled"; finalError = "Dibatalkan" }
        catch (e: Exception) { finalStatus = "failed"; finalError = e.message }

        withContext(NonCancellable) {
            val r0 = _active.value[runId] ?: return@withContext
            val result = r0.result ?: wf.nodes.lastOrNull { r0.nodes[it.id]?.status == "done" }?.let { r0.nodes[it.id]?.output }
            if (result != null && finalStatus == "done" && !policy.trial) c.workflows.putState(wf.id, "last_result", result.take(2000))
            update(runId) { it.copy(status = finalStatus, error = finalError, result = result, finishedAt = System.currentTimeMillis(), cost = cost.get(), costEstimated = estimated, ask = null) }
            jobs.remove(runId); asks.remove(runId); synchronized(_active) { _active.value = _active.value - runId }; StreamService.stopIfIdle(c)
        }
    }

    /** Dengan [reuse], hasil jadwal masuk ke satu chat yang sama untuk tiap alur. */
    suspend fun sendToChat(run: WfRun, reuse: Boolean = false): String {
        val p = c.providers.getActive() ?: error("Penyedia belum aktif")
        val modelId = p.lastModelId ?: c.models.getAll(p.id).firstOrNull()?.id ?: "alur-kerja"
        val now = System.currentTimeMillis()
        val old = if (reuse) c.workflows.get(run.workflowId)?.chatId?.let { c.chats.getConversation(it) } else null
        val conv = old?.copy(updatedAt = now)?.also { c.chats.updateConversation(it) }
            ?: ConversationEntity(c.chats.newId(), "Alur: ${run.workflowName}", p.id, modelId, createdAt = now, updatedAt = now, autoTitled = true).also { c.chats.createConversation(it); if (reuse) c.workflows.setChat(run.workflowId, it.id) }
        c.chats.upsertMessage(MessageEntity(c.chats.newId(), conv.id, "user", "▶ Alur kerja **${run.workflowName}** · ${WfTime.format(run.startedAt)}", createdAt = now))
        val text = (run.result ?: run.error?.let { "Gagal: $it" } ?: "(selesai)").replace(IMG, "[gambar]")
        c.chats.upsertMessage(MessageEntity(c.chats.newId(), conv.id, "assistant", text, providerId = p.id, modelId = "alur-kerja", costRupiah = run.cost, createdAt = now + 1))
        return conv.id
    }

    companion object {
        private val SECRET = Regex("""\{\{\s*secret\.([A-Za-z0-9_]+)\s*\}\}""")
        private val IMG = Regex("""img_file://\S+""")
        fun statusLabel(s: String) = when (s) { "running" -> "berjalan"; "waiting" -> "menunggu"; "done" -> "selesai"; "failed" -> "gagal"; "cancelled" -> "dibatalkan"; "skipped" -> "dilewati"; else -> "antre" }
        fun extractJson(text: String): String? {
            val s = text.indexOfFirst { it == '{' || it == '[' }; val e = text.indexOfLast { it == '}' || it == ']' }
            if (s < 0 || e <= s) return null; val sub = text.substring(s, e + 1); return WfJson.parseOrNull(sub)?.let { sub }
        }
    }
}
