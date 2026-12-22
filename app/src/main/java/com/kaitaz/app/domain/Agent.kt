package com.kaitaz.app.domain

import com.kaitaz.app.data.remote.ChatEvent
import kotlinx.serialization.json.*

data class ToolCall(val id: String, val name: String, val arguments: String)

class ToolCallAccumulator {
    private class Part(var id: String? = null, var name: String = "", val args: StringBuilder = StringBuilder())
    private val parts = sortedMapOf<Int, Part>()
    fun add(d: ChatEvent.ToolCallDelta) {
        val p = parts.getOrPut(d.index) { Part() }
        if (!d.id.isNullOrEmpty()) p.id = d.id
        if (!d.name.isNullOrEmpty()) p.name = if (p.name.isEmpty() || d.name.startsWith(p.name)) d.name else p.name + d.name
        if (!d.arguments.isNullOrEmpty()) p.args.append(d.arguments)
    }
    fun isEmpty() = parts.isEmpty()
    fun result(): List<ToolCall> = parts.entries.filter { it.value.name.isNotBlank() }.map { (i, p) -> ToolCall(p.id ?: "call_$i", p.name, p.args.toString().ifBlank { "{}" }) }
}

data class ToolStep(
    val name: String, val code: String, val output: String = "", val error: Boolean = false,
    val ms: Long = 0, val running: Boolean = false, val kind: String = "code", val title: String = "", val images: List<String> = emptyList()
)

data class ArtifactItem(val id: String, val kind: String, val title: String, val uriOrContent: String, val createdAt: Long = System.currentTimeMillis())

object ArtifactJson {
    fun encode(items: List<ArtifactItem>): String? = if (items.isEmpty()) null else buildJsonArray {
        items.forEach { a -> add(buildJsonObject { put("id", a.id); put("kind", a.kind); put("title", a.title); put("uriOrContent", a.uriOrContent); put("createdAt", a.createdAt) }) }
    }.toString()
    fun decode(raw: String?): List<ArtifactItem> = if (raw.isNullOrBlank()) emptyList() else runCatching {
        (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            ArtifactItem((o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (o["kind"] as? JsonPrimitive)?.contentOrNull ?: "note",
                (o["title"] as? JsonPrimitive)?.contentOrNull ?: "Hasil", (o["uriOrContent"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L)
        }
    }.getOrDefault(emptyList())
}

object ToolTrace {
    fun encode(steps: List<ToolStep>): String? = if (steps.isEmpty()) null else buildJsonArray {
        steps.forEach { s ->
            add(buildJsonObject {
                put("name", s.name); put("code", s.code); put("output", s.output); put("error", s.error); put("ms", s.ms); put("kind", s.kind); put("title", s.title)
                if (s.images.isNotEmpty()) put("images", buildJsonArray { s.images.forEach { add(JsonPrimitive(it)) } })
            })
        }
    }.toString()
    fun decode(json: String?): List<ToolStep> = if (json.isNullOrBlank()) emptyList() else runCatching {
        (Json.parseToJsonElement(json) as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            ToolStep((o["name"] as? JsonPrimitive)?.contentOrNull ?: "alat", (o["code"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (o["output"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["error"] as? JsonPrimitive)?.booleanOrNull ?: false,
                (o["ms"] as? JsonPrimitive)?.longOrNull ?: 0, kind = (o["kind"] as? JsonPrimitive)?.contentOrNull ?: "code",
                title = (o["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                images = (o["images"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        }
    }.getOrDefault(emptyList())
}

object AgentPrompts {
    const val CALCULATOR = "kalkulator"
    const val RUN_JS = "run_javascript"
    const val RUN_PY = "run_python"
    fun guide(hasCalc: Boolean, hasJs: Boolean, hasPy: Boolean, hasNotes: Boolean): String = buildString {
        append("Kamu asisten AI di KAI Taz (ruang kerja AI lokal di Android). Jawab jelas, hangat, dan rapi.\n")
        append("Visual yang didukung aplikasi: ```svg (vektor native instan), ```chart (JSON grafik), ```mermaid (diagram alur), ```html (pratinjau offline).\n")
        if (hasCalc || hasJs || hasPy) {
            append("HITUNG & KODE: Jangan hitung manual di pikiran. ")
            if (hasCalc) append("Pakai kalkulator untuk hitung angka/persen/bunga (<5ms). ")
            if (hasJs) append("Pakai run_javascript untuk olah JSON/CSV/ATTACHMENTS. ")
            if (hasPy) append("Pakai run_python untuk skrip Python ringan. Catatan: jika Python Engine penuh (com.kaitaz.pyengine) tidak terpasang, mode yang aktif hanya Python BASIC (library berat seperti numpy/pandas/matplotlib tidak tersedia — gunakan ```svg, ```chart, atau ```html untuk grafik).")
        }
        if (hasNotes) append("\nCATATAN & MEMORI: Pakai buat_catatan/perbarui_catatan untuk dokumen panjang dan catat_memori untuk keputusan kunci.")
    }
    const val LIMIT_NOTE = "Batas langkah alat tercapai. Jangan panggil alat lagi; jawab sekarang dengan hasil yang ada."
}

object JsWrapper {
    fun wrap(code: String, attachments: Map<String, String>): String {
        val src = JsonPrimitive(code).toString()
        val att = buildJsonObject { attachments.forEach { (k, v) -> put(k, v) } }.toString()
        return """(function(){var out=[];function fmt(v){if(typeof v==='string')return v;if(typeof v==='undefined')return 'undefined';try{return JSON.stringify(v,null,2)}catch(e){return String(v)}}function log(){out.push(Array.prototype.map.call(arguments,fmt).join(' '))}globalThis.console={log:log,info:log,warn:log,error:log};globalThis.ATTACHMENTS=$att;var value,error=null;try{value=(0,eval)($src)}catch(e){error=String(e)}return JSON.stringify({out:out.join('\n'),value:(typeof value==='undefined'||error)?null:fmt(value),error:error})})()"""
    }
    fun format(raw: String?, maxOutput: Int = 16_000): Pair<String, Boolean> {
        val o = runCatching { Json.parseToJsonElement(raw ?: "") as JsonObject }.getOrNull() ?: return (raw ?: "").take(maxOutput) to false
        val out = (o["out"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val value = (o["value"] as? JsonPrimitive)?.contentOrNull
        val error = (o["error"] as? JsonPrimitive)?.contentOrNull
        val text = buildString {
            if (out.isNotEmpty()) append(out)
            if (value != null && value != "undefined") { if (isNotEmpty()) append('\n'); append("⇒ ").append(value) }
            if (error != null) { if (isNotEmpty()) append('\n'); append("Error: ").append(error) }
            if (isEmpty()) append("(tanpa keluaran)")
        }
        return (if (text.length > maxOutput) text.take(maxOutput) + "\n…(dipotong)" else text) to (error != null)
    }
    fun codeFrom(arguments: String): String {
        val o = runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull()
        return (o?.get("code") as? JsonPrimitive)?.contentOrNull ?: (o?.get("script") as? JsonPrimitive)?.contentOrNull ?: if (o == null) arguments else ""
    }
}
