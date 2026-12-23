package com.kaitaz.app.domain

import java.io.File
import java.util.zip.ZipFile

/** Ekstrak teks .docx / .xlsx / .pptx (ZIP berisi XML) tanpa pustaka besar. */
object OfficeText {
    private val ROW = Regex("<row\\b[^>]*?(?:/>|>(.*?)</row>)", RegexOption.DOT_MATCHES_ALL)
    private val CELL = Regex("<c\\b([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL)
    private val VAL = Regex("<v\\b[^>]*>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)
    private val TXT = Regex("<(?:\\w+:)?t\\b[^>]*?(?:/>|>(.*?)</(?:\\w+:)?t>)", RegexOption.DOT_MATCHES_ALL)
    private fun attr(s: String, n: String) = Regex("(?:^|\\s)$n=\"([^\"]*)\"").find(s)?.groupValues?.get(1)

    fun unescape(s: String): String = if ('&' !in s) s else Regex("&(#x?[0-9a-fA-F]+|\\w+);").replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            else -> if (e.startsWith("#")) runCatching { String(Character.toChars(if (e[1] == 'x' || e[1] == 'X') e.drop(2).toInt(16) else e.drop(1).toInt())) }.getOrDefault(m.value) else m.value
        }
    }
    private fun ZipFile.text(name: String): String? = getEntry(name)?.let { e -> getInputStream(e).bufferedReader().use { it.readText() } }
    private fun runs(xml: String) = TXT.findAll(xml).joinToString("") { unescape(it.groupValues[1]) }

    fun docx(f: File, max: Int): String = ZipFile(f).use { z ->
        val xml = z.text("word/document.xml") ?: error("Isi dokumen Word tidak ditemukan")
        val sb = StringBuilder()
        // Baris tabel jadi satu baris dengan pemisah |, paragraf biasa jadi baris sendiri.
        Regex("<w:tr\\b.*?</w:tr>|<w:p\\b[^>]*?(?:/>|>.*?</w:p>)", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            if (sb.length > max) return@forEach
            val x = m.value
            if (x.startsWith("<w:tr")) sb.append(Regex("<w:tc\\b.*?</w:tc>", RegexOption.DOT_MATCHES_ALL).findAll(x).joinToString(" | ") { runs(it.value).trim() }).append('\n')
            else sb.append(runs(x.replace(Regex("<w:(tab|br)\\b[^>]*/>"), "<w:t> </w:t>"))).append('\n')
        }
        sb.toString().replace(Regex("\n{3,}"), "\n\n").trim().take(max)
    }

    fun pptx(f: File, max: Int): Pair<String, Int> = ZipFile(f).use { z ->
        val slides = z.entries().asSequence().map { it.name }.filter { Regex("ppt/slides/slide\\d+\\.xml").matches(it) }.sortedBy { Regex("\\d+").find(it)!!.value.toInt() }.toList()
        val sb = StringBuilder()
        slides.forEachIndexed { i, name ->
            if (sb.length > max) return@forEachIndexed
            sb.append("## Slide ${i + 1}\n")
            Regex("<a:p\\b[^>]*?(?:/>|>.*?</a:p>)", RegexOption.DOT_MATCHES_ALL).findAll(z.text(name).orEmpty()).map { runs(it.value).trim() }.filter { it.isNotEmpty() }.forEach { sb.append(it).append('\n') }
            z.text("ppt/notesSlides/notesSlide${i + 1}.xml")?.let { n -> val t = Regex("<a:p\\b[^>]*?(?:/>|>.*?</a:p>)", RegexOption.DOT_MATCHES_ALL).findAll(n).map { runs(it.value).trim() }.filter { it.length > 3 }.joinToString(" "); if (t.isNotBlank()) sb.append("Catatan: ").append(t).append('\n') }
            sb.append('\n')
        }
        sb.toString().trim().take(max) to slides.size
    }

