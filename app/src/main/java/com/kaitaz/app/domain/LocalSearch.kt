package com.kaitaz.app.domain

import java.text.Normalizer
import kotlin.math.ln

/**
 * Pencarian teks di HP (BM25): urutan kata bebas, imbuhan Indonesia umum diabaikan, judul berbobot lebih.
 * Tidak memakai internet. Sinonim (mobil/kendaraan) memang tidak dikenali.
 */
object LocalSearch {
    data class Doc(val id: String, val title: String, val text: String)
    data class Hit(val id: String, val score: Double)

    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val STOP = ("yang dan di ke dari untuk dengan pada ini itu adalah atau apa siapa bagaimana gimana kenapa mengapa berapa kapan dimana saya aku kamu kita kami dia mereka ada tidak bukan juga saja akan sudah belum bisa dapat dalam oleh sebagai karena kalau jika agar supaya tolong coba jelaskan sebutkan tentang soal " +
        "the a an of to in is are was and or for on with what how why when who please about").split(' ').toSet()
    private val PREFIX = listOf("meng", "meny", "men", "mem", "me", "peng", "peny", "pen", "pem", "pe", "ber", "ter", "per", "di", "ke", "se")
    private val SUFFIX = listOf("nya", "lah", "kah", "kan", "ku", "mu", "an", "i")

