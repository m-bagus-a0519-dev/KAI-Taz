package com.kaitaz.app.workflow

import com.kaitaz.app.tools.HttpTool
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class WfInput(val name: String, val label: String = "", val type: String = "text", val default: String = "", val options: List<String> = emptyList(), val required: Boolean = true)
data class WfNode(
    val id: String, val type: String, val title: String = "", val config: JsonObject = JsonObject(emptyMap()),
    val after: List<String> = emptyList(), val onError: String = "stop", val fallbackNodeId: String = "", val retries: Int = 0
) {
    fun s(k: String) = (config[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun b(k: String) = (config[k] as? JsonPrimitive)?.booleanOrNull ?: false
    fun i(k: String, def: Int) = (config[k] as? JsonPrimitive)?.intOrNull ?: def
    fun list(k: String) = (config[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}

data class WfSchedule(
    val enabled: Boolean = false, val kind: String = "daily", val time: String = "07:00",
    val days: List<Int> = listOf(1, 2, 3, 4, 5), val everyHours: Int = 6,
    val inputs: Map<String, String> = emptyMap(), val autoApprove: List<String> = emptyList(),
    val onAsk: String = "pause", val missed: String = "run", val budget: Long = 1500,
    val toChat: Boolean = true, val toNote: Boolean = false, val notify: Boolean = true
)

data class Workflow(
    val id: String, val name: String, val description: String = "", val inputs: List<WfInput> = emptyList(),
    val nodes: List<WfNode> = emptyList(), val budget: Long = 2000, val maxParallel: Int = 3,
    val schedule: WfSchedule = WfSchedule(), val chatId: String? = null, val updatedAt: Long = System.currentTimeMillis(),
    val exposeAsTool: Boolean = false, val toolName: String = "", val toolDescription: String = "", val toolConfirm: Boolean = true
)

/** Satu item di langkah Ulangi. [item] teks utuhnya, dipakai mengenali item saat mengulang yang gagal. */
@Serializable
data class ItemRun(val item: String = "", val status: String = "pending", val output: String = "", val error: String? = null, val note: String = "")
@Serializable
data class NodeRun(val status: String = "pending", val output: String = "", val error: String? = null, val ms: Long = 0, val cost: Long = 0, val progress: String? = null, val images: List<String> = emptyList(), val items: List<ItemRun> = emptyList())
@Serializable
data class AskWait(val nodeId: String, val message: String)
@Serializable
data class WfRun(
    val id: String, val workflowId: String, val workflowName: String, val trigger: String = "manual",
    val inputs: Map<String, String> = emptyMap(), val order: List<String> = emptyList(),
    val titles: Map<String, String> = emptyMap(), val types: Map<String, String> = emptyMap(),
    val nodes: Map<String, NodeRun> = emptyMap(), val status: String = "running", val error: String? = null,
    val result: String? = null, val ask: AskWait? = null, val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null, val cost: Long = 0, val costEstimated: Boolean = false, val conversationId: String? = null
) {
    val failedItems: Int get() = nodes.values.sumOf { n -> n.items.count { it.status == "failed" } }
    val finished: Boolean get() = status in setOf("done", "failed", "cancelled")
}

object WfNodeTypes {
    val all = listOf("ai", "agent", "tool", "code", "if", "loop", "join", "ask", "note", "http", "subflow", "delay", "output")
    fun label(t: String) = when (t) {
        "ai" -> "AI"; "agent" -> "Agent"; "tool" -> "Alat"; "code" -> "Kode"; "if" -> "Kondisi"; "loop" -> "Ulangi"; "join" -> "Gabung"
        "ask" -> "Tanya aku"; "note" -> "Catatan Lokal"; "http" -> "Webhook / HTTP"; "subflow" -> "Sub-Alur"; "delay" -> "Jeda"; "output" -> "Keluaran"; else -> t
    }
}

object WfJson {
    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.strs(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    fun encode(w: Workflow, includeId: Boolean = true): JsonObject = buildJsonObject {
        if (includeId) put("id", w.id)
        put("name", w.name); put("description", w.description); put("budget", w.budget); put("maxParallel", w.maxParallel)
        put("exposeAsTool", w.exposeAsTool); put("toolName", w.toolName); put("toolDescription", w.toolDescription); put("toolConfirm", w.toolConfirm)
        putJsonArray("inputs") { w.inputs.forEach { i -> add(buildJsonObject { put("name", i.name); put("label", i.label); put("type", i.type); put("default", i.default); put("required", i.required); putJsonArray("options") { i.options.forEach { add(JsonPrimitive(it)) } } }) } }
        putJsonArray("nodes") { w.nodes.forEach { n -> add(buildJsonObject { put("id", n.id); put("type", n.type); put("title", n.title); put("config", n.config); putJsonArray("after") { n.after.forEach { add(JsonPrimitive(it)) } }; put("onError", n.onError); put("fallbackNodeId", n.fallbackNodeId); put("retries", n.retries) }) } }
        val sc = w.schedule
        putJsonObject("schedule") {
            put("enabled", if (includeId) sc.enabled else false); put("kind", sc.kind); put("time", sc.time); put("everyHours", sc.everyHours)
            putJsonArray("days") { sc.days.forEach { add(JsonPrimitive(it)) } }
            putJsonObject("inputs") { sc.inputs.forEach { (k, v) -> put(k, v) } }
            putJsonArray("autoApprove") { sc.autoApprove.forEach { add(JsonPrimitive(it)) } }
            put("onAsk", sc.onAsk); put("missed", sc.missed); put("budget", sc.budget); put("toChat", sc.toChat); put("toNote", sc.toNote); put("notify", sc.notify)
        }
        if (includeId) w.chatId?.let { put("chatId", it) }
        put("updatedAt", w.updatedAt)
    }

    fun decode(o: JsonObject, newId: () -> String): Workflow? {
        val name = o.s("name")?.takeIf { it.isNotBlank() } ?: return null
        val sc = o["schedule"] as? JsonObject
        return Workflow(
            id = o.s("id") ?: newId(), name = name, description = o.s("description").orEmpty(),
            budget = o.l("budget") ?: 2000, maxParallel = (o.i("maxParallel") ?: 3).coerceIn(1, 6),
            inputs = (o["inputs"] as? JsonArray).orEmpty().mapNotNull { e ->
                val i = e as? JsonObject ?: return@mapNotNull null
                WfInput(WfGraph.slug(i.s("name") ?: return@mapNotNull null), i.s("label").orEmpty(), i.s("type") ?: "text", i.s("default").orEmpty(), i.strs("options"), i.b("required") ?: true)
            },
            nodes = (o["nodes"] as? JsonArray).orEmpty().mapNotNull { e ->
                val n = e as? JsonObject ?: return@mapNotNull null
                val type = n.s("type")?.takeIf { it in WfNodeTypes.all } ?: return@mapNotNull null
                WfNode(WfGraph.slug(n.s("id") ?: return@mapNotNull null), type, n.s("title").orEmpty(), (n["config"] as? JsonObject) ?: JsonObject(emptyMap()), n.strs("after"), n.s("onError") ?: "stop", n.s("fallbackNodeId").orEmpty(), (n.i("retries") ?: 0).coerceIn(0, 3))
            },
            schedule = if (sc == null) WfSchedule() else WfSchedule(
                sc.b("enabled") ?: false, sc.s("kind") ?: "daily", sc.s("time") ?: "07:00",
                (sc["days"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }.ifEmpty { listOf(1, 2, 3, 4, 5) },
                (sc.i("everyHours") ?: 6).coerceIn(1, 24),
                (sc["inputs"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }.orEmpty(),
                sc.strs("autoApprove"), sc.s("onAsk") ?: "pause", sc.s("missed") ?: "run", sc.l("budget") ?: 1500,
                sc.b("toChat") ?: true, sc.b("toNote") ?: false, sc.b("notify") ?: true
            ),
            chatId = o.s("chatId"), updatedAt = o.l("updatedAt") ?: 0, exposeAsTool = o.b("exposeAsTool") ?: false,
            toolName = o.s("toolName").orEmpty(), toolDescription = o.s("toolDescription").orEmpty(), toolConfirm = o.b("toolConfirm") ?: true
        )
    }

    fun encodeList(list: List<Workflow>, includeId: Boolean = true): String = buildJsonObject { put("format", "kaitaz-workflows-2"); putJsonArray("workflows") { list.forEach { add(encode(it, includeId)) } } }.toString()
    fun decodeList(text: String, newId: () -> String): List<Workflow> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val arr = when (root) { is JsonArray -> root; is JsonObject -> root["workflows"] as? JsonArray ?: JsonArray(listOf(root)); else -> return emptyList() }
        return arr.mapNotNull { (it as? JsonObject)?.let { o -> decode(o, newId) } }
    }
    /** kotlinx menerima teks tanpa kutip (halo) sebagai nilai JSON; di sini hanya JSON yang benar yang diterima. */
    fun parseOrNull(s: String): JsonElement? = runCatching { json.parseToJsonElement(s) }.getOrNull()?.takeIf { valid(it) }
    private val LITERAL = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?|true|false|null""")
    private fun valid(e: JsonElement): Boolean = when (e) { is JsonObject -> e.values.all { valid(it) }; is JsonArray -> e.all { valid(it) }; is JsonPrimitive -> e.isString || LITERAL.matches(e.content) }
}

object WfTemplate {
    val REF = Regex("""\{\{\s*([A-Za-z_][A-Za-z0-9_]*)((?:\.[A-Za-z0-9_\-]+)*)\s*(\|\s*json\s*)?\}\}""")
    private val id = Locale.forLanguageTag("id-ID")
    fun refs(text: String): Set<String> = REF.findAll(text).map { it.groupValues[1] }.toSet()
    fun builtins(now: ZonedDateTime): Map<String, String> {
        val d = now.toLocalDate(); val f = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", id)
        val monday = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return mapOf("hari_ini" to d.format(f), "kemarin" to d.minusDays(1).format(f), "besok" to d.plusDays(1).format(f), "tanggal" to d.toString(),
            "waktu" to now.format(DateTimeFormatter.ofPattern("HH:mm", id)), "minggu_ini" to "${monday.format(DateTimeFormatter.ofPattern("d MMM", id))} – ${monday.plusDays(6).format(DateTimeFormatter.ofPattern("d MMM yyyy", id))}",
            "bulan_ini" to d.format(DateTimeFormatter.ofPattern("MMMM yyyy", id)))
    }
    /** Untuk URL: isian di-encode, kecuali yang berada di awal (misalnya alamat server). */
    fun renderUrl(tpl: String, values: Map<String, String>): String = REF.replace(tpl) { m ->
        val v = render(m.value, values); if (m.range.first == 0 || v == m.value) v else java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    }
    fun render(tpl: String, values: Map<String, String>, jsonMode: Boolean = false): String = REF.replace(tpl) { m ->
        val base = values[m.groupValues[1]] ?: return@replace m.value
        val path = m.groupValues[2].removePrefix(".")
        val v = if (path.isEmpty()) base else HttpTool.pick(base, path)
        when { m.groupValues[3].isNotEmpty() -> if (WfJson.parseOrNull(v) != null) v else JsonPrimitive(v).toString(); jsonMode -> JsonPrimitive(v).toString().removeSurrounding("\""); else -> v }
    }
    fun items(text: String): List<String> {
        val el = WfJson.parseOrNull(text.trim())
        if (el is JsonArray) return el.map { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        return text.lines().map { it.trim().removePrefix("- ").removePrefix("* ").trim() }.filter { it.isNotEmpty() }
    }
}

object WfGraph {
    private val CODE_REF = Regex("""\bdata\s*(?:\.\s*([A-Za-z_][A-Za-z0-9_]*)|\[\s*["']([A-Za-z0-9_]+)["']\s*\])""")
    val builtinNames = setOf("hari_ini", "kemarin", "besok", "tanggal", "waktu", "minggu_ini", "bulan_ini", "state")
    fun slug(raw: String): String = raw.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifEmpty { "node" }.let { if (it[0].isDigit()) "n_$it" else it }.take(40)
    private fun strings(e: JsonElement?): List<String> = when (e) { is JsonPrimitive -> listOfNotNull(e.contentOrNull); is JsonObject -> e.values.flatMap { strings(it) }; is JsonArray -> e.flatMap { strings(it) }; else -> emptyList() }
    /** Isi langkah Ulangi, berurutan. Alur lama hanya menyimpan satu di `body`. */
    fun bodiesOf(n: WfNode): List<String> = n.list("bodies").ifEmpty { listOf(n.s("body")) }.filter { it.isNotBlank() && it != n.id }.distinct()
    /** Langkah yang hanya dijalankan oleh langkah lain (isi loop dan cadangan), bukan oleh alur utama. */
    fun loopBodies(wf: Workflow): Set<String> = (wf.nodes.filter { it.type == "loop" }.flatMap { bodiesOf(it) } + wf.nodes.filter { it.onError == "fallback" }.map { it.fallbackNodeId }).filter { it.isNotEmpty() }.toSet()

    /** Ada kondisi di hulunya, jadi langkah ini mungkin tidak dijalankan. */
    fun conditional(id: String, wf: Workflow, seen: Set<String> = emptySet()): Boolean {
        if (id in seen) return false
        val n = wf.nodes.firstOrNull { it.id == id } ?: return false
        return wf.nodes.any { it.type == "if" && (id in it.list("then") || id in it.list("else")) } || deps(n, wf).any { conditional(it, wf, seen + id) }
    }

    /**
     * Langkah dilewati bila tidak dipilih kondisinya, atau semua cabang bersyarat di hulunya dilewati.
     * Keluaran & Gabung lebih longgar: hanya dilewati bila semua sumbernya dilewati, supaya hasil akhir tetap keluar.
     */
    fun shouldSkip(n: WfNode, wf: Workflow, status: Map<String, String>, outputs: Map<String, String>): Boolean {
        val gates = wf.nodes.filter { it.type == "if" && (n.id in it.list("then") || n.id in it.list("else")) }
        if (gates.isNotEmpty() && gates.none { g -> status[g.id] != "skipped" && n.id in g.list(if (outputs[g.id] == "ya") "then" else "else") }) return true
        val deps = deps(n, wf) - loopBodies(wf); val skipped = deps.filter { status[it] == "skipped" }
        if (skipped.isEmpty()) return false
        return if (n.type == "output" || n.type == "join") skipped.size == deps.size else deps.filter { conditional(it, wf) }.all { it in skipped }
    }

    /** Ganti id langkah/masukan sekaligus semua rujukannya. */
    fun rename(nodes: List<WfNode>, old: String, new: String): List<WfNode> {
        if (old == new) return nodes
        val ref = Regex("""(\{\{\s*)${Regex.escape(old)}(?=[\s.|}])"""); val dot = Regex("""(\bdata\s*\.\s*)${Regex.escape(old)}\b"""); val idx = Regex("""(\bdata\s*\[\s*["'])${Regex.escape(old)}(?=["'])""")
        fun fix(e: JsonElement, key: String?, code: Boolean): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { (k, v) -> fix(v, k, code) })
            is JsonArray -> JsonArray(e.map { fix(it, key, code) })
            is JsonPrimitive -> if (!e.isString) e else {
                var s = e.content
                if (key in setOf("then", "else", "from", "body", "bodies") && s == old) s = new
                s = ref.replace(s) { it.groupValues[1] + new }
                if (code) { s = dot.replace(s) { it.groupValues[1] + new }; s = idx.replace(s) { it.groupValues[1] + new } }
                JsonPrimitive(s)
            }
        }
        return nodes.map { n -> n.copy(id = if (n.id == old) new else n.id, config = fix(n.config, null, n.type == "code" || n.type == "if") as JsonObject, after = n.after.map { if (it == old) new else it }, fallbackNodeId = if (n.fallbackNodeId == old) new else n.fallbackNodeId) }
    }
    /** Masukan yang tidak ditanyakan lagi: nilainya ditanam langsung ke langkah. */
    fun fixInputs(wf: Workflow, names: Set<String>): Workflow {
        val vals = wf.inputs.filter { it.name in names }.associate { it.name to it.default }; if (vals.isEmpty()) return wf
        val inputRef = Regex("""\binput\s*\.\s*([A-Za-z_][A-Za-z0-9_]*)""")
        fun fix(e: JsonElement, code: Boolean): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { fix(it.value, code) }); is JsonArray -> JsonArray(e.map { fix(it, code) })
            is JsonPrimitive -> if (!e.isString) e else {
                val json = e.content.trimStart().startsWith("{") && !e.content.trimStart().startsWith("{{")
                val s = WfTemplate.REF.replace(e.content) { m -> if (m.groupValues[1] in vals) WfTemplate.render(m.value, vals, json) else m.value }
                JsonPrimitive(if (!code) s else inputRef.replace(s) { m -> vals[m.groupValues[1]]?.let { JsonPrimitive(it).toString() } ?: m.value })
            }
        }
        return wf.copy(inputs = wf.inputs.filter { it.name !in vals }, nodes = wf.nodes.map { it.copy(config = fix(it.config, it.type == "code" || it.type == "if") as JsonObject) })
    }
    fun deps(n: WfNode, wf: Workflow, seen: Set<String> = emptySet()): Set<String> {
        val ids = wf.nodes.map { it.id }.toSet(); val out = LinkedHashSet<String>()
        strings(n.config).forEach { s -> WfTemplate.refs(s).forEach { out.add(it) } }
        if (n.type == "code" || (n.type == "if" && n.s("mode") != "ai")) CODE_REF.findAll(n.s("code") + "\n" + n.s("condition")).forEach { m -> out.add(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
        out.addAll(n.after)
        if (n.type == "join") out.addAll(n.list("from"))
        if (n.type == "loop") { val bodies = bodiesOf(n); wf.nodes.filter { it.id in bodies && it.id !in seen }.forEach { body -> out.addAll(deps(body, wf, seen + n.id) - n.id) }; out.removeAll(bodies.toSet()) }
        if (n.onError == "fallback") { wf.nodes.firstOrNull { it.id == n.fallbackNodeId && it.id != n.id && it.id !in seen }?.let { fb -> out.addAll(deps(fb, wf, seen + n.id) - n.id) }; out.remove(n.fallbackNodeId) }
        wf.nodes.filter { it.type == "if" && (n.id in it.list("then") || n.id in it.list("else")) }.forEach { out.add(it.id) }
        out.remove(n.id); return out.filter { it in ids }.toSet()
    }
    fun levels(wf: Workflow): Map<String, Int>? {
        val bodies = loopBodies(wf); val nodes = wf.nodes.filter { it.id !in bodies }
        val dep = nodes.associate { it.id to (deps(it, wf) - bodies) }; val level = HashMap<String, Int>(); val visiting = HashSet<String>()
        fun visit(id: String): Int? {
            level[id]?.let { return it }; if (!visiting.add(id)) return null
            var lv = 0; for (d in dep[id].orEmpty()) { val x = visit(d) ?: return null; lv = maxOf(lv, x + 1) }
            visiting.remove(id); level[id] = lv; return lv
        }
        for (n in nodes) visit(n.id) ?: return null; return level
    }
    fun validate(wf: Workflow, toolNames: Set<String>): List<String> {
        val errs = ArrayList<String>()
        if (wf.name.isBlank()) errs.add("Nama alur wajib diisi")
        if (wf.nodes.isEmpty()) errs.add("Tambahkan minimal satu langkah")
        if (levels(wf) == null) errs.add("Ada langkah melingkar (siklus)")
        val ids = wf.nodes.map { it.id }; val idSet = ids.toSet(); val inputNames = wf.inputs.map { it.name }.toSet()
        ids.groupBy { it }.filter { it.value.size > 1 }.keys.forEach { errs.add("ID \"$it\" dipakai lebih dari satu langkah") }
        (idSet intersect inputNames).forEach { errs.add("\"$it\" dipakai sebagai nama masukan dan ID langkah") }
        val loopOnly = wf.nodes.filter { it.type == "loop" }.flatMap { bodiesOf(it) }.toSet()
        val embedded = loopBodies(wf); val known = idSet + inputNames + builtinNames + setOf("secret")
        val mustHave = mapOf("ai" to "prompt", "agent" to "goal", "code" to "code", "if" to "condition", "http" to "url", "loop" to "items", "subflow" to "workflowId", "tool" to "tool", "note" to "content", "output" to "template")
        wf.nodes.forEach { n ->
            val label = "Langkah ${n.title.ifBlank { n.id }}"
            mustHave[n.type]?.let { k -> if (n.s(k).isBlank()) errs.add("$label: ${fieldLabel(k)} masih kosong") }
            if (n.type == "tool" && n.s("tool").isNotBlank() && n.s("tool") !in toolNames) errs.add("$label: alat \"${n.s("tool")}\" tidak aktif")
            if (n.type == "agent") n.list("tools").filter { it !in toolNames }.forEach { errs.add("$label: alat \"$it\" tidak aktif") }
            if (n.type == "loop") { val bodies = bodiesOf(n); if (bodies.none { it in idSet }) errs.add("$label: pilih langkah yang diulang"); bodies.forEach { b -> val x = wf.nodes.firstOrNull { it.id == b }; if (x == null && bodies.any { it in idSet }) errs.add("$label: langkah \"$b\" tidak ada") else if (x != null && x.type !in EMBEDDABLE) errs.add("$label: langkah ${WfNodeTypes.label(x.type)} tidak bisa diulang") } }
            if (n.id !in embedded) deps(n, wf).filter { it in loopOnly && !(n.type == "loop") }.forEach { b -> errs.add("$label: hasil \"$b\" hanya ada di dalam Ulangi. Pakai hasil langkah Ulangi-nya") }
            if (n.type == "join" && n.list("from").none { it in idSet }) errs.add("$label: pilih langkah yang digabung")
            if (n.type == "if" && (n.list("then") + n.list("else")).none { it in idSet }) errs.add("$label: pilih langkah untuk Ya atau Tidak")
            if (n.type == "subflow" && n.s("workflowId") == wf.id) errs.add("$label: alur tidak boleh memanggil dirinya sendiri")
            if (n.onError == "fallback") { val fb = wf.nodes.firstOrNull { it.id == n.fallbackNodeId }; if (fb == null || fb.id == n.id) errs.add("$label: pilih langkah cadangan") else if (fb.type !in EMBEDDABLE) errs.add("$label: ${WfNodeTypes.label(fb.type)} tidak bisa jadi cadangan") }
            val extra = if (n.id in embedded) setOf("item", "index", "error") else emptySet()
            strings(n.config).flatMap { WfTemplate.refs(it) }.filter { it !in known && it !in extra }.distinct().forEach { errs.add("$label: {{$it}} tidak dikenal") }
        }
        return errs.distinct()
    }
    val EMBEDDABLE = setOf("ai", "agent", "tool", "code", "note", "http", "subflow", "delay", "output")
    private fun fieldLabel(k: String) = when (k) { "prompt" -> "prompt"; "goal" -> "tujuan"; "code" -> "kode"; "condition" -> "syarat"; "url" -> "URL"; "items" -> "daftar item"; "workflowId" -> "sub-alur"; "tool" -> "alat"; "template" -> "isi keluaran"; else -> "isi" }

    enum class Change { BARU, DIHAPUS, DIUBAH, TETAP }
    /** Beda dua versi alur per langkah: (perubahan, langkah, rincian). */
    fun diff(old: Workflow, new: Workflow): List<Triple<Change, WfNode, String>> {
        val before = old.nodes.associateBy { it.id }; val after = new.nodes.map { it.id }.toSet()
        return new.nodes.map { n ->
            val o = before[n.id]
            if (o == null) Triple(Change.BARU, n, "") else {
                val parts = ArrayList<String>()
                if (o.type != n.type) parts.add("jenis ${WfNodeTypes.label(o.type)} → ${WfNodeTypes.label(n.type)}")
                if (o.title != n.title) parts.add("judul"); if (o.after.toSet() != n.after.toSet()) parts.add("urutan")
                (o.config.keys + n.config.keys).filter { (o.config[it] ?: JsonPrimitive("")) != (n.config[it] ?: JsonPrimitive("")) }.forEach { k -> parts.add(if (o.config[k] is JsonPrimitive && n.config[k] is JsonPrimitive && (o.s(k) + n.s(k)).length < 60) "$k: ${o.s(k).ifBlank { "kosong" }} → ${n.s(k).ifBlank { "kosong" }}" else k) }
                if (o.onError != n.onError || o.fallbackNodeId != n.fallbackNodeId || o.retries != n.retries) parts.add("perilaku saat gagal")
                Triple(if (parts.isEmpty()) Change.TETAP else Change.DIUBAH, n, parts.joinToString(", "))
            }
        } + old.nodes.filter { it.id !in after }.map { Triple(Change.DIHAPUS, it, "") }
    }
    /** Masukan yang cocok untuk kiriman dari app lain, atau null bila alur ini tidak bisa menerimanya. */
    fun shareInput(wf: Workflow, isFile: Boolean, isImage: Boolean): WfInput? = when {
        !isFile -> wf.inputs.firstOrNull { it.type == "longtext" } ?: wf.inputs.firstOrNull { it.type == "text" }
        isImage -> wf.inputs.firstOrNull { it.type == "image" } ?: wf.inputs.firstOrNull { it.type == "file" }
        else -> wf.inputs.firstOrNull { it.type == "file" }
    }
    /** Langkah yang hasilnya boleh dipakai ulang saat mengulang yang gagal: selesai dan tidak bergantung pada yang akan diulang. */
    fun reusable(wf: Workflow, run: WfRun): Set<String> {
        val ok = run.nodes.filter { (_, v) -> v.status == "done" && v.items.none { it.status == "failed" } }.keys
        val memo = HashMap<String, Boolean>()
        fun good(id: String): Boolean = memo[id] ?: run { memo[id] = false; val n = wf.nodes.firstOrNull { it.id == id }; val r = n != null && id in ok && (deps(n, wf) - loopBodies(wf)).all { run.nodes[it]?.status == "skipped" || good(it) }; memo[id] = r; r }
        return wf.nodes.map { it.id }.filter { good(it) }.toSet()
    }

    fun mermaid(wf: Workflow): String = buildString {
        append("flowchart TD\n  start([\"Masukan\"])\n")
        val bodies = loopBodies(wf)
        wf.nodes.forEach { n ->
            val t = (WfNodeTypes.label(n.type) + ": " + n.title.ifBlank { n.id }).replace("\"", "'").take(38)
            val shape = when (n.type) { "if" -> "{\"$t\"}"; "join" -> "[[\"$t\"]]"; "output" -> "([\"$t\"])"; else -> "[\"$t\"]" }
            append("  ${n.id}$shape\n")
        }
        wf.nodes.forEach { n ->
            if (n.id in bodies) return@forEach
            val d = deps(n, wf).filter { it !in bodies }
            if (d.isEmpty()) append("  start --> ${n.id}\n") else d.forEach { src ->
                val s = wf.nodes.first { it.id == src }
                val tag = if (s.type != "if") "" else if (n.id in s.list("then")) "|Ya|" else if (n.id in s.list("else")) "|Tidak|" else ""
                append("  $src -->$tag ${n.id}\n")
            }
            if (n.type == "loop") bodiesOf(n).filter { b -> wf.nodes.any { it.id == b } }.let { bs -> bs.firstOrNull()?.let { append("  ${n.id} -.->|tiap item| $it\n") }; bs.zipWithNext { x, y -> append("  $x -.-> $y\n") } }
            if (n.onError == "fallback" && n.fallbackNodeId.isNotBlank()) append("  ${n.id} -.->|bila gagal| ${n.fallbackNodeId}\n")
        }
    }
}

object WfTime {
    private fun parseTime(t: String): LocalTime = runCatching { LocalTime.parse(t.padStart(5, '0')) }.getOrDefault(LocalTime.of(7, 0))
    fun next(s: WfSchedule, from: Long, zone: ZoneId = ZoneId.of("Asia/Jakarta")): Long {
        val now = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(from), zone); val t = parseTime(s.time)
        return when (s.kind) {
            "interval" -> { var c = now.toLocalDate().atTime(t).atZone(zone); val step = s.everyHours.coerceIn(1, 24).toLong(); while (c.isAfter(now)) c = c.minusHours(step); while (!c.isAfter(now)) c = c.plusHours(step); c.toInstant().toEpochMilli() }
            "weekly" -> { val days = s.days.filter { it in 1..7 }.ifEmpty { listOf(1) }.toSet(); var d: LocalDate = now.toLocalDate(); repeat(8) { val c = d.atTime(t).atZone(zone); if (d.dayOfWeek.value in days && c.isAfter(now)) return c.toInstant().toEpochMilli(); d = d.plusDays(1) }; now.plusDays(1).toInstant().toEpochMilli() }
            else -> { var c = now.toLocalDate().atTime(t).atZone(zone); if (!c.isAfter(now)) c = c.plusDays(1); c.toInstant().toEpochMilli() }
        }
    }
    fun describe(s: WfSchedule): String = when (s.kind) {
        "interval" -> "Setiap ${s.everyHours} jam (mulai ${s.time})"
        "weekly" -> s.days.sorted().filter { it in 1..7 }.joinToString(", ") { listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")[it - 1] } + " · ${s.time}"
        else -> "Setiap hari · ${s.time}"
    }
    fun format(ms: Long, zone: ZoneId = ZoneId.of("Asia/Jakarta")): String = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), zone).format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.forLanguageTag("id-ID")))
}