    /** Tiap sheet jadi CSV. Tanggal Excel dikenali dari format selnya. */
    fun xlsx(f: File, max: Int): Pair<String, Int> = ZipFile(f).use { z ->
        val shared = z.text("xl/sharedStrings.xml")?.let { x -> Regex("<si\\b[^>]*?(?:/>|>(.*?)</si>)", RegexOption.DOT_MATCHES_ALL).findAll(x).map { runs(it.groupValues[1].replace(Regex("<rPh\\b.*?</rPh>", RegexOption.DOT_MATCHES_ALL), "")) }.toList() }.orEmpty()
        val dateStyles = dateStyles(z.text("xl/styles.xml").orEmpty())
        val rels = Regex("<Relationship\\b([^>]*)>").findAll(z.text("xl/_rels/workbook.xml.rels").orEmpty()).associate { (attr(it.groupValues[1], "Id") ?: "") to (attr(it.groupValues[1], "Target") ?: "") }
        val wb = z.text("xl/workbook.xml") ?: error("Isi Excel tidak ditemukan")
        val date1904 = Regex("date1904=\"(1|true)\"").containsMatchIn(wb)
        val sheets = Regex("<sheet\\b([^>]*)>").findAll(wb).map { unescape(attr(it.groupValues[1], "name") ?: "Sheet") to (rels[attr(it.groupValues[1], "r:id")] ?: "") }.toList()
        val sb = StringBuilder()
        sheets.forEach { (name, target) ->
            if (sb.length > max) return@forEach
            val xml = z.text(if (target.startsWith("/")) target.drop(1) else "xl/$target") ?: return@forEach
            sb.append("## Sheet: $name\n")
            for (r in ROW.findAll(xml)) {
                if (sb.length > max) break
                val cells = ArrayList<String>()
                CELL.findAll(r.groupValues[1]).forEach { c ->
                    val a = c.groupValues[1]; val inner = c.groupValues[2]
                    val col = attr(a, "r")?.takeWhile { it.isLetter() }?.fold(0) { acc, ch -> acc * 26 + (ch.uppercaseChar() - 'A' + 1) } ?: (cells.size + 1)
                    while (cells.size < col - 1 && cells.size < 500) cells.add("")
                    val v = VAL.find(inner)?.groupValues?.get(1).orEmpty()
                    cells.add(csv(when (attr(a, "t")) {
                        "s" -> shared.getOrElse(v.toIntOrNull() ?: -1) { "" }
                        "inlineStr" -> runs(inner)
                        "b" -> if (v == "1") "TRUE" else "FALSE"
                        "str", "e" -> unescape(v)
                        else -> if (v.isNotEmpty() && attr(a, "s")?.toIntOrNull() in dateStyles) excelDate(v, date1904) else v
                    }))
                }
                if (cells.any { it.isNotEmpty() }) sb.append(cells.joinToString(",")).append('\n')
            }
            sb.append('\n')
        }
        sb.toString().trim().take(max) to sheets.size
    }

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun dateStyles(xml: String): Set<Int> {
        val custom = Regex("<numFmt\\b([^>]*)>").findAll(xml).mapNotNull { m -> val id = attr(m.groupValues[1], "numFmtId")?.toIntOrNull() ?: return@mapNotNull null; val code = unescape(attr(m.groupValues[1], "formatCode").orEmpty()).replace(Regex("\"[^\"]*\"|\\[[^\\]]*]|\\\\."), ""); if (Regex("[dyhs]", RegexOption.IGNORE_CASE).containsMatchIn(code)) id else null }.toSet()
        val xfs = Regex("<cellXfs\\b.*?</cellXfs>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value ?: return emptySet()
        return Regex("<xf\\b([^>]*)>").findAll(xfs).mapIndexedNotNull { i, m -> val id = attr(m.groupValues[1], "numFmtId")?.toIntOrNull() ?: 0; if (id in 14..22 || id in 45..47 || id in custom) i else null }.toSet()
    }

    private fun excelDate(v: String, d1904: Boolean): String {
        val n = v.toDoubleOrNull() ?: return v
        val days = n.toLong(); val secs = Math.round((n - days) * 86_400)
        val time = java.time.LocalTime.ofSecondOfDay(secs.coerceIn(0, 86_399))
        if (days == 0L && !d1904) return time.toString()
        val d = (if (d1904) java.time.LocalDate.of(1904, 1, 1) else java.time.LocalDate.of(1899, 12, 30)).plusDays(days)
        return if (secs == 0L) d.toString() else "$d $time"
    }

    /** Berkas biner (ZIP, exe, dll.) punya byte NUL atau terlalu banyak karakter kontrol. */
    fun looksBinary(head: ByteArray, n: Int): Boolean {
        if (n == 0) return false
        if (n >= 2 && ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) || (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))) return false // UTF-16
        var bad = 0
        for (i in 0 until n) { val b = head[i].toInt(); if (b == 0) return true; if (b in 1..8 || b in 14..26 || b in 28..31) bad++ }
        return bad * 20 > n
    }
}
