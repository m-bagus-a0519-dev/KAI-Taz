package com.kaitaz.app.backup

import android.content.Context
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.repo.AppSettings
import com.kaitaz.app.data.secure.CryptoUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class BackupOptions(
    val includeChats: Boolean = true, val includePrivateChats: Boolean = false,
    val includeNotes: Boolean = true, val includeWorkspaces: Boolean = true,
    val includeWorkflows: Boolean = true, val includeTools: Boolean = true, val password: String = "",
    /** Lampiran & hasil media. */
    val includeFiles: Boolean = true
)

/**
 * Backup lengkap: semua kolom database + berkas lampiran/hasil media + pengaturan. API key & rahasia TIDAK ikut.
 * Arsip v1 (hanya teks) tetap bisa dipulihkan.
 */
class BackupManager(private val ctx: Context, private val c: AppContainer) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; coerceInputValues = true }
    private val root get() = ctx.filesDir.absolutePath + "/"

    /** Buat arsip ke berkas sementara (pemanggil menghapusnya setelah selesai). */
    suspend fun createBackupFile(opts: BackupOptions): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "backup").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val zip = File(dir, "kaitaz.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { zos -> writeAll(zos, opts) }
        if (opts.password.isBlank()) return@withContext zip
        val enc = File(dir, "kaitaz.kzt")
        try { zip.inputStream().buffered().use { i -> enc.outputStream().buffered().use { o -> CryptoUtil.encryptStream(i, o, opts.password) } } }
        finally { zip.delete() }
        enc
    }

    private suspend fun writeAll(zos: ZipOutputStream, opts: BackupOptions) {
        val db = c.db
        val files = LinkedHashSet<String>()
        val pathRe = Regex(Regex.escape(root) + "[^\"\\\\\\s]+")
        fun entry(name: String, text: String) {
            if (opts.includeFiles) pathRe.findAll(text).forEach { files.add(it.value) }
            zos.putNextEntry(ZipEntry(name)); zos.write(text.replace(root, FILES).toByteArray(Charsets.UTF_8)); zos.closeEntry()
        }
        fun <T> list(name: String, s: KSerializer<T>, rows: List<T>) = entry(name, json.encodeToString(ListSerializer(s), rows))

        entry("manifest.json", buildJsonObject { put("app", "KAI Taz"); put("version", 2); put("createdAt", System.currentTimeMillis()) }.toString())
        entry("settings.json", json.encodeToString(AppSettings.serializer(), c.settings.state.value.copy(googleAccountEmail = null, googleBackupEnabled = false)))
        list("providers.json", ProviderEntity.serializer(), db.providers().getAll())
        list("models.json", ModelEntity.serializer(), db.models().getEverything())
        if (opts.includeWorkspaces) list("workspaces.json", WorkspaceEntity.serializer(), c.workspaces.getAll())
        if (opts.includeNotes) {
            list("notes.json", NoteEntity.serializer(), c.notes.getAll())
            list("note_versions.json", NoteVersionEntity.serializer(), db.notes().getAllVersions())
            list("memories.json", MemoryEntity.serializer(), c.notes.getAllMemories())
        }
        if (opts.includeChats) {
            val convs = c.chats.getAllConversations().filter { opts.includePrivateChats || !it.isPrivate }
            val ids = convs.map { it.id }.toSet()
            list("conversations.json", ConversationEntity.serializer(), convs)
            list("tags.json", TagEntity.serializer(), db.tags().getAll())
            list("conversation_tags.json", ConversationTagEntity.serializer(), db.tags().getAllLinks().filter { it.conversationId in ids })
            // Satu berkas per percakapan supaya riwayat panjang tidak menumpuk di memori.
            convs.forEach { cv ->
                list("messages/${cv.id}.json", MessageEntity.serializer(), c.chats.getMessages(cv.id).map { if (it.status == "STREAMING") it.copy(status = "STOPPED") else it })
                val atts = c.chats.getAttachments(cv.id)
                if (atts.isNotEmpty()) list("attachments/${cv.id}.json", AttachmentEntity.serializer(), atts)
            }
            list("usage.json", UsageLogEntity.serializer(), db.usage().getAll().filter { opts.includePrivateChats || !it.isPrivate })
        }
        if (opts.includeWorkflows) entry("workflows.json", c.workflows.export())
        if (opts.includeTools) entry("tools.json", c.toolStore.exportJson())
        files.forEach { path ->
            val f = File(path); if (!f.isFile || !f.canonicalPath.startsWith(ctx.filesDir.canonicalPath)) return@forEach
            zos.putNextEntry(ZipEntry("files/" + path.removePrefix(root))); f.inputStream().use { it.copyTo(zos) }; zos.closeEntry()
        }
    }

    suspend fun restore(input: InputStream, password: String = ""): String = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            val raw = File(dir, "in.bin").apply { outputStream().use { input.copyTo(it) } }
            val magic = raw.inputStream().use { i -> ByteArray(4).also { i.read(it) }.toString(Charsets.ISO_8859_1) }
            val zip = when (magic) {
                "KZT2", "KZT1" -> {
                    require(password.isNotBlank()) { "Arsip terenkripsi. Masukkan sandi backup." }
                    File(dir, "out.zip").also { out ->
                        try {
                            if (magic == "KZT1") out.writeBytes(CryptoUtil.decryptBytes(raw.readBytes(), password))
                            else raw.inputStream().buffered().use { i -> repeat(4) { i.read() }; out.outputStream().buffered().use { o -> CryptoUtil.decryptStream(i, o, password) } }
                        } catch (e: java.security.GeneralSecurityException) { throw IllegalArgumentException("Sandi salah atau arsip rusak.") }
                    }
                }
                else -> { require(magic.startsWith("PK")) { "Ini bukan arsip backup KAI Taz." }; raw }
            }
            ZipFile(zip).use { readAll(it) }
        } finally { dir.deleteRecursively() }
    }

    private suspend fun readAll(z: ZipFile): String {
        val db = c.db
        val failed = ArrayList<String>()
        fun text(name: String): String? = z.getEntry(name)?.let { e -> z.getInputStream(e).bufferedReader().use { it.readText() }.replace(FILES, root) }
        suspend fun <T> list(name: String, s: KSerializer<T>, block: suspend (T) -> Unit): Int {
            val t = text(name) ?: return 0
            return try { json.decodeFromString(ListSerializer(s), t).onEach { block(it) }.size } catch (e: Exception) { failed.add(name); 0 }
        }
        // 1) Berkas dulu, supaya pesan yang merujuknya langsung bisa tampil.
        var fileCount = 0
        z.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("files/") }.forEach { e ->
            val dest = File(ctx.filesDir, e.name.removePrefix("files/"))
            if (!dest.canonicalPath.startsWith(ctx.filesDir.canonicalPath + File.separator)) return@forEach
            dest.parentFile?.mkdirs(); z.getInputStream(e).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }; fileCount++
        }
        // 2) Data
        text("settings.json")?.let { t ->
            runCatching { json.decodeFromString(AppSettings.serializer(), t) }.onSuccess { n ->
                c.settings.update { cur -> n.copy(googleAccountEmail = cur.googleAccountEmail, googleBackupEnabled = cur.googleBackupEnabled, lastCloudBackupAt = cur.lastCloudBackupAt, askedNotificationPermission = cur.askedNotificationPermission) }
            }.onFailure { failed.add("settings.json") }
        }
        val active = c.providers.getActive()?.id
        list("providers.json", ProviderEntity.serializer()) { db.providers().upsert(it.copy(isActive = if (active == null) it.isActive else it.id == active)) }
        list("models.json", ModelEntity.serializer()) { db.models().upsert(it) }
        val ws = list("workspaces.json", WorkspaceEntity.serializer()) { db.workspaces().upsert(it) }
        val notes = list("notes.json", NoteEntity.serializer()) { db.notes().upsert(it) }
        list("note_versions.json", NoteVersionEntity.serializer()) { v -> if (db.notes().latestVersion(v.noteId)?.createdAt.let { it == null || it < v.createdAt }) db.notes().addVersion(v.copy(id = 0)) }
        list("memories.json", MemoryEntity.serializer()) { db.memories().upsert(it) }
        var chats = list("conversations.json", ConversationEntity.serializer()) { cv ->
            c.chats.createConversation(cv)
            list("messages/${cv.id}.json", MessageEntity.serializer()) { c.chats.upsertMessage(it, cv.isPrivate) }
            list("attachments/${cv.id}.json", AttachmentEntity.serializer()) { c.chats.insertAttachments(listOf(it), cv.isPrivate) }
        }
        if (chats == 0) chats = readV1Chats(text("chats.json"))
        list("tags.json", TagEntity.serializer()) { db.tags().upsert(it) }
        list("conversation_tags.json", ConversationTagEntity.serializer()) { db.tags().insertLinks(listOf(it)) }
        val seen = db.usage().getAll().map { Triple(it.createdAt, it.modelId, it.kind) }.toHashSet()
        list("usage.json", UsageLogEntity.serializer()) { u -> if (seen.add(Triple(u.createdAt, u.modelId, u.kind))) db.usage().insert(u.copy(id = 0)) }
        val wf = text("workflows.json")?.let { c.workflows.import(it) } ?: 0
        runCatching { c.wfScheduler.rescheduleAll() }
        val tools = text("tools.json")?.let { c.toolStore.importJson(it) } ?: 0
        return "Dipulihkan: $chats chat, $notes catatan, $ws ruang kerja, $wf alur, $tools alat, $fileCount berkas." +
            (if (failed.isEmpty()) " Isi ulang API key bila ini HP baru." else " Bagian yang gagal dibaca: ${failed.distinct().joinToString()}.")
    }

    /** Format lama: pesan bersarang di dalam chats.json, hanya teks. */
    private suspend fun readV1Chats(raw: String?): Int {
        val arr = raw?.let { runCatching { json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: return 0
        var n = 0
        arr.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val cv = runCatching { json.decodeFromJsonElement(ConversationEntity.serializer(), JsonObject(o - "messages")) }.getOrNull() ?: return@forEach
            c.chats.createConversation(cv)
            (o["messages"] as? JsonArray).orEmpty().forEach { m ->
                val mo = m as? JsonObject ?: return@forEach
                runCatching { json.decodeFromJsonElement(MessageEntity.serializer(), JsonObject(mo + ("conversationId" to JsonPrimitive(cv.id)))) }.getOrNull()?.let { c.chats.upsertMessage(it, cv.isPrivate) }
            }
            n++
        }
        return n
    }

    private companion object { const val FILES = "@kaitaz-files/" }
}
