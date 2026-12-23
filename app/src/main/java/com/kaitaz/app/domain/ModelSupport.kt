package com.kaitaz.app.domain

/** Mengenali alasan penolakan (HTTP 400/404/422) supaya permintaan bisa diulang tanpa bagian yang ditolak. */
object ModelSupport {
    private val TOOL = Regex("\\b(tools?|tool_choice|tool[_ ]?calls?|tool_use|functions?|function[_ ]call(ing)?)\\b", RegexOption.IGNORE_CASE)
    private val REJECT = Regex("not (currently )?(supported?|allowed|available|enabled|permitted)|(does|do|is|are)( not|n't) support|unsupported|unknown|unrecognized|unexpected|invalid|no endpoints|tidak (di)?(dukung|mendukung|didukung|dikenal)|belum (di)?dukung", RegexOption.IGNORE_CASE)
    private val REASON = Regex("reasoning(_effort)?|thinking", RegexOption.IGNORE_CASE)

    private fun retryable(code: Int) = code == 400 || code == 404 || code == 422
    fun rejectsReasoning(code: Int, body: String) = retryable(code) && REASON.containsMatchIn(body) && REJECT.containsMatchIn(body)
    fun rejectsTools(code: Int, body: String) = retryable(code) && TOOL.containsMatchIn(body) && REJECT.containsMatchIn(body)

    /** Potong teks panjang untuk TTS di batas kalimat (batas umum API ±4096 karakter). */
    fun splitSpeech(text: String, max: Int = 3500): List<String> {
        val out = ArrayList<String>(); var rest = text.trim()
        while (rest.length > max) {
            val w = rest.substring(0, max)
            val cut = listOf(w.lastIndexOf(". "), w.lastIndexOf("! "), w.lastIndexOf("? "), w.lastIndexOf('\n')).max().takeIf { it > max / 3 } ?: w.lastIndexOf(' ').takeIf { it > max / 3 } ?: (max - 1)
            out.add(rest.substring(0, cut + 1).trim()); rest = rest.substring(cut + 1).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }
}

/** Dokumen acuan milik ruang kerja. */
@kotlinx.serialization.Serializable
data class RefDoc(val name: String, val path: String = "", val text: String = "") {
    companion object {
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        private val ser = kotlinx.serialization.builtins.ListSerializer(serializer())
        fun decode(raw: String?): List<RefDoc> = if (raw.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString(ser, raw) }.getOrDefault(emptyList())
        fun encode(list: List<RefDoc>): String = json.encodeToString(ser, list)
    }
}
