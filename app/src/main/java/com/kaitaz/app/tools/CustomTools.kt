package com.kaitaz.app.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.util.UUID

data class ToolParam(val name: String, val type: String = "string", val required: Boolean = true, val description: String = "")
data class ToolDef(
    val id: String, val name: String, val description: String, val kind: String,
    val enabled: Boolean = true, val confirm: Boolean = true, val allowLocalNetwork: Boolean = false,
    val url: String = "", val method: String = "GET", val headersJson: String = "{}",
    val bodyTemplate: String = "", val code: String = "", val params: List<ToolParam> = emptyList(),
    /** Alat JavaScript: domain yang boleh dihubungi app.http. "*" = semua. Kosong = tanpa internet. */
    val domains: List<String> = emptyList(),
    /** Ambil sebagian respons JSON, mis. "data.items". */
    val resultPath: String = "",
    /** Server MCP: nama rahasia berisi token Bearer + daftar alat hasil sinkron. */
    val tokenSecret: String = "", val mcpTools: List<McpToolInfo> = emptyList()
)
data class McpToolInfo(val name: String, val description: String, val inputSchema: String, val enabled: Boolean = true)

object ToolNames {
    /** Nama fungsi yang diterima API: ^[a-zA-Z0-9_-]{1,64}$ */
    fun sanitize(raw: String): String = raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").replace(Regex("_+"), "_").trim('_').ifEmpty { "alat" }.take(64)
    fun mcp(server: String, tool: String): String = sanitize(sanitize(server).lowercase().take(20) + "_" + tool)
}

object ToolJson {
    fun function(name: String, description: String, parameters: JsonElement): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") { put("name", name); put("description", description); put("parameters", parameters) }
    }
    fun schema(params: List<ToolParam>): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { params.forEach { p -> putJsonObject(p.name) { put("type", p.type); if (p.description.isNotBlank()) put("description", p.description) } } }
        val req = params.filter { it.required }
        if (req.isNotEmpty()) putJsonArray("required") { req.forEach { add(JsonPrimitive(it.name)) } }
    }
}

class ToolStore(context: Context) {
    private val prefs = context.getSharedPreferences("kaitaz_tools", Context.MODE_PRIVATE)
    private val _tools = MutableStateFlow(decode(prefs.getString("list", null).orEmpty()))
    val tools: StateFlow<List<ToolDef>> = _tools.asStateFlow()

    fun newId(): String = "tool_" + UUID.randomUUID().toString().take(8)
    fun save(def: ToolDef) { val next = _tools.value.filterNot { it.id == def.id } + def; _tools.value = next; prefs.edit().putString("list", encode(next)).apply() }
    fun delete(id: String) { val next = _tools.value.filterNot { it.id == id }; _tools.value = next; prefs.edit().putString("list", encode(next)).apply() }
    fun disabledFor(convId: String): Set<String> = prefs.getStringSet("off_$convId", emptySet()).orEmpty()
    fun setDisabledFor(convId: String, off: Set<String>) = prefs.edit().putStringSet("off_$convId", off).apply()
    fun exportJson(): String = encode(_tools.value)
    fun importJson(raw: String): Int {
        val list = decode(raw); if (list.isEmpty()) return 0
        val merged = (list + _tools.value).distinctBy { it.id }.distinctBy { it.name }; _tools.value = merged; prefs.edit().putString("list", encode(merged)).apply()
        return list.size
    }

    private fun encode(list: List<ToolDef>): String = buildJsonArray {
        list.forEach { d ->
            add(buildJsonObject {
                put("id", d.id); put("name", d.name); put("description", d.description); put("kind", d.kind)
                put("enabled", d.enabled); put("confirm", d.confirm); put("allowLocalNetwork", d.allowLocalNetwork)
                put("url", d.url); put("method", d.method); put("headersJson", d.headersJson); put("bodyTemplate", d.bodyTemplate); put("code", d.code)
                put("resultPath", d.resultPath); put("tokenSecret", d.tokenSecret)
                putJsonArray("domains") { d.domains.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("mcpTools") { d.mcpTools.forEach { m -> add(buildJsonObject { put("name", m.name); put("description", m.description); put("inputSchema", m.inputSchema); put("enabled", m.enabled) }) } }
                putJsonArray("params") { d.params.forEach { p -> add(buildJsonObject { put("name", p.name); put("type", p.type); put("required", p.required); put("description", p.description) }) } }
            })
        }
    }.toString()

    private fun decode(raw: String): List<ToolDef> = if (raw.isBlank()) emptyList() else runCatching {
        (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            fun b(k: String, def: Boolean) = (o[k] as? JsonPrimitive)?.booleanOrNull ?: def
            val params = (o["params"] as? JsonArray).orEmpty().mapNotNull { pe ->
                val po = pe as? JsonObject ?: return@mapNotNull null
                ToolParam((po["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (po["type"] as? JsonPrimitive)?.contentOrNull ?: "string", (po["required"] as? JsonPrimitive)?.booleanOrNull ?: true, (po["description"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            }
            ToolDef(s("id").ifBlank { newId() }, s("name"), s("description"), s("kind").ifBlank { "http" }, b("enabled", true), b("confirm", true), b("allowLocalNetwork", false), s("url"), s("method").ifBlank { "GET" }, s("headersJson").ifBlank { "{}" }, s("bodyTemplate"), s("code"), params,
                (o["domains"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { d -> d.isNotEmpty() } }, s("resultPath"), s("tokenSecret"),
                (o["mcpTools"] as? JsonArray).orEmpty().mapNotNull { m -> val mo = m as? JsonObject ?: return@mapNotNull null; McpToolInfo((mo["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (mo["description"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (mo["inputSchema"] as? JsonPrimitive)?.contentOrNull ?: "{}", (mo["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true) })
        }
    }.getOrDefault(emptyList())
}