    fun normalize(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** Potong imbuhan secara sederhana. Tidak selalu jadi kata dasar yang benar, yang penting konsisten. */
    fun stem(w: String): String {
        if (w.length < 5 || w.any { it.isDigit() }) return w
        var s = w
        for (x in SUFFIX) if (s.endsWith(x) && s.length - x.length >= 4) { s = s.dropLast(x.length); break }
        for (x in PREFIX) if (s.startsWith(x) && s.length - x.length >= 4) { s = s.drop(x.length); break }
        return s
    }
    fun terms(text: String, dropStop: Boolean = true): List<String> {
        val words = WORD.findAll(normalize(text)).map { it.value }.toList()
        val kept = if (dropStop) words.filter { it !in STOP && (it.length > 1 || it[0].isDigit()) } else words
        return (if (kept.isEmpty() && dropStop) words else kept).map { stem(it) }
    }
    /** Peluluhan (memasak/masak, memakai/pakai) ditangani dengan kecocokan ujung kata. */
    private fun close(a: String, b: String): Boolean = a.length >= 4 && b.length >= 4 && kotlin.math.abs(a.length - b.length) <= 3 && (a.endsWith(b) || b.endsWith(a) || a.startsWith(b) || b.startsWith(a))

    class Index(docs: List<Doc>) {
        private val ids = docs.map { it.id }
        private val tf = docs.map { d -> HashMap<String, Double>().apply { terms(d.text).forEach { merge(it, 1.0) { a, b -> a + b } }; terms(d.title).forEach { merge(it, 3.0) { a, b -> a + b } } } }
        private val len = tf.map { it.values.sum() }
        private val avg = len.average().takeIf { !it.isNaN() && it > 0 } ?: 1.0
        private val vocab = tf.flatMap { it.keys }.toSet()

        fun search(query: String, limit: Int): List<Hit> {
            val q = terms(query).distinct(); if (q.isEmpty() || ids.isEmpty()) return emptyList()
            val score = DoubleArray(ids.size); val matched = IntArray(ids.size)
            q.forEach { t ->
                val alts = (if (t in vocab) listOf(t to 1.0) else emptyList()) + vocab.filter { it != t && close(it, t) }.map { it to 0.5 }
                if (alts.isEmpty()) return@forEach
                val df = tf.count { m -> alts.any { it.first in m } }
                val idf = ln(1.0 + (ids.size - df + 0.5) / (df + 0.5))
                tf.forEachIndexed { i, m ->
                    val f = alts.sumOf { (a, w) -> (m[a] ?: 0.0) * w }
                    if (f > 0) { score[i] += (idf + 0.1) * f * 2.2 / (f + 1.2 * (0.25 + 0.75 * len[i] / avg)); matched[i]++ }
                }
            }
            // Yang memuat lebih banyak kata pencarian didahulukan.
            return ids.indices.filter { matched[it] > 0 }.map { Hit(ids[it], score[it] * matched[it] / q.size) }.sortedByDescending { it.score }.take(limit)
        }
    }
    fun rank(query: String, docs: List<Doc>, limit: Int = 10): List<Hit> = Index(docs).search(query, limit)

    /** Rentang huruf yang cocok, untuk disorot. */
    fun matches(text: String, query: String): List<IntRange> {
        val q = terms(query).toSet(); if (q.isEmpty()) return emptyList()
        return WORD.findAll(text).filter { m -> val s = stem(normalize(m.value)); s in q || q.any { close(it, s) } }.map { it.range }.toList()
    }
    /** Cuplikan di sekitar bagian yang paling banyak cocok. */
    fun snippet(text: String, query: String, width: Int = 160): String {
        val flat = text.replace(Regex("\\s+"), " ").trim(); val hits = matches(flat, query)
        if (hits.isEmpty() || flat.length <= width) return flat.take(width) + if (flat.length > width) "…" else ""
        val best = hits.maxByOrNull { h -> hits.count { it.first in h.first..(h.first + width) } }!!
        var start = (best.first - 30).coerceAtLeast(0); if (start > 0) start = flat.indexOf(' ', start).let { if (it in 0..best.first) it + 1 else start }
        val end = (start + width).coerceAtMost(flat.length)
        return (if (start > 0) "…" else "") + flat.substring(start, end).trim() + if (end < flat.length) "…" else ""
    }
}

data class DocChunk(val doc: String, val label: String, val text: String) { val title: String get() = "$doc, $label" }

/** Dokumen acuan: yang pendek dikirim utuh, yang panjang dipotong per bagian dan dicari. */
object DocIndex {
    const val WHOLE_MAX = 6_000
    private val PAGE = Regex("^\\[Halaman (\\d+)]$")
    private const val CHUNK = 1_000
    private val cache = object : LinkedHashMap<String, Pair<List<DocChunk>, LocalSearch.Index>>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<List<DocChunk>, LocalSearch.Index>>?) = size > 6 }

    fun chunks(name: String, text: String): List<DocChunk> {
        val out = ArrayList<DocChunk>(); val sb = StringBuilder(); var page = 0; val paged = text.lineSequence().any { PAGE.matches(it.trim()) }
        fun flush() { val t = sb.toString().trim(); sb.setLength(0); if (t.isNotEmpty()) out.add(DocChunk(name, if (paged && page > 0) "hal. $page" else "bagian ${out.size + 1}", t)) }
        text.lineSequence().forEach { raw ->
            val m = PAGE.matchEntire(raw.trim())
            if (m != null) { flush(); page = m.groupValues[1].toInt(); return@forEach }
            if (raw.isBlank() && sb.length > CHUNK / 2) { flush(); return@forEach }
            var line = raw
            while (line.length > CHUNK) { flush(); val cut = line.lastIndexOf(' ', CHUNK).takeIf { it > CHUNK / 2 } ?: CHUNK; sb.append(line, 0, cut); flush(); line = line.substring(cut).trimStart() }
            if (sb.length + line.length > CHUNK && sb.isNotEmpty()) flush()
            sb.append(line).append('\n')
        }
        flush(); return out
    }
    fun isWhole(d: RefDoc) = d.text.length <= WHOLE_MAX

    @Synchronized fun search(docs: List<RefDoc>, query: String, limit: Int = 8): List<DocChunk> {
        val key = docs.joinToString("|") { "${it.name}:${it.text.length}:${it.text.hashCode()}" }
        val (list, idx) = cache.getOrPut(key) { val all = docs.flatMap { chunks(it.name, it.text) }; all to LocalSearch.Index(all.mapIndexed { i, ch -> LocalSearch.Doc("$i", ch.doc, ch.text) }) }
        return idx.search(query, limit).map { list[it.id.toInt()] }
    }
    /** Perkiraan token yang ikut tiap pesan. */
    fun tokensPerMessage(docs: List<RefDoc>): Int = docs.filter { isWhole(it) }.sumOf { Tokens.estimate(it.text) } + if (docs.any { !isWhole(it) }) Tokens.estimate("x".repeat(minOf(8, docs.filter { !isWhole(it) }.sumOf { it.text.length / CHUNK + 1 }) * CHUNK)) else 0
}
