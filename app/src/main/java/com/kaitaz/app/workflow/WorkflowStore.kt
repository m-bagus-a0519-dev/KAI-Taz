package com.kaitaz.app.workflow

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.util.UUID

class WorkflowStore(context: Context) {
    private val prefs = context.getSharedPreferences("kaitaz_workflows", Context.MODE_PRIVATE)
    private val _workflows = MutableStateFlow(loadWorkflows())
    val workflows: StateFlow<List<Workflow>> = _workflows.asStateFlow()
    private val _runs = MutableStateFlow<List<WfRun>>(emptyList())
    val runs: StateFlow<List<WfRun>> = _runs.asStateFlow()

    fun newId(): String = "wf_" + UUID.randomUUID().toString().take(8)
    fun get(id: String): Workflow? = _workflows.value.firstOrNull { it.id == id }
    fun run(id: String): WfRun? = _runs.value.firstOrNull { it.id == id }

    fun save(wf: Workflow) {
        get(wf.id)?.let { prev -> pushSnapshot(wf.id, prev) }
        val next = (_workflows.value.filterNot { it.id == wf.id } + wf.copy(updatedAt = System.currentTimeMillis())).sortedByDescending { it.updatedAt }
        _workflows.value = next
        prefs.edit().putString("list", WfJson.encodeList(next, true)).apply()
    }

    fun undoSnapshot(wfId: String): Workflow? {
        val list = prefs.getString("snap_$wfId", null)?.let { WfJson.decodeList(it) { wfId } }.orEmpty()
        if (list.isEmpty()) return null
        val last = list.last()
        prefs.edit().putString("snap_$wfId", WfJson.encodeList(list.dropLast(1), true)).apply()
        val next = (_workflows.value.filterNot { it.id == wfId } + last).sortedByDescending { it.updatedAt }
        _workflows.value = next; prefs.edit().putString("list", WfJson.encodeList(next, true)).apply()
        return last
    }

    fun hasSnapshot(wfId: String): Boolean = prefs.getString("snap_$wfId", null)?.let { WfJson.decodeList(it) { wfId }.isNotEmpty() } ?: false

    private fun pushSnapshot(wfId: String, prev: Workflow) {
        val cur = prefs.getString("snap_$wfId", null)?.let { WfJson.decodeList(it) { wfId } }.orEmpty()
        prefs.edit().putString("snap_$wfId", WfJson.encodeList((cur + prev).takeLast(5), true)).apply()
    }

    fun delete(id: String) {
        val next = _workflows.value.filterNot { it.id == id }; _workflows.value = next
        prefs.edit().putString("list", WfJson.encodeList(next, true)).remove("snap_$id").apply()
    }

    fun saveRun(r: WfRun) { _runs.value = (listOf(r) + _runs.value.filterNot { it.id == r.id }).take(50) }
    fun getState(wfId: String): Map<String, String> {
        val raw = prefs.getString("state_$wfId", null) ?: return emptyMap()
        return (runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()).mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }
    }
    fun putState(wfId: String, key: String, value: String) {
        val cur = getState(wfId).toMutableMap().apply { put(key, value) }
        prefs.edit().putString("state_$wfId", buildJsonObject { cur.forEach { (k, v) -> put(k, v) } }.toString()).apply()
    }
    fun scheduledCostSince(since: Long): Long = _runs.value.filter { it.trigger == "schedule" && it.startedAt >= since }.sumOf { it.cost }
    fun export(): String = WfJson.encodeList(_workflows.value, false)
    fun import(raw: String): Int { val list = WfJson.decodeList(raw) { newId() }; list.forEach { save(it) }; return list.size }
    private fun loadWorkflows(): List<Workflow> = prefs.getString("list", null)?.takeIf { it.isNotBlank() }?.let { WfJson.decodeList(it) { newId() } } ?: WfTemplates.all.map { it.wf }
}

data class WfTemplateItem(val label: String, val note: String, val wf: Workflow)

