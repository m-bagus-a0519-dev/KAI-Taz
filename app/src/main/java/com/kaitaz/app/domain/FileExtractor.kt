package com.kaitaz.app.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class PendingAttachment(
    val id: String, val fileName: String, val mimeType: String, val localPath: String,
    val kind: String, val text: String? = null, val pageCount: Int? = null, val estTokens: Int = 0, val warning: String? = null
)

class FileExtractor(private val context: Context) {
    private val dir get() = File(context.filesDir, "attachments").apply { mkdirs() }
    private fun newId() = "att_" + UUID.randomUUID().toString().take(8)

    /** Satu berkas jadi satu lampiran; PDF hasil scan menghasilkan tambahan gambar halamannya. */
    suspend fun extractAll(uri: Uri): List<PendingAttachment> = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val mime = cr.getType(uri).orEmpty()
        val name = queryName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "lampiran_${System.currentTimeMillis()}"
        val id = newId()
        val dest = File(dir, "${id}_${safe(name)}")
        val inp = cr.openInputStream(uri) ?: error("Gagal membaca berkas")
        var size = 0L
        inp.use { i -> FileOutputStream(dest).use { out -> val buf = ByteArray(64 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; size += n; if (size > MAX_FILE) { dest.delete(); error("Berkas lebih dari ${MAX_FILE / 1024 / 1024} MB") }; out.write(buf, 0, n) } } }
        try { process(dest, id, name, mime) } catch (e: Throwable) { dest.delete(); throw e }
    }

    suspend fun extract(uri: Uri): PendingAttachment = extractAll(uri).first()

    /** Berkas yang diunggah dari web companion. */
    suspend fun fromBytes(name: String, mime: String, bytes: ByteArray): List<PendingAttachment> = withContext(Dispatchers.IO) {
        val id = newId(); val dest = File(dir, "${id}_${safe(name)}"); dest.writeBytes(bytes)
        try { process(dest, id, name, mime) } catch (e: Throwable) { dest.delete(); throw e }
    }

    /** Untuk rekaman suara: berkas sudah ada di penyimpanan app. */
    fun audio(file: File, name: String) = PendingAttachment(newId(), name, "audio/mp4", file.absolutePath, "audio", estTokens = 300)

    private fun process(dest: File, id: String, name: String, mime: String): List<PendingAttachment> {
        val ext = name.substringAfterLast('.', "").lowercase()
        fun doc(text: String, pages: Int? = null, type: String = mime): List<PendingAttachment> =
            listOf(PendingAttachment(id, name, type, dest.absolutePath, "document", text, pages, Tokens.estimate(text), when { text.isBlank() -> "Tidak ada teks di berkas ini"; text.length >= MAX_CHARS -> "Dipotong ke ${MAX_CHARS / 1000} rb karakter"; else -> null }))
        return when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "heic", "gif", "bmp") -> listOf(PendingAttachment(id, name, "image/jpeg", compressImage(dest).absolutePath, "image", estTokens = 850))
            mime.startsWith("audio/") || ext in setOf("mp3", "m4a", "wav", "ogg", "opus", "aac", "flac", "amr") -> listOf(PendingAttachment(id, name, mime.ifBlank { "audio/*" }, dest.absolutePath, "audio", estTokens = 300))
            mime.startsWith("video/") || ext in setOf("mp4", "mov", "mkv", "webm", "avi") -> error("Video belum bisa dibaca. Kirim cuplikan gambar atau berkas audionya.")
            mime == "application/pdf" || ext == "pdf" -> {
                val p = extractPdfFile(dest, id, name)
                // Hasil scan: hampir tidak ada teks, jadi kirim gambar halamannya untuk model yang bisa melihat gambar.
                if (p.text.orEmpty().count { it.isLetterOrDigit() } < 20 * (p.pageCount ?: 1).coerceAtMost(5)) { val pages = renderPdf(dest, id, name); if (pages.isNotEmpty()) listOf(p.copy(warning = "PDF hasil scan: ${pages.size} halaman pertama dikirim sebagai gambar")) + pages else listOf(p) } else listOf(p)
            }
            ext == "docx" || mime.contains("wordprocessingml") -> doc(office("Word") { OfficeText.docx(dest, MAX_CHARS) })
            ext in setOf("xlsx", "xlsm") || mime.contains("spreadsheetml") -> office("Excel") { OfficeText.xlsx(dest, MAX_CHARS) }.let { doc(it.first, it.second) }
            ext == "pptx" || mime.contains("presentationml") -> office("PowerPoint") { OfficeText.pptx(dest, MAX_CHARS) }.let { doc(it.first, it.second) }
            ext in setOf("doc", "xls", "ppt") -> error("Format lama .$ext belum didukung. Simpan ulang sebagai .${ext}x lalu lampirkan lagi.")
            else -> {
                val head = ByteArray(8192); val n = dest.inputStream().use { it.read(head) }.coerceAtLeast(0)
                if (OfficeText.looksBinary(head, n)) error(if (ext in setOf("zip", "rar", "7z", "gz", "tar")) "Berkas arsip .$ext belum didukung. Ekstrak dulu lalu lampirkan isinya." else "Berkas .$ext bukan teks, jadi tidak bisa dibaca.")
                val cs = if (n >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) Charsets.UTF_16LE else if (n >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()) Charsets.UTF_16BE else Charsets.UTF_8
                val sb = StringBuilder(); val buf = CharArray(16_384)
                dest.reader(cs).use { r -> while (sb.length < MAX_CHARS) { val c = r.read(buf); if (c < 0) break; sb.append(buf, 0, c) } }
                doc(sb.toString().removePrefix("\uFEFF").take(MAX_CHARS), type = mime.ifBlank { "text/plain" })
            }
        }
    }

    private fun <T> office(kind: String, block: () -> T): T = try { block() } catch (e: Exception) { throw IllegalArgumentException("Berkas $kind tidak bisa dibaca (rusak atau dikunci sandi).") }
    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)

    fun extractPdfFile(file: File, id: String = "pdf_" + UUID.randomUUID().toString().take(6), name: String = file.name): PendingAttachment {
        val (text, pages) = try { PDDocument.load(file).use { doc -> val st = PDFTextStripper(); val sb = StringBuilder()
            for (i in 1..doc.numberOfPages) { if (sb.length > MAX_CHARS) break; st.startPage = i; st.endPage = i; val pg = st.getText(doc).orEmpty().trim(); if (pg.isNotEmpty()) sb.append("[Halaman ").append(i).append("]\n").append(pg).append("\n\n") }
            sb.toString().take(MAX_CHARS) to doc.numberOfPages } }
        catch (e: Exception) { throw IllegalArgumentException("PDF tidak bisa dibuka (rusak atau dikunci sandi).") }
        return PendingAttachment(id, name, "application/pdf", file.absolutePath, "document", text, pages, Tokens.estimate(text), if (text.isBlank()) "PDF tanpa teks" else null)
    }

    private fun renderPdf(file: File, id: String, name: String): List<PendingAttachment> = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                (0 until minOf(r.pageCount, 4)).map { i ->
                    r.openPage(i).use { pg ->
                        val scale = 1400f / maxOf(pg.width, pg.height)
                        val bmp = Bitmap.createBitmap((pg.width * scale).toInt().coerceAtLeast(1), (pg.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(-1); pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val out = File(dir, "${id}_hal${i + 1}.jpg"); FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }; bmp.recycle()
                        PendingAttachment(newId(), "${name.substringBeforeLast('.')} hal ${i + 1}.jpg", "image/jpeg", out.absolutePath, "image", estTokens = 850)
                    }
                }
            }
        }
    }.getOrDefault(emptyList())

    /** Perkecil ke maks 1568 px, putar sesuai EXIF, latar putih untuk PNG transparan. */
    private fun compressImage(src: File): File {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, b)
        require(b.outWidth > 0) { "Gambar tidak bisa dibaca." }
        var sample = 1
        while (maxOf(b.outWidth, b.outHeight) / (sample * 2) >= 1568) sample *= 2
        var bmp = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: error("Gambar tidak bisa dibaca.")
        val rot = runCatching { when (ExifInterface(src.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f } }.getOrDefault(0f)
        val scale = minOf(1f, 1568f / maxOf(bmp.width, bmp.height))
        if (rot != 0f || scale < 1f) { val m = Matrix().apply { postScale(scale, scale); postRotate(rot) }; val n = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true); if (n !== bmp) bmp.recycle(); bmp = n }
        val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        Canvas(flat).drawBitmap(bmp, 0f, 0f, null)
        val out = File(src.parentFile, src.nameWithoutExtension + "_cmp.jpg")
        FileOutputStream(out).use { flat.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle(); flat.recycle(); src.delete()
        return out
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private companion object { const val MAX_CHARS = 120_000; const val MAX_FILE = 50L * 1024 * 1024 }
}
