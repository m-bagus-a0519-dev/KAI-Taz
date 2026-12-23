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
data class ToolOutput(val text: String, val error: Boolean = false, val sources: List<WebSource> = emptyList(), val images: List<String> = emptyList(), val costRp: Long = 0L)

abstract class AgentTool(val name: String, val title: String, val kind: String, val outward: Boolean, val confirm: Boolean, val readOnly: Boolean = true, val timeoutMs: Long = 60_000L) {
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
    private val cacheDir: File, private val filesDir: File, private val settings: SettingsStore, val store: ToolStore,
    private val keys: ApiKeyStore, private val extractor: FileExtractor, private val notes: NoteRepository,
    private val sandbox: () -> JsSandbox, private val python: () -> PythonSandbox,
    private val workflows: () -> WorkflowStore, private val wfRunner: () -> WorkflowRunner,
    private val jsTools: () -> JsToolRunner, private val providers: ProviderRepository, private val models: ModelRepository,
    private val engine: () -> com.kaitaz.app.engine.ChatEngine
) {
    private val mcpClients = java.util.concurrent.ConcurrentHashMap<String, McpClient>()
    fun mcpClient(d: ToolDef): McpClient {
        val token = d.tokenSecret.takeIf { it.isNotBlank() }?.let { keys.getSecret(it) }
        val local = settings.state.value.allowLocalNetwork || d.allowLocalNetwork
        return mcpClients.getOrPut("${d.url}|${token.hashCode()}|$local") { McpClient(d.url, token, local) }
    }
    /** Model gambar milik penyedia aktif; diperbarui AppContainer saat penyedia/daftar model berubah. */
    val imageModel = kotlinx.coroutines.flow.MutableStateFlow<Pair<ProviderEntity, ModelEntity>?>(null)
    /** Sambungkan ke server MCP dan ambil daftar alatnya; pilihan nyala/mati yang lama dipertahankan. */
    suspend fun syncMcp(d: ToolDef): ToolDef {
        val off = d.mcpTools.filter { !it.enabled }.map { it.name }.toSet()
        return d.copy(mcpTools = mcpClient(d).listTools().map { it.copy(enabled = it.name !in off) })
    }

    private inner class CalcTool : AgentTool(AgentPrompts.CALCULATOR, "Kalkulator", "calc", false, false, true) {
        override fun definition() = ToolJson.function(name, "Hitung satu ekspresi matematika secara presisi. Tulis angka polos tanpa pemisah ribuan, titik untuk desimal. Operator + - * / ^ %, fungsi round, sqrt, sum, avg, min, max, compound(pokok, bunga, periode), tax(harga, persen), discount(harga, persen), cicilan(pokok, bunga_persen_per_tahun, bulan).",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("expression") { put("type", "string"); put("description", "Contoh: round(cicilan(250000000, 7, 60))") } }; putJsonArray("required") { add(JsonPrimitive("expression")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "expression", "expr").ifEmpty { prettyArgs(args) }
        override suspend fun run(args: JsonObject, ctx: ToolContext) = CalculatorEngine.evaluate(argStr(args, "expression", "expr")).let { ToolOutput(it.value, it.error) }
    }

    private inner class RunJs : AgentTool(AgentPrompts.RUN_JS, "Jalankan JavaScript", "code", settings.state.value.allowCodeInternet, settings.state.value.allowCodeInternet, !settings.state.value.allowCodeInternet) {
        override fun definition() = ToolJson.function(name, "Jalankan kode JavaScript (ES2020) di sandbox dan dapatkan keluarannya. Pakai untuk menjalankan/menguji kode, hitungan bertahap, statistik, dan mengolah data. Isi file terlampir ada di ATTACHMENTS[\"nama file\"]. Tersedia Decimal. Tidak ada DOM, require, fetch, atau setTimeout." + if (settings.state.value.allowCodeInternet) " Tersedia httpGet(url) yang mengembalikan teks." else "",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("code") { put("type", "string"); put("description", "Kode lengkap. Cetak hasil dengan console.log; nilai ekspresi terakhir ikut dikembalikan.") } }; putJsonArray("required") { add(JsonPrimitive("code")) } })
        override fun inputDisplay(args: JsonObject) = JsWrapper.codeFrom(args.toString())
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            if (JsWrapper.codeFrom(args.toString()).isBlank()) return ToolOutput("Error: isian \"code\" kosong. Kirim kode lengkapnya.", true)
            val s = settings.state.value
            val r = sandbox().run(JsWrapper.codeFrom(args.toString()), ctx.attachments, 15_000, s.maxToolOutputChars, s.allowCodeInternet, s.allowLocalNetwork)
            return ToolOutput(r.output, r.error)
        }
    }

    private inner class RunPython : AgentTool(AgentPrompts.RUN_PY, "Jalankan Python", "python", false, false, true, 45_000L) {
        override fun definition() = ToolJson.function(name, "Jalankan skrip Python (CPython penuh, tersedia NumPy, Pandas, Matplotlib, SymPy). Cetak hasil dengan print.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("code") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("code")) } })
        override fun inputDisplay(args: JsonObject) = JsWrapper.codeFrom(args.toString())
        override suspend fun run(args: JsonObject, ctx: ToolContext) = python().run(JsWrapper.codeFrom(args.toString()), ctx.attachments, settings.state.value.maxToolOutputChars).let { ToolOutput(it.output, it.error, images = it.images) }
    }

    private inner class Search : AgentTool("cari_web", "Cari web", "search", true, false, true) {
        override fun definition() = ToolJson.function(name, "Cari di internet. Pakai untuk berita, harga, jadwal, versi, atau fakta yang bisa berubah.",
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
        override fun definition() = ToolJson.function(name, "Simpan catatan Markdown baru. pin=true hanya bila pengguna ingin isinya selalu dibaca di chat berikutnya.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("judul") { put("type", "string") }; putJsonObject("isi") { put("type", "string") }; putJsonObject("pin") { put("type", "boolean") } }; putJsonArray("required") { add(JsonPrimitive("judul")); add(JsonPrimitive("isi")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "judul", "title")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val n = NoteEntity(notes.newId(), argStr(args, "judul", "title").ifBlank { "Catatan Baru" }, argStr(args, "isi", "content"), ctx.workspaceId, ctx.conversationId, pinnedToContext = (args["pin"] as? JsonPrimitive)?.booleanOrNull ?: false)
            notes.save(n, "ai")
            return ToolOutput("Catatan \"${n.title}\" tersimpan (id: ${n.id}).")
        }
    }

    private inner class UpdateNote : AgentTool("perbarui_catatan", "Perbarui catatan", "note", false, false, false) {
        override fun definition() = ToolJson.function(name, "Ubah catatan. mode: append (tambah di akhir, bawaan), replace (ganti teks `cari` dengan `teks`), overwrite (ganti seluruh isi).",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("judul_atau_id") { put("type", "string") }; putJsonObject("mode") { put("type", "string") }; putJsonObject("cari") { put("type", "string") }; putJsonObject("teks") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("judul_atau_id")); add(JsonPrimitive("teks")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "judul_atau_id")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val k = argStr(args, "judul_atau_id", "id", "judul")
            val n = notes.get(k) ?: notes.findByTitle(k) ?: return ToolOutput("Catatan \"$k\" tidak ditemukan.", true)
            val txt = argStr(args, "teks", "content")
            val find = argStr(args, "cari"); val mode = argStr(args, "mode")
            if (mode == "replace" && (find.isEmpty() || find !in n.content)) return ToolOutput("Teks yang dicari tidak ada di catatan \"${n.title}\". Baca dulu isinya dengan cari_catatan.", true)
            val updated = when (mode) { "overwrite" -> txt; "replace" -> n.content.replace(find, txt); else -> n.content.trimEnd() + "\n\n" + txt }
            notes.save(n.copy(content = updated), "ai")
            return ToolOutput("Catatan \"${n.title}\" diperbarui (id: ${n.id}).")
        }
    }

    private inner class SearchNote : AgentTool("cari_catatan", "Cari/baca catatan", "note", false, false, true) {
        override fun definition() = ToolJson.function(name, "Cari di catatan dan memori pengguna dengan kata kunci (urutan bebas), atau baca satu catatan lengkap dengan mengisi id atau judul persisnya.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("query") { put("type", "string") } }; putJsonArray("required") { add(JsonPrimitive("query")) } })
        override fun inputDisplay(args: JsonObject) = argStr(args, "query")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val q = argStr(args, "query", "judul")
            notes.get(q)?.let { return ToolOutput("# ${it.title}\n\n${it.content}") }
            notes.findByTitle(q)?.let { return ToolOutput("# ${it.title}\n\n${it.content}") }
            val list = notes.searchRanked(q, 8)
            val mem = notes.memoriesFor(ctx.workspaceId).let { all -> LocalSearch.rank(q, all.mapIndexed { i, m -> LocalSearch.Doc("$i", m.key.replace('_', ' '), m.value) }, 5).map { all[it.id.toInt()] } }
            if (list.isEmpty() && mem.isEmpty()) return ToolOutput("Tidak ada catatan atau memori yang cocok untuk \"$q\". Coba kata kunci lain.")
            // Satu hasil yang jelas langsung dibuka; selebihnya cuplikan dulu supaya hemat token.
            if (list.size == 1 && mem.isEmpty()) return ToolOutput("# ${list[0].title} (id: ${list[0].id})\n\n${list[0].content.take(12_000)}")
            return ToolOutput(buildString {
                if (mem.isNotEmpty()) append("MEMORI\n" + mem.joinToString("\n") { "- ${it.key}: ${it.value}" } + "\n\n")
                if (list.isNotEmpty()) append("CATATAN (cuplikan; baca lengkapnya dengan cari_catatan memakai id)\n" + list.joinToString("\n") { "- ${it.title} (id: ${it.id}): ${LocalSearch.snippet(it.content, q, 260)}" })
            })
        }
    }

    private inner class SaveMemory : AgentTool("catat_memori", "Catat memori", "memory", false, false, false) {
        override fun definition() = ToolJson.function(name, "Simpan satu fakta tetap ke memori. Pakai kunci yang sama untuk memperbarui fakta lama; nilai lamanya otomatis digantikan. Di dalam ruang kerja, memori hanya berlaku untuk proyek itu.",
            buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("kunci") { put("type", "string") }; putJsonObject("nilai") { put("type", "string") }; putJsonObject("inti") { put("type", "boolean"); put("description", "true hanya untuk fakta yang perlu di SEMUA chat (nama, gaya jawaban)") } }; putJsonArray("required") { add(JsonPrimitive("kunci")); add(JsonPrimitive("nilai")) } })
        override fun inputDisplay(args: JsonObject) = "${argStr(args, "kunci")} = ${argStr(args, "nilai")}"
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val k = argStr(args, "kunci", "key"); val v = argStr(args, "nilai", "value")
            if (k.isBlank()) return ToolOutput("Kunci kosong", true)
            val old = notes.saveMemory(k, v, ctx.workspaceId, (args["inti"] as? JsonPrimitive)?.booleanOrNull)
            return ToolOutput(if (old == null) "Memori disimpan: $k = $v" else "Memori diperbarui: ${old.key} = $v (sebelumnya: ${old.value})")
        }
    }

    private inner class CustomHttp(val def: ToolDef) : AgentTool(def.name, def.name, "http", true, def.confirm, def.method.equals("GET", true)) {
        override fun definition() = ToolJson.function(name, def.description, ToolJson.schema(def.params))
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val vals = args.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }
            val url = HttpTool.fillUrl(def.url, vals); val body = HttpTool.fillBody(def.bodyTemplate, args)
            val headers = runCatching {
                (Json.parseToJsonElement(def.headersJson) as JsonObject).mapValues { (_, v) ->
                    var hv = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    Regex("\\{\\{secret\\.([A-Z0-9_]+)\\}\\}").findAll(hv).forEach { m -> hv = hv.replace(m.value, keys.getSecret(m.groupValues[1]).orEmpty()) }
                    vals.forEach { (k, x) -> hv = hv.replace("{{$k}}", x.replace(Regex("[\\r\\n]"), " ")) }
                    hv
                }
            }.getOrDefault(emptyMap())
            val raw = HttpTool.request(def.method, url, headers, body.ifBlank { null }, settings.state.value.allowLocalNetwork || def.allowLocalNetwork, 400_000)
            val err = raw.startsWith("HTTP ")
            return ToolOutput(if (def.resultPath.isBlank() || err) raw else HttpTool.pick(raw, def.resultPath).ifBlank { "(jalur \"${def.resultPath}\" tidak ada di respons)" }, err)
        }
    }

    private inner class CustomJs(val def: ToolDef) : AgentTool(def.name, def.name, "js", def.domains.isNotEmpty(), def.confirm, def.domains.isEmpty()) {
        override fun definition() = ToolJson.function(name, def.description, ToolJson.schema(def.params))
        override suspend fun run(args: JsonObject, ctx: ToolContext) = testJs(def, args)
    }
    suspend fun testJs(def: ToolDef, args: JsonObject): ToolOutput =
        jsTools().run(def, args, settings.state.value.allowLocalNetwork || def.allowLocalNetwork).let { ToolOutput(it.output, it.error) }
    suspend fun testHttp(def: ToolDef, args: JsonObject): ToolOutput = CustomHttp(def).run(args, ToolContext(emptyMap()))

    private inner class McpTool(val server: ToolDef, val info: McpToolInfo) :
        AgentTool(ToolNames.mcp(server.name, info.name), "${server.name} · ${info.name}", "mcp", true, server.confirm, false, 120_000L) {
        override fun definition() = ToolJson.function(name, "[${server.name}] " + info.description.ifBlank { info.name }, McpClient.schemaElement(info.inputSchema))
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val (text, err, imgs) = mcpClient(server).callTool(info.name, args, info.inputSchema)
            val saved = imgs.mapNotNull { (_, b64) ->
                runCatching { File(notesImagesDir(), "mcp_${java.util.UUID.randomUUID().toString().take(8)}.png").apply { writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)) }.absolutePath }.getOrNull()
            }
            return ToolOutput(text, err, images = saved)
        }
    }
    private fun notesImagesDir() = File(filesDir, "generated").apply { mkdirs() }

    /** Text-to-image di tengah chat, memakai model gambar milik penyedia aktif. */
    private inner class MakeImage(val p: ProviderEntity, val m: ModelEntity) : AgentTool(AgentPrompts.IMAGE, "Buat gambar", "image", true, true, false, 240_000L) {
        override fun definition() = ToolJson.function(name, "Buat gambar dari teks, atau edit gambar terakhir di chat ini (edit_gambar_terakhir=true). Hasilnya otomatis ditampilkan ke pengguna.", buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("prompt") { put("type", "string"); put("description", "Deskripsi gambar yang rinci: subjek, gaya, cahaya, komposisi") }
                putJsonObject("rasio") { put("type", "string"); putJsonArray("enum") { listOf("1:1", "16:9", "9:16").forEach { add(JsonPrimitive(it)) } } }
                putJsonObject("edit_gambar_terakhir") { put("type", "boolean"); put("description", "true bila pengguna minta mengubah gambar yang sudah ada; prompt berisi perubahannya saja") }
            }
            putJsonArray("required") { add(JsonPrimitive("prompt")) }
        })
        override fun inputDisplay(args: JsonObject) = argStr(args, "prompt") + "\nModel: ${m.id}" + (if (m.pricePerUnit > 0) " · ±${Cost.formatCurrency(m.pricePerUnit, m.currency)}" else "")
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val prompt = argStr(args, "prompt"); if (prompt.isBlank()) return ToolOutput("Error: prompt kosong", true)
            val key = providers.keyFor(p) ?: return ToolOutput("API key belum diisi", true)
            val size = when (argStr(args, "rasio")) { "16:9" -> "1792x1024"; "9:16" -> "1024x1792"; else -> "1024x1024" }
            val edit = (args["edit_gambar_terakhir"] as? JsonPrimitive)?.booleanOrNull == true
            val ref = if (edit) ctx.conversationId?.let { engine().lastImage(it) } ?: return ToolOutput("Belum ada gambar di chat ini untuk diedit.", true) else null
            val (path, res) = engine().createImage(p, key, m.id, prompt, if (ref != null) engine().sizeOf(ref) else size, ref)
            val rp = engine().logMedia(ctx.conversationId?.let { engine().conversation(it) }, p, m.id, m, "image", res.usage)
            return ToolOutput("Gambar berhasil ${if (ref != null) "diedit" else "dibuat"} dan sudah tampil ke pengguna.", images = listOf(path), costRp = rp)
        }
    }

    inner class WorkflowTool(val wf: Workflow) : AgentTool(ToolNames.sanitize(wf.toolName.ifBlank { "alur_" + WfGraph.slug(wf.name) }), "Alur · ${wf.name}", "wf", true, wf.toolConfirm, false, 15 * 60_000L) {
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

    private inner class CreateWorkflowTool : AgentTool("buat_alur_kerja", "Buat alur kerja", "wf", false, false, false, 180_000L) {
        override fun definition() = ToolJson.function(name, "Rancang dan simpan alur kerja (workflow) baru berisi beberapa langkah. Pakai saat pengguna minta dibuatkan otomatisasi atau alur yang bisa dijalankan berulang.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") { putJsonObject("permintaan") { put("type", "string"); put("description", "Penjelasan lengkap: tujuan, sumber data, langkah, dan bentuk hasil yang diinginkan") } }
                put("required", buildJsonArray { add(JsonPrimitive("permintaan")) })
            })
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput {
            val req = (args["permintaan"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { return ToolOutput("Isi permintaan alurnya.", true) }
            val tools = enabledTools().map { it.name }.toSet()
            val draft = engine().draftWorkflowChecked(req, tools)
            workflows().save(draft.first)
            val note = if (draft.second.isEmpty()) "" else " Perlu dilengkapi pengguna di editor: ${draft.second.joinToString("; ")}."
            return ToolOutput("Alur kerja '${draft.first.name}' tersimpan (${draft.first.nodes.size} langkah: ${draft.first.nodes.joinToString(" → ") { it.title.ifBlank { it.id } }}). Bisa dijalankan dari menu Alur Kerja.$note")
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
            val (text, err, _) = mcpClients.getOrPut("kenari|${apiKey.hashCode()}") { McpClient("https://kenari.id/mcp", apiKey) }.callTool(toolName, parsedArgs, "{}")
            return ToolOutput(text, err)
        }
    }

    fun enabledTools(): List<AgentTool> {
        val s = settings.state.value
        val out = ArrayList<AgentTool>()
        if (s.toolCalculator) out.add(CalcTool())
        if (s.toolRunJs) out.add(RunJs())
        if (s.toolRunPython && python().available) out.add(RunPython())
        if (s.toolSearch) out.add(Search())
        if (s.toolReadLink) out.add(Read())
        if (s.toolDateTime) out.add(Clock())
        if (s.toolNotesMemory) { out.add(CreateNote()); out.add(UpdateNote()); out.add(SearchNote()); out.add(SaveMemory()) }
        if (s.toolImageGen) imageModel.value?.let { (p, m) -> out.add(MakeImage(p, m)) }
        store.tools.value.filter { it.enabled }.forEach { d ->
            when (d.kind) {
                "js" -> out.add(CustomJs(d))
                // Entri lama berjenis "mcp" tanpa daftar alat = permintaan HTTP biasa.
                "mcp" -> if (d.mcpTools.isEmpty()) { if (d.params.isNotEmpty() || d.bodyTemplate.isNotBlank()) out.add(CustomHttp(d)) } else d.mcpTools.filter { it.enabled }.forEach { out.add(McpTool(d, it)) }
                else -> out.add(CustomHttp(d))
            }
        }
        if (s.allowWorkflowTools) {
            out.add(CreateWorkflowTool())
            workflows().workflows.value.filter { it.exposeAsTool }.forEach { out.add(WorkflowTool(it)) }
        }
        return out.distinctBy { it.name }
    }

    fun forRequest(conv: ConversationEntity, p: ProviderEntity, model: ModelEntity?): List<AgentTool> {
        if (model?.tools == false) return emptyList()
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
