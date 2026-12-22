package com.kaitaz.app.backup

import android.content.Context
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.secure.CryptoUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupOptions(
    val includeChats: Boolean = true, val includePrivateChats: Boolean = false,
    val includeNotes: Boolean = true, val includeWorkspaces: Boolean = true,
    val includeWorkflows: Boolean = true, val includeTools: Boolean = true, val password: String = ""
)

class BackupManager(private val ctx: Context, private val c: AppContainer) {
    suspend fun createBackupBytes(opts: BackupOptions): ByteArray = withContext(Dispatchers.IO) {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun entry(name: String, text: String) { zos.putNextEntry(ZipEntry(name)); zos.write(text.toByteArray(Charsets.UTF_8)); zos.closeEntry() }
            entry("manifest.json", buildJsonObject { put("app", "KAI Taz"); put("version", 1); put("createdAt", System.currentTimeMillis()) }.toString())
            if (opts.includeWorkspaces) entry("workspaces.json", buildJsonArray { c.workspaces.getAll().forEach { w -> add(buildJsonObject { put("id", w.id); put("name", w.name); put("description", w.description); put("systemPrompt", w.systemPrompt) }) } }.toString())
            if (opts.includeNotes) {
                entry("notes.json", buildJsonArray { c.notes.getAll().forEach { n -> add(buildJsonObject { put("id", n.id); put("title", n.title); put("content", n.content); put("pinnedToContext", n.pinnedToContext) }) } }.toString())
                entry("memories.json", buildJsonArray { c.notes.getAllMemories().forEach { m -> add(buildJsonObject { put("key", m.key); put("value", m.value) }) } }.toString())
            }
            if (opts.includeChats) entry("chats.json", buildJsonArray {
                c.chats.getAllConversations().filter { opts.includePrivateChats || !it.isPrivate }.forEach { cv ->
                    add(buildJsonObject {
                        put("id", cv.id); put("title", cv.title); put("providerId", cv.providerId); put("modelId", cv.modelId); put("isPrivate", cv.isPrivate)
                        put("messages", buildJsonArray { c.chats.getMessages(cv.id).forEach { m -> add(buildJsonObject { put("id", m.id); put("role", m.role); put("content", m.content); put("createdAt", m.createdAt) }) } })
                    })
                }
            }.toString())
            if (opts.includeWorkflows) entry("workflows.json", c.workflows.export())
            if (opts.includeTools) entry("tools.json", c.toolStore.exportJson())
        }
        val raw = baos.toByteArray()
        if (opts.password.isNotBlank()) CryptoUtil.encryptBytes(raw, opts.password) else raw
    }

    suspend fun restoreBackupBytes(bytes: ByteArray, password: String = ""): String = withContext(Dispatchers.IO) {
        val zipBytes = if (bytes.size > 4 && String(bytes, 0, 4) == "KZT1") {
            require(password.isNotBlank()) { "Arsip terenkripsi. Masukkan sandi/PIN backup." }
            CryptoUtil.decryptBytes(bytes, password)
        } else bytes
        var notesCount = 0; var chatsCount = 0; var wfCount = 0; var toolCount = 0
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val txt = zis.bufferedReader().readText()
                when (e.name) {
                    "notes.json" -> runCatching { (Json.parseToJsonElement(txt) as JsonArray).forEach { el -> val o = el as? JsonObject ?: return@forEach; c.notes.save(NoteEntity((o["id"] as? JsonPrimitive)?.contentOrNull ?: c.notes.newId(), (o["title"] as? JsonPrimitive)?.contentOrNull ?: "Catatan", (o["content"] as? JsonPrimitive)?.contentOrNull.orEmpty(), pinnedToContext = (o["pinnedToContext"] as? JsonPrimitive)?.booleanOrNull ?: false)); notesCount++ } }
                    "memories.json" -> runCatching { (Json.parseToJsonElement(txt) as JsonArray).forEach { el -> val o = el as? JsonObject ?: return@forEach; (o["key"] as? JsonPrimitive)?.contentOrNull?.let { k -> c.notes.saveMemory(k, (o["value"] as? JsonPrimitive)?.contentOrNull.orEmpty()) } } }
                    "chats.json" -> runCatching { (Json.parseToJsonElement(txt) as JsonArray).forEach { el -> val o = el as? JsonObject ?: return@forEach; val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: c.chats.newId(); c.chats.createConversation(ConversationEntity(id, (o["title"] as? JsonPrimitive)?.contentOrNull ?: "Chat", (o["providerId"] as? JsonPrimitive)?.contentOrNull ?: "kenari", (o["modelId"] as? JsonPrimitive)?.contentOrNull ?: "claude-sonnet-4", isPrivate = (o["isPrivate"] as? JsonPrimitive)?.booleanOrNull ?: false)); (o["messages"] as? JsonArray).orEmpty().forEach { mel -> val mo = mel as? JsonObject ?: return@forEach; c.chats.upsertMessage(MessageEntity((mo["id"] as? JsonPrimitive)?.contentOrNull ?: c.chats.newId(), id, (mo["role"] as? JsonPrimitive)?.contentOrNull ?: "user", (mo["content"] as? JsonPrimitive)?.contentOrNull.orEmpty(), createdAt = (mo["createdAt"] as? JsonPrimitive)?.longOrNull ?: System.currentTimeMillis())) }; chatsCount++ } }
                    "workflows.json" -> wfCount = c.workflows.import(txt)
                    "tools.json" -> toolCount = c.toolStore.importJson(txt)
                }
                e = zis.nextEntry
            }
        }
        "Dipulihkan: $chatsCount chat, $notesCount catatan, $wfCount alur, $toolCount alat."
    }
}
