package com.kaitaz.app.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class AgentStep(val text: String, val status: String = "belum", val note: String = "") // belum | jalan | selesai | gagal
@Serializable
data class AgentCheck(val text: String, val ok: Boolean, val note: String = "")

/** Kemajuan satu tugas Agent. Disimpan di pesan jawabannya, jadi bisa dilanjutkan setelah app tertutup. */
@Serializable
data class AgentState(
    val goal: String = "", val steps: List<AgentStep> = emptyList(), val checks: List<AgentCheck> = emptyList(),
    /** jalan | tanya | biaya | berhenti | selesai | gagal */
    val status: String = "jalan", val cap: Long = 0, val spent: Long = 0, val startedAt: Long = System.currentTimeMillis(), val activeMs: Long = 0,
    /** Arahan pengguna yang belum dan sudah dibaca. */
    val pending: List<String> = emptyList(), val guidance: List<String> = emptyList(),
    /** Token yang sudah masuk catatan pemakaian, supaya tidak tercatat dua kali setelah dilanjutkan. */
    val loggedPrompt: Int = 0, val loggedCompletion: Int = 0, val loggedCached: Int = 0
) {
    val doneCount: Int get() = steps.count { it.status == "selesai" }
    val current: Int get() = (steps.indexOfFirst { it.status == "jalan" }.takeIf { it >= 0 } ?: steps.indexOfFirst { it.status == "belum" }.takeIf { it >= 0 } ?: (steps.size - 1)) + 1
    fun toArtifact() = ArtifactItem("agent", KIND, "Agent", json.encodeToString(serializer(), this))
    /** Perkiraan biaya sisa langkah dari rata-rata langkah yang sudah selesai. */
    fun remainingEstimate(): Long? = if (doneCount == 0 || steps.isEmpty()) null else spent / doneCount * (steps.size - doneCount).coerceAtLeast(1)

    companion object {
        const val KIND = "agent"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun of(artifactsJson: String?): AgentState? = ArtifactJson.decode(artifactsJson).firstOrNull { it.kind == KIND }?.let { a -> runCatching { json.decodeFromString(serializer(), a.uriOrContent) }.getOrNull() }

        private fun JsonObject.str(vararg k: String) = k.firstNotNullOfOrNull { (this[it] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        fun parseSteps(args: JsonObject): List<AgentStep> = (args["langkah"] as? JsonArray).orEmpty().mapNotNull { e ->
            when (e) {
                is JsonPrimitive -> e.contentOrNull?.takeIf { it.isNotBlank() }?.let { AgentStep(it) }
                is JsonObject -> e.str("teks", "judul", "text").takeIf { it.isNotBlank() }?.let { t ->
                    val s = e.str("status").lowercase()
                    AgentStep(t.take(120), when { s.startsWith("sel") || s.startsWith("done") || s.startsWith("compl") -> "selesai"; s.startsWith("jal") || s.contains("progress") || s.startsWith("run") -> "jalan"; s.startsWith("gag") || s.startsWith("fail") -> "gagal"; else -> "belum" }, e.str("catatan", "note").take(160))
                }
                else -> null
            }
        }.take(15)
        fun parseChecks(args: JsonObject): List<AgentCheck> = (args["pemeriksaan"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            o.str("teks", "text").takeIf { it.isNotBlank() }?.let { AgentCheck(it.take(140), (o["lolos"] as? JsonPrimitive)?.booleanOrNull ?: false, o.str("catatan", "note").take(200)) }
        }.take(12)

        /** Alat yang mengubah sesuatu di luar app; tidak boleh diulang diam-diam setelah tugas terputus. */
        private val OUTWARD = setOf("http", "mcp", "js", "wf", "image")
        fun unsure(steps: List<ToolStep>): List<ToolStep> = steps.filter { (it.running || it.output == "Dihentikan") && it.kind in OUTWARD }

        /** Catatan untuk model saat melanjutkan tugas yang terputus. */
        fun resumeNote(st: AgentState, steps: List<ToolStep>, partial: String, repeatOutward: Boolean): String = buildString {
            append("Tugas ini sempat terputus dan sekarang DILANJUTKAN. Jangan mulai dari awal.\n")
            if (st.steps.isNotEmpty()) { append("\nRencana terakhir:\n"); st.steps.forEach { append("- [${it.status}] ${it.text}${if (it.note.isNotBlank()) " (${it.note})" else ""}\n") } }
            if (st.guidance.isNotEmpty()) append("\nArahan pengguna yang sudah diterima:\n" + st.guidance.joinToString("\n") { "- $it" } + "\n")
            if (steps.isNotEmpty()) {
                append("\nHasil alat sejauh ini (buka lengkapnya dengan buka_hasil):\n")
                steps.forEachIndexed { i, s -> append("h$i ${s.name}(${s.code.replace('\n', ' ').take(160)}) → ${if (s.error) "GAGAL " else ""}${s.output.replace('\n', ' ').take(if (steps.size - i <= 4) 900 else 260)}\n") }
            }
            unsure(steps).takeIf { it.isNotEmpty() }?.let { u -> append("\nBelum pasti selesai: " + u.joinToString { it.title.ifBlank { it.name } } + ". " + (if (repeatOutward) "Pengguna mengizinkan mengirim ulang." else "Pengguna memilih TIDAK mengirim ulang; anggap langkah itu selesai.") + "\n") }
            if (partial.isNotBlank()) append("\nYang sudah kamu tulis ke pengguna (jangan diulang):\n" + partial.takeLast(2500) + "\n")
            append("\nLanjutkan dari langkah yang belum selesai.")
        }
    }
}

/** Menjaga konteks Agent tetap kecil: hasil alat lama dipersingkat, versi lengkapnya tetap bisa dibuka. */
object AgentContext {
    const val TRIGGER = 40_000
    /** @param tools pasangan (posisi pesan, nomor langkah) */
    fun compact(messages: MutableList<JsonObject>, tools: List<Pair<Int, Int>>, keepLast: Int = 4): Int {
        fun len(i: Int) = (messages[i]["content"] as? JsonPrimitive)?.contentOrNull?.length ?: 0
        if (tools.sumOf { len(it.first) } < TRIGGER) return 0
        var n = 0
        tools.dropLast(keepLast).forEach { (i, step) ->
            val txt = (messages[i]["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (txt.length > 900) { messages[i] = JsonObject(messages[i] + ("content" to JsonPrimitive(txt.take(600) + "\n…(dipersingkat; lengkapnya: buka_hasil id=\"h$step\")"))); n++ }
        }
        return n
    }
}