object WfTemplates {
    val all = listOf(
        WfTemplateItem("Berita Pagi ke Catatan", "Cari berita terbaru lalu ringkas & simpan otomatis ke Catatan Lokal", Workflow(
            "tpl_berita_pagi", "Berita Pagi", "Ringkas berita utama hari ini dan simpan ke Catatan Lokal.",
            listOf(WfInput("topik", "Topik Berita", "text", "Teknologi AI Indonesia")),
            listOf(
                WfNode("cari", "tool", "Cari berita terbaru", JsonObject(mapOf("tool" to JsonPrimitive("cari_web"), "args" to JsonPrimitive("{\"query\":\"{{topik}} {{hari_ini}}\",\"jumlah\":5}")))),
                WfNode("ringkas", "ai", "Ringkas berita", JsonObject(mapOf("prompt" to JsonPrimitive("Buat 5 poin ringkasan berita pagi beserta sumbernya:\n\n{{cari}}")))),
                WfNode("simpan", "note", "Simpan ke Catatan", JsonObject(mapOf("title" to JsonPrimitive("Berita Pagi - {{tanggal}}"), "content" to JsonPrimitive("{{ringkas}}")))),
                WfNode("hasil", "output", "Ringkasan Akhir", JsonObject(mapOf("template" to JsonPrimitive("{{ringkas}}"))))
            ), schedule = WfSchedule(false, "daily", "07:00", toNote = true)
        )),
        WfTemplateItem("Bandingkan Harga Paralel", "Cari 2 sumber paralel, gabung, dan buat rekomendasi", Workflow(
            "tpl_harga", "Bandingkan Harga", "Bandingkan harga produk dari 2 sumber paralel.",
            listOf(WfInput("produk", "Nama Produk", "text", "Laptop ThinkPad X1 Carbon")),
            listOf(
                WfNode("sumber_1", "tool", "Cari Marketplace", JsonObject(mapOf("tool" to JsonPrimitive("cari_web"), "args" to JsonPrimitive("{\"query\":\"harga {{produk}} tokopedia shopee\"}")))),
                WfNode("sumber_2", "tool", "Cari Harga Resmi", JsonObject(mapOf("tool" to JsonPrimitive("cari_web"), "args" to JsonPrimitive("{\"query\":\"harga resmi {{produk}} indonesia\"}")))),
                WfNode("gabung", "join", "Gabung Sumber", JsonObject(mapOf("from" to JsonArray(listOf(JsonPrimitive("sumber_1"), JsonPrimitive("sumber_2")))))),
                WfNode("analisis", "ai", "Analisis Harga", JsonObject(mapOf("prompt" to JsonPrimitive("Bandingkan harga {{produk}} dalam tabel dan beri rekomendasi:\n\n{{gabung}}")))),
                WfNode("hasil", "output", "Laporan Harga", JsonObject(mapOf("template" to JsonPrimitive("{{analisis}}"))))
            ), exposeAsTool = true, toolName = "bandingkan_harga", toolDescription = "Bandingkan harga produk di Indonesia secara paralel."
        )),
        WfTemplateItem("Bedah Dokumen & Gambar", "Ekstrak inti PDF/DOCX atau foto lalu simpan ke Catatan", Workflow(
            "tpl_dokumen", "Bedah Dokumen", "Rangkum poin aksi dari file PDF/DOCX atau gambar.",
            listOf(WfInput("berkas", "Lampiran Dokumen", "file", required = false), WfInput("foto", "Foto Dokumen", "image", required = false)),
            listOf(
                WfNode("bedah", "ai", "Analisis Isi", JsonObject(mapOf("prompt" to JsonPrimitive("Rangkum isi dokumen & buat daftar aksi:\n\n{{berkas}}\n{{foto}}")))),
                WfNode("tanya", "ask", "Konfirmasi Simpan", JsonObject(mapOf("message" to JsonPrimitive("Periksa ringkasan:\n\n{{bedah}}")))),
                WfNode("simpan", "note", "Simpan ke Catatan", JsonObject(mapOf("title" to JsonPrimitive("Ringkasan Dokumen {{tanggal}}"), "content" to JsonPrimitive("{{tanya}}"), "pin" to JsonPrimitive(true)))),
                WfNode("hasil", "output", "Keluaran", JsonObject(mapOf("template" to JsonPrimitive("{{tanya}}"))))
            )
        ))
    )
}
