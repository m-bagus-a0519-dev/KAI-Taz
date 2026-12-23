package com.kaitaz.app.data.remote

import kotlinx.serialization.json.*

/** Membaca respons pekerjaan video/lagu dari berbagai penyedia. */
object MediaJson {
    private val MEDIA_EXT = Regex("\\.(mp4|webm|mov|mp3|wav|ogg|m4a|flac)(\\?|$)", RegexOption.IGNORE_CASE)
    private val URL_KEYS = setOf("url", "video_url", "audio_url", "download_url", "output_url", "video", "audio", "output", "result_url", "uri")

    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull
    private fun scopes(o: JsonObject): List<JsonObject> =
        listOf(o) + listOf("data", "task", "result", "output", "response").mapNotNull { k -> (o[k] as? JsonObject) ?: ((o[k] as? JsonArray)?.firstOrNull() as? JsonObject) }

    fun jobId(o: JsonObject): String? = scopes(o).firstNotNullOfOrNull { s -> listOf("id", "task_id", "job_id", "generation_id", "request_id").firstNotNullOfOrNull { str(s[it]) } }
    fun status(o: JsonObject): String = scopes(o).firstNotNullOfOrNull { s -> str(s["status"]) ?: str(s["state"]) ?: str(s["task_status"]) }.orEmpty().lowercase()
    fun progress(o: JsonObject): Int? = scopes(o).firstNotNullOfOrNull { (it["progress"] as? JsonPrimitive)?.doubleOrNull }?.let { if (it in 0.0..1.0 && it != 1.0) (it * 100).toInt() else it.toInt() }?.coerceIn(0, 100)
    fun done(s: String) = s in setOf("completed", "complete", "succeeded", "success", "done", "finished")
    fun failed(s: String) = s in setOf("failed", "failure", "error", "cancelled", "canceled", "expired", "rejected")

    fun reason(o: JsonObject): String? = scopes(o).firstNotNullOfOrNull { s -> str(s["failure_reason"]) ?: str(s["fail_reason"]) }?.let { if (it.endsWith(".")) it else "$it." }
    /** Audio/video yang dikirim langsung di isi respons: (base64, format). */
    fun inline(o: JsonObject): Pair<String, String?>? = scopes(o).firstNotNullOfOrNull { s -> (str(s["b64_json"]) ?: str(s["audio_base64"]) ?: str(s["b64"]))?.takeIf { it.isNotBlank() }?.let { it to str(s["format"])?.lowercase()?.takeIf { f -> f.matches(Regex("[a-z0-9]{2,5}")) } } }

    /** Cari tautan berkas hasil di mana pun letaknya; gambar sampul/thumbnail diabaikan. */
    fun url(e: JsonElement): String? {
        var weak: String? = null
        fun walk(x: JsonElement, key: String): String? {
            when (x) {
                is JsonPrimitive -> { val v = x.contentOrNull ?: return null; if (!v.startsWith("http")) return null; if (MEDIA_EXT.containsMatchIn(v)) return v; if (key in URL_KEYS && weak == null) weak = v }
                is JsonArray -> x.forEach { walk(it, key)?.let { u -> return u } }
                is JsonObject -> x.forEach { (k, v) -> if (!Regex("thumb|cover|image|poster|poll|status|cancel|webhook|callback").containsMatchIn(k.lowercase())) walk(v, k.lowercase())?.let { u -> return u } }
            }
            return null
        }
        return walk(e, "") ?: weak
    }

    fun extension(url: String?, contentType: String, isVideo: Boolean): String =
        url?.let { MEDIA_EXT.find(it)?.groupValues?.get(1)?.lowercase() } ?: contentType.lowercase().let { t ->
            when { "webm" in t -> "webm"; "quicktime" in t -> "mov"; "wav" in t -> "wav"; "ogg" in t -> "ogg"; "mp4" in t -> if (isVideo) "mp4" else "m4a"; "mpeg" in t && !isVideo -> "mp3"; else -> if (isVideo) "mp4" else "mp3" }
        }
}
