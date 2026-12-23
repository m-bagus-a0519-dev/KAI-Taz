package com.kaitaz.app.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class PriceLine(val unit: String, val variant: String? = null, val idr: Double)

/** Kemampuan & tarif model media seperti yang diumumkan penyedia di /v1/models. */
@Serializable
data class MediaCaps(
    val durations: List<Int> = emptyList(), val resolutions: List<String> = emptyList(), val aspects: List<String> = emptyList(),
    val maxRefs: Int? = null, val formats: List<String> = emptyList(), val maxLyrics: Int? = null, val maxPrompt: Int? = null,
    val prices: List<PriceLine> = emptyList()
) {
    /** Model MP3 mewajibkan lirik, kecuali instrumental. */
    val lyricsRequired: Boolean get() = formats.isEmpty() || formats.first().equals("mp3", true)
    val lyricsLimit: Int get() = maxLyrics ?: if (lyricsRequired) 3500 else 10_000

    /** Perkiraan rupiah satu permintaan; null bila penyedia tidak mencantumkan tarif yang cocok. */
    fun estimate(kind: String, seconds: Int = 0, resolution: String = ""): Long? {
        val unit = when (kind) { "video" -> "second"; "music" -> "song"; else -> "image" }
        val lines = prices.filter { it.unit.contains(unit, true) }
        val line = lines.firstOrNull { it.variant != null && it.variant.equals(resolution, true) } ?: lines.firstOrNull { it.variant == null } ?: lines.singleOrNull()?.takeIf { resolution.isBlank() } ?: return null
        return Math.round(line.idr * if (kind == "video") seconds.coerceAtLeast(1) else 1)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun decode(raw: String?): MediaCaps = if (raw.isNullOrBlank()) MediaCaps() else runCatching { json.decodeFromString(serializer(), raw) }.getOrDefault(MediaCaps())
        /** null bila entri model tidak memuat info media apa pun. */
        fun fromModel(o: JsonObject): String? {
            fun strs(k: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
            val prices = (o["pricing_lines"] as? JsonArray).orEmpty().mapNotNull { e ->
                val l = e as? JsonObject ?: return@mapNotNull null
                val unit = (l["unit"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                if (unit.contains("token")) return@mapNotNull null
                PriceLine(unit, (l["variant"] as? JsonPrimitive)?.contentOrNull, ((l["micro_idr"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null) / 1_000_000.0)
            }
            val m = MediaCaps((o["video_durations"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }, strs("video_resolutions"), strs("video_aspects"),
                int("max_reference_images"), strs("formats"), int("max_lyrics_chars"), int("max_prompt_chars"), prices)
            return if (m == MediaCaps()) null else json.encodeToString(serializer(), m)
        }
    }
}

/** Pilihan formulir video/lagu/edit gambar. Ikut tersimpan di pesan pengguna supaya "Ulangi" memakai pilihan yang sama. */
@Serializable
data class MediaOptions(
    val kind: String, val prompt: String = "", val duration: Int? = null, val resolution: String? = null, val aspect: String? = null,
    val image: String? = null, val lyrics: String = "", val instrumental: Boolean = false, val estimateRp: Long? = null
) {
    fun toArtifact() = ArtifactItem("opsi", KIND, "Pilihan", json.encodeToString(serializer(), this))
    /** Ringkasan untuk gelembung pesan. */
    fun label(): String = when (kind) {
        "video" -> listOfNotNull("Video", duration?.let { "$it dtk" }, resolution, aspect, "dari gambar".takeIf { image != null }).joinToString(" · ")
        "music" -> if (instrumental) "Lagu · instrumental" else "Lagu · dengan vokal"
        else -> "Mengedit gambar sebelumnya"
    }
    companion object {
        const val KIND = "opsi"
        private val json = Json { ignoreUnknownKeys = true }
        fun of(artifactsJson: String?): MediaOptions? = ArtifactJson.decode(artifactsJson).firstOrNull { it.kind == KIND }?.let { a -> runCatching { json.decodeFromString(serializer(), a.uriOrContent) }.getOrNull() }
    }
}

/** Menyusun isi permintaan sesuai dokumentasi Kenari (juga dipahami penyedia yang kompatibel). */
object MediaPayload {
    fun video(model: String, o: MediaOptions, imageDataUrl: String?, asReference: Boolean = false): JsonObject = buildJsonObject {
        put("model", model); put("prompt", o.prompt)
        o.duration?.let { put("duration", it) }; o.resolution?.let { put("resolution", it) }; o.aspect?.let { put("aspect_ratio", it) }
        if (imageDataUrl != null) { if (asReference) putJsonArray("input_images") { add(JsonPrimitive(imageDataUrl)) } else put("image_url", imageDataUrl) }
    }
    fun music(model: String, o: MediaOptions, lyricsRequired: Boolean = true): JsonObject = buildJsonObject {
        put("model", model)
        if (o.prompt.isNotBlank()) put("prompt", o.prompt)
        val instrumental = o.instrumental || (o.lyrics.isBlank() && lyricsRequired)
        put("instrumental", instrumental)
        if (!instrumental && o.lyrics.isNotBlank()) put("lyrics", o.lyrics)
    }
}
