package com.kaitaz.app.tools

import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.remote.WebSource
import com.kaitaz.app.data.repo.*
import com.kaitaz.app.data.secure.ApiKeyStore
import com.kaitaz.app.domain.*
import com.kaitaz.app.engine.JsSandbox
import com.kaitaz.app.engine.PythonSandbox
import com.kaitaz.app.workflow.*
import kotlinx.serialization.json.*
import java.io.File

data class ToolContext(val attachments: Map<String, String>, val conversationId: String? = null, val workspaceId: String? = null)
data class ToolOutput(val text: String, val error: Boolean = false, val sources: List<WebSource> = emptyList(), val images: List<String> = emptyList())

abstract class AgentTool(val name: String, val title: String, val kind: String, val outward: Boolean, val confirm: Boolean, val readOnly: Boolean = true) {
    abstract fun definition(): JsonObject
    open fun inputDisplay(args: JsonObject): String = prettyArgs(args)
    abstract suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput
    companion object {
        private val pretty = Json { prettyPrint = true }
        fun prettyArgs(args: JsonObject): String = if (args.isEmpty()) "(tanpa isian)" else runCatching { pretty.encodeToString(JsonObject.serializer(), args) }.getOrDefault(args.toString())
        fun argStr(args: JsonObject, vararg keys: String): String {
            for (k in keys) { val v = (args[k] as? JsonPrimitive)?.contentOrNull?.trim(); if (!v.isNullOrEmpty()) return v }
            return ""
        }
    }
}

