package com.kaitaz.app.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

data class PendingAttachment(
    val id: String, val fileName: String, val mimeType: String, val localPath: String,
    val kind: String, val text: String? = null, val pageCount: Int? = null, val estTokens: Int = 0, val warning: String? = null
)

class FileExtractor(private val context: Context) {
    suspend fun extract(uri: Uri): PendingAttachment = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val name = queryName(uri) ?: "lampiran_${System.currentTimeMillis()}"
        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
        val id = "att_" + UUID.randomUUID().toString().take(8)
        val ext = name.substringAfterLast('.', "").lowercase()
        val dest = File(dir, "${id}_${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        cr.openInputStream(uri)?.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } } ?: error("Gagal membaca berkas")

        when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp") ->
                PendingAttachment(id, name, "image/jpeg", compressImage(dest).absolutePath, "image", estTokens = 850)
            mime.startsWith("audio/") || ext in setOf("mp3", "m4a", "wav", "ogg", "aac") ->
                PendingAttachment(id, name, mime, dest.absolutePath, "audio", estTokens = 300)
            mime == "application/pdf" || ext == "pdf" -> extractPdfFile(dest, id, name)
            ext == "docx" || mime.contains("wordprocessingml") -> {
                val text = extractDocx(dest)
                PendingAttachment(id, name, mime, dest.absolutePath, "document", text, estTokens = Tokens.estimate(text))
            }
            else -> {
                val raw = runCatching { dest.readText(Charsets.UTF_8) }.getOrDefault("")
                val clipped = raw.take(120_000)
                PendingAttachment(id, name, mime, dest.absolutePath, "document", clipped, estTokens = Tokens.estimate(clipped), warning = if (raw.length > 120_000) "Dipotong ke 120rb karakter" else null)
            }
        }
    }

    fun extractPdfFile(file: File, id: String = "pdf_" + UUID.randomUUID().toString().take(6), name: String = file.name): PendingAttachment {
        val (text, pages) = PDDocument.load(file).use { doc -> PDFTextStripper().getText(doc).orEmpty().take(120_000) to doc.numberOfPages }
        return PendingAttachment(id, name, "application/pdf", file.absolutePath, "document", text, pages, Tokens.estimate(text), if (text.isBlank()) "PDF tanpa teks" else null)
    }

    private fun extractDocx(file: File): String {
        val sb = StringBuilder()
        ZipInputStream(file.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    sb.append(zis.bufferedReader().readText().replace(Regex("</w:p>"), "\n").replace(Regex("<[^>]+>"), "")
                        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\""))
                    break
                }
                entry = zis.nextEntry
            }
        }
        return sb.toString().trim().take(120_000)
    }

    private fun compressImage(src: File): File {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / sample > 1280 || opts.outHeight / sample > 1280) sample *= 2
        val bmp = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return src
        val out = File(src.parentFile, src.nameWithoutExtension + "_cmp.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle()
        return out
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
}
