package com.kaitaz.app.workflow

import com.kaitaz.app.tools.HttpTool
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

data class NodeRun(val status: String = "pending", val output: String = "", val error: String? = null, val ms: Long = 0, val cost: Long = 0, val progress: String? = null, val images: List<String> = emptyList())
data class AskWait(val nodeId: String, val message: String)
data class WfRun(
    val id: String, val workflowId: String, val workflowName: String, val trigger: String = "manual",
    val inputs: Map<String, String> = emptyMap(), val order: List<String> = emptyList(),
    val titles: Map<String, String> = emptyMap(), val types: Map<String, String> = emptyMap(),
    val nodes: Map<String, NodeRun> = emptyMap(), val status: String = "running", val error: String? = null,
    val result: String? = null, val ask: AskWait? = null, val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null, val cost: Long = 0, val costEstimated: Boolean = false, val conversationId: String? = null
) { val finished: Boolean get() = status in setOf("done", "failed", "cancelled") }

object WfNodeTypes {
    val all = listOf("ai", "tool", "code", "if", "loop", "join", "ask", "note", "http", "subflow", "delay", "output")
    fun label(t: String) = when (t) {
        "ai" -> "AI"; "tool" -> "Alat"; "code" -> "Kode"; "if" -> "Kondisi"; "loop" -> "Ulangi"; "join" -> "Gabung"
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
            updatedAt = o.l("updatedAt") ?: 0, exposeAsTool = o.b("exposeAsTool") ?: false,
            toolName = o.s("toolName").orEmpty(), toolDescription = o.s("toolDescription").orEmpty(), toolConfirm = o.b("toolConfirm") ?: true
        )
    }

    fun encodeList(list: List<Workflow>, includeId: Boolean = true): String = buildJsonObject { put("format", "kaitaz-workflows-2"); putJsonArray("workflows") { list.forEach { add(encode(it, includeId)) } } }.toString()
    fun decodeList(text: String, newId: () -> String): List<Workflow> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val arr = when (root) { is JsonArray -> root; is JsonObject -> root["workflows"] as? JsonArray ?: JsonArray(listOf(root)); else -> return emptyList() }
        return arr.mapNotNull { (it as? JsonObject)?.let { o -> decode(o, newId) } }
    }
    fun parseOrNull(s: String): JsonElement? = runCatching { json.parseToJsonElement(s) }.getOrNull()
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
    fun loopBodies(wf: Workflow): Set<String> = wf.nodes.filter { it.type == "loop" }.map { it.s("body") }.filter { it.isNotEmpty() }.toSet()
    fun deps(n: WfNode, wf: Workflow, seen: Set<String> = emptySet()): Set<String> {
        val ids = wf.nodes.map { it.id }.toSet(); val out = LinkedHashSet<String>()
        strings(n.config).forEach { s -> WfTemplate.refs(s).forEach { out.add(it) } }
        if (n.type == "code" || (n.type == "if" && n.s("mode") != "ai")) CODE_REF.findAll(n.s("code") + "\n" + n.s("condition")).forEach { m -> out.add(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
        out.addAll(n.after)
        if (n.type == "join") out.addAll(n.list("from"))
        if (n.type == "loop") { wf.nodes.firstOrNull { it.id == n.s("body") && it.id != n.id && it.id !in seen }?.let { body -> out.addAll(deps(body, wf, seen + n.id) - n.id) }; out.remove(n.s("body")) }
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
        wf.nodes.forEach { n -> if (n.type == "tool" && n.s("tool").isNotBlank() && n.s("tool") !in toolNames) errs.add("Langkah ${n.id}: alat \"${n.s("tool")}\" tidak aktif") }
        return errs.distinct()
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
            val d = deps(n, wf).filter { it !in bodies }; if (n.id in bodies) return@forEach
            if (d.isEmpty()) append("  start --> ${n.id}\n") else d.forEach { append("  $it --> ${n.id}\n") }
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