class ToolRegistry(
    private val cacheDir: File, private val settings: SettingsStore, val store: ToolStore,
    private val keys: ApiKeyStore, private val extractor: FileExtractor, private val notes: NoteRepository,
    private val sandbox: () -> JsSandbox, private val python: () -> PythonSandbox,
    private val workflows: () -> WorkflowStore, private val wfRunner: () -> WorkflowRunner
) {
    private inner class CalcTool : AgentTool(AgentPrompts.CALCULATOR, "Kalkulator", "calc", false, false, true) {
        override fun definition() = ToolJson.function(name, "Kalkulator presisi BigDecimal instan (<5ms). Dukung + - * / ^ %, sum, avg, compound, tax, discount.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("expression") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("expression")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "expression", "expr").ifEmpty { prettyArgs(args) }
        override suspend fun run(args: JsonObject, ctx: ToolContext) = CalculatorEngine.evaluate(argStr(args, "expression", "expr")).let { ToolOutput(it.value, it.error) }
    }

    private inner class RunJs : AgentTool(AgentPrompts.RUN_JS, "Jalankan JavaScript", "code", settings.state.value.allowCodeInternet, settings.state.value.allowCodeInternet, !settings.state.value.allowCodeInternet) {
        override fun definition() = ToolJson.function(name, "Jalankan JavaScript (ES2020) untuk olah JSON/CSV/ATTACHMENTS." + if (settings.state.value.allowCodeInternet) " Tersedia httpGet(url)." else "",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("code") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("code")) } })
        override fun inputDisplay(args: JsonObject) = JsWrapper.codeFrom(args.toString())
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val s = settings.state.value
            val r = sandbox().run(JsWrapper.codeFrom(args.toString()), ctx.attachments, 15_000, s.maxToolOutputChars, s.allowCodeInternet, s.allowLocalNetwork)
            return ToolOutput(r.output, r.error)
        }
    }

    private inner class RunPython : AgentTool(AgentPrompts.RUN_PY, "Jalankan Python", "python", false, false, true) {
        override fun definition() = ToolJson.function(name, "Jalankan skrip Python (CPython penuh via KAI Python Engine jika terpasang termasuk NumPy/Pandas/Matplotlib/SymPy, atau sandbox ringan offline).",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("code") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("code")) } })
        override fun inputDisplay(args: JsonObject) = JsWrapper.codeFrom(args.toString())
        override suspend fun run(args: JsonObject, ctx: ToolContext) = python().run(JsWrapper.codeFrom(args.toString()), ctx.attachments, settings.state.value.maxToolOutputChars).let { ToolOutput(it.output, it.error, images = it.images) }
    }

    private inner class Search : AgentTool("cari_web", "Cari web", "search", true, false, true) {
        override fun definition() = ToolJson.function(name, "Cari informasi terbaru di internet.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("query") { put("type", "string") }; putJsonObject("jumlah") { put("type", "integer") } }; putJsonArray("required") { add(JsonPrimitive("query")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "query", "q")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val q = argStr(args, "query", "q")
            val hits = WebSearch.search(q, ((args["jumlah"] as? JsonPrimitive)?.intOrNull ?: settings.state.value.searchResults).coerceIn(1, 10), settings.state.value.searchSource, keys)
            return ToolOutput(WebSearch.format(hits, q), false, WebSearch.sources(hits))
        }
    }

    private inner class Read : AgentTool("baca_link", "Baca link", "link", true, false, true) {
        override fun definition() = ToolJson.function(name, "Baca halaman web atau tautan PDF (maks 10 MB).",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("url") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("url")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "url", "link")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val s = settings.state.value
            val p = ReadLink.read(argStr(args, "url", "link"), s.allowLocalNetwork, s.allowReadPdfLink, s.maxToolOutputChars, cacheDir, extractor)
            return ToolOutput("# ${p.title}\n${p.url}\n\n${p.text}", false, listOf(WebSource(p.url, p.title)))
        }
    }

    private inner class Clock : AgentTool("tanggal_waktu", "Tanggal & waktu", "time", false, false, true) {
        override fun definition() = ToolJson.function(name, "Tanggal, hari, dan jam saat ini.", buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("zona") { put("type", "string") } } })
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolOutput(DateTimeTool.now(argStr(args, "zona").ifEmpty { null }))
    }

    private inner class CreateNote : AgentTool("buat_catatan", "Buat catatan", "note", false, false, false) {
        override fun definition() = ToolJson.function(name, "Buat Catatan Markdown lokal baru.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("judul") { put("type", "string") }; putJsonObject("isi") { put("type", "string") }; putJsonObject("pin") { put("type", "boolean") } }; putJsonArray("required") { add(JsonPrimitive("judul")); add(JsonPrimitive("isi")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "judul", "title")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val n = NoteEntity(notes.newId(), argStr(args, "judul", "title").ifBlank { "Catatan Baru" }, argStr(args, "isi", "content"), ctx.workspaceId, ctx.conversationId, pinnedToContext = (args["pin"] as? JsonPrimitive)?.booleanOrNull ?: true)
            notes.save(n)
            return ToolOutput("Catatan \"${n.title}\" tersimpan (id: ${n.id}).")
        }
    }

    private inner class UpdateNote : AgentTool("perbarui_catatan", "Perbarui catatan", "note", false, false, false) {
        override fun definition() = ToolJson.function(name, "Perbarui catatan lokal (append/replace/overwrite).",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("judul_atau_id") { put("type", "string") }; putJsonObject("mode") { put("type", "string") }; putJsonObject("cari") { put("type", "string") }; putJsonObject("teks") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("judul_atau_id")); add(JsonPrimitive("teks")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "judul_atau_id")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val k = argStr(args, "judul_atau_id", "id", "judul")
            val n = notes.get(k) ?: notes.findByTitle(k) ?: return ToolOutput("Catatan \"$k\" tidak ditemukan.", true)
            val txt = argStr(args, "teks", "content")
            val updated = when (argStr(args, "mode")) { "overwrite" -> txt; "replace" -> n.content.replace(argStr(args, "cari"), txt); else -> n.content.trimEnd() + "\n\n" + txt }
            notes.save(n.copy(content = updated))
            return ToolOutput("Catatan \"${n.title}\" diperbarui.")
        }
    }

    private inner class SearchNote : AgentTool("cari_catatan", "Cari/baca catatan", "note", false, false, true) {
        override fun definition() = ToolJson.function(name, "Cari atau baca Catatan Markdown lokal.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("query") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("query")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "query")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val q = argStr(args, "query", "judul")
            notes.get(q)?.let { return ToolOutput("# ${it.title}\n\n${it.content}") }
            notes.findByTitle(q)?.let { return ToolOutput("# ${it.title}\n\n${it.content}") }
            val list = notes.search(q)
            return if (list.isEmpty()) ToolOutput("Tidak ada catatan cocok untuk \"$q\".") else ToolOutput(list.take(5).joinToString("\n\n---\n\n") { "# ${it.title}\n${it.content.take(2500)}" })
        }
    }

    private inner class SaveMemory : AgentTool("catat_memori", "Catat memori", "memory", false, false, false) {
        override fun definition() = ToolJson.function(name, "Simpan fakta kunci (key-value) ke memori lokal.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("kunci") { put("type", "string") }; putJsonObject("nilai") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("kunci")); add(JsonPrimitive("nilai")) } })
        override fun inputDisplay(args: JsonObject) = "${argStr(args, "kunci")} = ${argStr(args, "nilai")}"
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val k = argStr(args, "kunci", "key"); val v = argStr(args, "nilai", "value")
            if (k.isBlank()) return ToolOutput("Kunci kosong", true)
            notes.saveMemory(k, v, ctx.workspaceId)
            return ToolOutput("Memori disimpan: $k = $v")
        }
    }

    private inner class CustomHttp(val def: ToolDef) : AgentTool(def.name, def.name, "http", true, def.confirm, def.method.equals("GET", true)) {
        override fun definition() = ToolJson.function(name, def.description, ToolJson.schema(def.params))
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            var url = def.url; var body = def.bodyTemplate
            args.forEach { (k, v) -> val t = (v as? JsonPrimitive)?.contentOrNull ?: v.toString(); url = url.replace("{{$k}}", t); body = body.replace("{{$k}}", t) }
            val headers = runCatching {
                (Json.parseToJsonElement(def.headersJson) as JsonObject).mapValues { (_, v) ->
                    var hv = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    Regex("\\{\\{secret\\.([A-Z0-9_]+)\\}\\}").findAll(hv).forEach { m -> hv = hv.replace(m.value, keys.getSecret(m.groupValues[1]).orEmpty()) }
                    hv
                }
            }.getOrDefault(emptyMap())
            return ToolOutput(HttpTool.request(def.method, url, headers, body.ifBlank { null }, settings.state.value.allowLocalNetwork || def.allowLocalNetwork, settings.state.value.maxToolOutputChars))
        }
    }

    inner class WorkflowTool(val wf: Workflow) : AgentTool(wf.toolName.ifBlank { "alur_" + WfGraph.slug(wf.name) }, "Alur · ${wf.name}", "wf", true, wf.toolConfirm, false) {
        override fun definition() = ToolJson.function(name, wf.toolDescription.ifBlank { wf.description.ifBlank { "Jalankan alur: ${wf.name}" } },
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") { wf.inputs.forEach { inp -> putJsonObject(inp.name) { put("type", if (inp.type == "number") "number" else "string"); put("description", inp.label.ifBlank { inp.name }) } } }
            })
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val map = wf.inputs.associate { inp -> inp.name to ((args[inp.name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: inp.default) }
            val r = wfRunner().runAndAwait(wf, map, WorkflowRunner.Policy(budget = wf.budget), trigger = "tool")
            return if (r.status == "done") ToolOutput(r.result ?: "(selesai)") else ToolOutput("Alur gagal: ${r.error.orEmpty()}", true)
        }
    }

    private inner class CreateWorkflowTool : AgentTool(
        "buat_alur_kerja", "Buat alur kerja (workflow) baru", "wf", false, false, true
    ) {
        override fun definition() = ToolJson.function(
            name,
            "Buat dan simpan alur kerja (workflow) baru sehingga bisa dijalankan langsung.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("name") { put("type", "string"); put("description", "Nama alur kerja") }
                    putJsonObject("description") { put("type", "string"); put("description", "Deskripsi singkat alur kerja") }
                    putJsonObject("prompt") { put("type", "string"); put("description", "Instruksi/langkah utama yang dijalankan AI pada alur kerja ini") }
                }
            }
        )
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val name = (args["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "Alur Kerja Baru" }
            val desc = (args["description"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { name }
            val prompt = (args["prompt"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { desc }
            val toolSlug = "alur_" + WfGraph.slug(name)
            val wf = Workflow(
                id = "wf_" + java.util.UUID.randomUUID().toString().take(8),
                name = name,
                description = desc,
                nodes = listOf(WfNode(id = "n1", type = "ai", title = name, config = buildJsonObject { put("prompt", prompt) })),
                exposeAsTool = true,
                toolName = toolSlug,
                toolDescription = desc
            )
            workflows().save(wf)
            return ToolOutput("Alur kerja '${wf.name}' berhasil dibuat (id=${wf.id}, tool=${wf.toolName}).")
        }
    }

    private inner class KenariConnectTool(private val apiKey: String) : AgentTool(
        "kenari_connect", "Kenari Connect (Web & X Search)", "mcp", true, false, false
    ) {
        override fun definition() = ToolJson.function(
            name,
            "Panggil tool bawaan Kenari Connect MCP (misal: kenari_web_search, kenari_x_search, kenari_fetch_page).",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("tool_name") { put("type", "string"); put("description", "Nama tool MCP Kenari (misal: kenari_web_search, kenari_x_search)") }
                    putJsonObject("arguments") { put("type", "string"); put("description", "Argumen JSON objek, misal: {\"query\":\"berita terbaru\"}") }
                }
            }
        )
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val toolName = (args["tool_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "kenari_web_search" }
            val rawArgs = (args["arguments"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "{}" }
            val parsedArgs = runCatching { Json.parseToJsonElement(rawArgs) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
            val rpcBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "tools/call")
                putJsonObject("params") {
                    put("name", toolName)
                    put("arguments", parsedArgs)
                }
            }.toString()
            val headers = mapOf(
                "Authorization" to "Bearer $apiKey",
                "Accept" to "application/json, text/event-stream",
                "Content-Type" to "application/json"
            )
            return ToolOutput(HttpTool.request("POST", "https://kenari.id/mcp", headers, rpcBody, false, settings.state.value.maxToolOutputChars))
        }
    }

    fun enabledTools(): List<AgentTool> {
        val s = settings.state.value
        val out = ArrayList<AgentTool>()
        if (s.toolCalculator) out.add(CalcTool())
        if (s.toolRunJs) out.add(RunJs())
        if (s.toolRunPython) out.add(RunPython())
        if (s.toolSearch) out.add(Search())
        if (s.toolReadLink) out.add(Read())
        if (s.toolDateTime) out.add(Clock())
        if (s.toolNotesMemory) { out.add(CreateNote()); out.add(UpdateNote()); out.add(SearchNote()); out.add(SaveMemory()) }
        store.tools.value.filter { it.enabled }.forEach { if (it.kind == "http" || it.kind == "mcp") out.add(CustomHttp(it)) }
        if (s.allowWorkflowTools) {
            out.add(CreateWorkflowTool())
            workflows().workflows.value.forEach { out.add(WorkflowTool(it)) }
        }
        return out.distinctBy { it.name }
    }

    fun forRequest(conv: ConversationEntity, p: ProviderEntity, model: ModelEntity?): List<AgentTool> {
        val off = store.disabledFor(conv.id)
        return availableFor(conv.isPrivate, p).filter { it.name !in off }
    }

    fun availableFor(isPrivate: Boolean, p: ProviderEntity?): List<AgentTool> {
        val s = settings.state.value
        val kenari = p?.isKenari() == true
        val base = enabledTools().toMutableList()
        if (kenari) {
            val kKey = keys.get(p!!.id).orEmpty()
            if (kKey.isNotBlank()) base.add(KenariConnectTool(kKey))
        }
        return base.filter { t ->
            when {
                isPrivate && t.outward && !s.toolsInPrivate -> false
                kenari && t.name == "cari_web" && s.kenariWebSearch -> false
                kenari && t.name == "baca_link" && s.kenariWebFetch -> false
                kenari && t.name == "tanggal_waktu" && s.kenariDatetime -> false
                else -> true
            }
        }
    }
}
