package com.kaitaz.app.data.repo

import androidx.room.withTransaction
import com.kaitaz.app.data.db.*
import com.kaitaz.app.domain.*
import com.kaitaz.app.data.remote.ApiClient
import com.kaitaz.app.data.secure.ApiKeyStore
import com.kaitaz.app.data.secure.PrivateCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.util.UUID

const val KENARI_ID = "kenari"
const val NUSAGATE_ID = "nusagate"
const val OPENAI_ID = "openai"
const val OLLAMA_ID = "ollama_local"

fun ProviderEntity.isKenari(): Boolean = id == KENARI_ID || baseUrl.contains("kenari.id", ignoreCase = true)
fun ProviderEntity.isNusaGate(): Boolean = id == NUSAGATE_ID || baseUrl.contains("nusagate.com", ignoreCase = true)

class ProviderRepository(private val db: AppDatabase, private val keys: ApiKeyStore) {
    val all: Flow<List<ProviderEntity>> = db.providers().observeAll()
    val active: Flow<ProviderEntity?> = db.providers().observeActive()
    suspend fun getActive(): ProviderEntity? = db.providers().getActive()
    suspend fun get(id: String): ProviderEntity? = db.providers().get(id)
    suspend fun getAll(): List<ProviderEntity> = db.providers().getAll()
    fun keyFor(p: ProviderEntity): String? = if (p.id == OLLAMA_ID) keys.get(p.id) ?: "ollama" else keys.get(p.id)
    fun setKey(id: String, key: String?) = keys.set(id, key)
    suspend fun save(p: ProviderEntity, apiKey: String? = null) { db.providers().upsert(p); if (apiKey != null) keys.set(p.id, apiKey) }
    suspend fun activate(id: String) = db.providers().activate(id)
    suspend fun setLastModel(id: String, modelId: String) = db.providers().setLastModel(id, modelId)
    suspend fun delete(id: String) { db.providers().delete(id); keys.set(id, null) }

    suspend fun ensureDefaults() {
        val existing = db.providers().getAll()
        if (existing.isEmpty()) {
            listOf(
                ProviderEntity(KENARI_ID, "Kenari", "https://kenari.id/v1", isActive = true, lastModelId = "claude-sonnet-4", currency = "IDR"),
                ProviderEntity(NUSAGATE_ID, "NusaGate", "https://api.nusagate.com/v1", isActive = false, lastModelId = "glm-5.3-flash", currency = "IDR"),
                ProviderEntity(OPENAI_ID, "OpenAI", "https://api.openai.com/v1", isActive = false, lastModelId = "gpt-4o-mini", currency = "USD"),
                ProviderEntity(OLLAMA_ID, "Ollama (LAN / Localhost)", "http://127.0.0.1:11434/v1", isActive = false, lastModelId = "qwen2.5:7b", currency = "IDR")
            ).forEach { db.providers().upsert(it) }
        } else {
            existing.forEach { p ->
                when {
                    p.id == KENARI_ID && p.baseUrl == "https://api.kenari.id/v1" ->
                        db.providers().upsert(p.copy(baseUrl = "https://kenari.id/v1", currency = "IDR"))
                    p.id == NUSAGATE_ID && p.baseUrl == "https://api.nusagate.ai/v1" ->
                        db.providers().upsert(p.copy(baseUrl = "https://api.nusagate.com/v1", currency = "IDR"))
                }
            }
        }
    }
}

class ModelRepository(private val db: AppDatabase, private val api: ApiClient) {
    fun observe(providerId: String): Flow<List<ModelEntity>> = db.models().observe(providerId)
    suspend fun getAll(providerId: String): List<ModelEntity> = db.models().getAll(providerId)
    suspend fun get(providerId: String, id: String): ModelEntity? = db.models().get(providerId, id)
    suspend fun save(m: ModelEntity) = db.models().upsert(m)
    /** Dicatat otomatis saat penyedia menolak alat untuk model ini; bisa dinyalakan lagi di pengaturan model. */
    suspend fun setTools(providerId: String, id: String, tools: Boolean) = db.models().setTools(providerId, id, tools)

    suspend fun addManualModel(
        providerId: String, id: String, name: String, inputPrice: Double, outputPrice: Double,
        currency: String, vision: Boolean, reasoning: Boolean
    ) {
        val cleanId = id.trim()
        if (cleanId.isBlank()) return
        db.models().upsert(
            ModelEntity(
                providerId = providerId, id = cleanId, name = name.trim().ifBlank { cleanId },
                vision = vision, tools = true, reasoning = reasoning,
                inputPricePer1M = inputPrice.coerceAtLeast(0.0), outputPricePer1M = outputPrice.coerceAtLeast(0.0),
                currency = currency.uppercase(), isPriceManual = true
            )
        )
    }

    suspend fun sync(p: ProviderEntity, key: String): Int {
        val manualOverrides = db.models().getAll(p.id).filter { it.isPriceManual || it.capsManual }.associateBy { it.id }
        val list = api.fetchModels(p.baseUrl, key, defaultCurrency = p.currency).map { d ->
            val manual = manualOverrides[d.id]
            val ov = manual?.takeIf { it.isPriceManual }
            val caps = manual?.takeIf { it.capsManual }
            ModelEntity(
                providerId = p.id, id = d.id, name = d.name, contextLength = d.contextLength,
                vision = caps?.vision ?: d.vision, tools = caps?.tools ?: d.tools, reasoning = caps?.reasoning ?: d.reasoning,
                imageGen = d.imageGen, tts = d.tts, stt = d.stt, videoGen = d.videoGen, musicGen = d.musicGen,
                inputPricePer1M = ov?.inputPricePer1M ?: d.inputPricePer1M,
                outputPricePer1M = ov?.outputPricePer1M ?: d.outputPricePer1M,
                cacheReadPricePer1M = ov?.cacheReadPricePer1M ?: d.cacheReadPricePer1M,
                currency = ov?.currency ?: d.currency,
                isPriceManual = ov != null, pricePerUnit = manual?.pricePerUnit ?: 0.0, capsManual = caps != null, mediaJson = d.mediaJson
            )
        }
        if (list.isNotEmpty()) {
            db.models().clearNonManual(p.id)
            db.models().upsertAll(list)
        }
        return list.size
    }

    suspend fun seedFallback() {
        if (db.models().getAll(KENARI_ID).isNotEmpty()) return
        db.models().upsertAll(listOf(
            ModelEntity(KENARI_ID, "claude-sonnet-4", "Claude Sonnet 4", 200_000, vision = true, tools = true, reasoning = true, inputPricePer1M = 48_000.0, outputPricePer1M = 240_000.0, currency = "IDR"),
            ModelEntity(KENARI_ID, "gemini-2.5-flash", "Gemini 2.5 Flash", 1_000_000, vision = true, tools = true, reasoning = true, inputPricePer1M = 2_500.0, outputPricePer1M = 10_000.0, currency = "IDR"),
            ModelEntity(KENARI_ID, "flux-pro-1.1", "Flux Pro (Gambar)", 0, vision = false, tools = false, imageGen = true, currency = "IDR"),
            ModelEntity(NUSAGATE_ID, "glm-5.3-flash", "GLM 5.3 Flash", 1_050_000, vision = true, tools = true, reasoning = true, inputPricePer1M = 1_100.0, outputPricePer1M = 3_000.0, cacheReadPricePer1M = 220.0, currency = "IDR"),
            ModelEntity(NUSAGATE_ID, "deepseek-v4.1-flash", "DeepSeek V4.1 Flash", 1_050_000, vision = true, tools = true, reasoning = true, inputPricePer1M = 1_200.0, outputPricePer1M = 4_800.0, cacheReadPricePer1M = 120.0, currency = "IDR"),
            ModelEntity(NUSAGATE_ID, "gpt-6-luna", "GPT 6 Luna", 1_050_000, vision = true, tools = true, reasoning = true, inputPricePer1M = 850.0, outputPricePer1M = 4_300.0, cacheReadPricePer1M = 153.0, currency = "IDR"),
            ModelEntity(OPENAI_ID, "gpt-4o-mini", "GPT-4o mini", 128_000, vision = true, tools = true, reasoning = false, inputPricePer1M = 0.15, outputPricePer1M = 0.60, currency = "USD"),
            ModelEntity(OLLAMA_ID, "qwen2.5:7b", "Qwen 2.5 7B (Lokal)", 32_768, vision = false, tools = true, reasoning = false, currency = "IDR")
        ))
    }
}

class WorkspaceRepository(private val db: AppDatabase) {
    val all: Flow<List<WorkspaceEntity>> = db.workspaces().observeAll()
    suspend fun getAll(): List<WorkspaceEntity> = db.workspaces().getAll()
    suspend fun get(id: String): WorkspaceEntity? = db.workspaces().get(id)
    suspend fun save(w: WorkspaceEntity) = db.workspaces().upsert(w.copy(updatedAt = System.currentTimeMillis()))
    suspend fun touch(id: String) { get(id)?.let { save(it) } }
    /** Chat & catatan tidak ikut terhapus, hanya dilepas dari proyek. */
    suspend fun delete(id: String) = db.withTransaction {
        db.conversations().detachWorkspace(id); db.notes().detachWorkspace(id); db.memories().deleteForWorkspace(id); db.workspaces().delete(id)
    }
    fun newId(): String = "ws_" + UUID.randomUUID().toString().take(8)
}

class NoteRepository(private val db: AppDatabase) {
    val all: Flow<List<NoteEntity>> = db.notes().observeAll()
    val memories: Flow<List<MemoryEntity>> = db.memories().observeAll()
    fun observeRelevant(convId: String?, wsId: String?): Flow<List<NoteEntity>> = db.notes().observeRelevant(convId, wsId)
    suspend fun get(id: String): NoteEntity? = db.notes().get(id)
    suspend fun findByTitle(title: String): NoteEntity? = db.notes().findByTitle(title)
    suspend fun search(q: String): List<NoteEntity> = db.notes().search(q)
    suspend fun getAll(): List<NoteEntity> = db.notes().getAll()
    private val _lastDeleted = MutableStateFlow<NoteEntity?>(null)
    /** Catatan yang baru dihapus, untuk tombol Urungkan. */
    val lastDeleted: StateFlow<NoteEntity?> = _lastDeleted.asStateFlow()

    /** Simpan catatan. Isi lama disimpan ke riwayat; editan pengguna beruntun (< 5 menit) digabung jadi satu versi. */
    suspend fun save(n: NoteEntity, source: String = "user") = db.withTransaction {
        val old = db.notes().get(n.id)
        if (old != null && (old.content != n.content || old.title != n.title)) {
            val last = db.notes().latestVersion(n.id)
            val merge = source == "user" && last != null && last.source == "user" && System.currentTimeMillis() - last.createdAt < 5 * 60_000L
            if (!merge) { db.notes().addVersion(NoteVersionEntity(noteId = n.id, title = old.title, content = old.content, source = source)); db.notes().trimVersions(n.id) }
        }
        db.notes().upsert(n.copy(updatedAt = System.currentTimeMillis()))
    }
    fun observeVersions(id: String): Flow<List<NoteVersionEntity>> = db.notes().observeVersions(id)
    suspend fun restoreVersion(v: NoteVersionEntity) {
        val n = db.notes().get(v.noteId) ?: return
        save(n.copy(title = v.title, content = v.content), "restore")
    }
    /** Kembalikan ke versi terakhir sebelum diubah AI. */
    suspend fun undoAiEdit(noteId: String): Boolean {
        val v = db.notes().latestVersion(noteId)?.takeIf { it.source == "ai" } ?: return false
        val n = db.notes().get(noteId) ?: return false
        db.withTransaction { db.notes().upsert(n.copy(title = v.title, content = v.content, updatedAt = System.currentTimeMillis())); db.notes().deleteVersion(v.id) }
        return true
    }
    suspend fun delete(id: String) { _lastDeleted.value = db.notes().get(id); db.notes().delete(id) }
    suspend fun undoDelete() { _lastDeleted.value?.let { db.notes().upsert(it) }; _lastDeleted.value = null }
    fun dismissDeleted() { _lastDeleted.value = null }

    suspend fun getAllMemories(): List<MemoryEntity> = db.memories().getAll()
    /** Memori umum + memori proyek ini saja. */
    suspend fun memoriesFor(wsId: String?): List<MemoryEntity> = db.memories().getRelevant(wsId.orEmpty())
    /** Fakta dengan kunci yang sama (atau ditulis sedikit berbeda) digantikan; nilai lamanya bisa dikembalikan. Mengembalikan entri yang digantikan. */
    suspend fun saveMemory(key: String, value: String, wsId: String? = null, core: Boolean? = null): MemoryEntity? = db.withTransaction {
        val ws = wsId.orEmpty(); val k = key.trim(); val v = value.trim()
        val old = db.memories().getRelevant(ws).firstOrNull { it.workspaceId == ws && MemoryRules.sameKey(it.key, k) }
        val changed = old != null && old.value != v
        db.memories().upsert(MemoryEntity(old?.key ?: k, v, ws, System.currentTimeMillis(), core ?: old?.core ?: (ws.isEmpty() && MemoryRules.coreByDefault(k)), if (changed) old?.value else old?.previous))
        old.takeIf { changed }
    }
    suspend fun restoreMemory(m: MemoryEntity) { val p = m.previous ?: return; db.memories().upsert(m.copy(value = p, previous = null, updatedAt = System.currentTimeMillis())) }
    suspend fun setMemoryCore(m: MemoryEntity, core: Boolean) = db.memories().upsert(m.copy(core = core))
    /** Fakta inti + maksimal [limit] fakta lain yang cocok dengan [query]. Kedua: jumlah fakta yang tidak ikut. */
    suspend fun memoriesForQuery(wsId: String?, query: String, limit: Int = 10): Pair<List<MemoryEntity>, Int> = MemoryRules.pick(memoriesFor(wsId), query, limit).let { it to memoriesFor(wsId).size - it.size }
    /** Pencarian catatan: urutan kata bebas, imbuhan diabaikan, judul & tag lebih berbobot. */
    suspend fun searchRanked(q: String, limit: Int = 20): List<NoteEntity> { val all = getAll(); val by = all.associateBy { it.id }; return LocalSearch.rank(q, all.map { LocalSearch.Doc(it.id, it.title + " " + it.tags, it.content) }, limit).mapNotNull { by[it.id] } }
    suspend fun deleteMemory(key: String, wsId: String = "") = db.memories().delete(key, wsId)
    fun newId(): String = "note_" + UUID.randomUUID().toString().take(8)
}

class ChatRepository(private val db: AppDatabase, private val crypto: PrivateCrypto) {
    fun newId(): String = UUID.randomUUID().toString()

    // ---- Enkripsi Chat Privat di SQLite ----
    private fun sealConv(c: ConversationEntity) =
        if (!c.isPrivate) c else c.copy(title = crypto.seal(c.title), summary = c.summary?.let { crypto.seal(it) })
    private fun unsealConv(c: ConversationEntity) =
        if (!c.isPrivate) c else c.copy(title = crypto.unseal(c.title), summary = c.summary?.let { crypto.unseal(it) })
    private fun sealMsg(m: MessageEntity, priv: Boolean) =
        if (!priv) m else m.copy(content = crypto.seal(m.content), reasoning = m.reasoning?.let { crypto.seal(it) }, toolTraceJson = m.toolTraceJson?.let { crypto.seal(it) }, artifactsJson = m.artifactsJson?.let { crypto.seal(it) }, sourcesJson = m.sourcesJson?.let { crypto.seal(it) })
    private fun unsealMsg(m: MessageEntity) =
        m.copy(content = crypto.unseal(m.content), reasoning = m.reasoning?.let { crypto.unseal(it) }, toolTraceJson = m.toolTraceJson?.let { crypto.unseal(it) }, artifactsJson = m.artifactsJson?.let { crypto.unseal(it) }, sourcesJson = m.sourcesJson?.let { crypto.unseal(it) })
    private fun sealAtt(a: AttachmentEntity, priv: Boolean) =
        if (!priv) a else a.copy(extractedText = a.extractedText?.let { crypto.seal(it) })
    private fun unsealAtt(a: AttachmentEntity) =
        a.copy(extractedText = a.extractedText?.let { crypto.unseal(it) })

    fun observeNormal(): Flow<List<ConversationEntity>> = db.conversations().observeNormal()
    fun observePrivate(): Flow<List<ConversationEntity>> = db.conversations().observePrivate().map { l -> l.map { unsealConv(it) } }
    fun observeConversation(id: String): Flow<ConversationEntity?> = db.conversations().observeById(id).map { it?.let { c -> unsealConv(c) } }
    fun observeMessages(convId: String): Flow<List<MessageEntity>> = db.messages().observe(convId).map { l -> l.map { unsealMsg(it) } }
    fun observeAttachments(convId: String): Flow<List<AttachmentEntity>> = db.attachments().observeForConversation(convId).map { l -> l.map { unsealAtt(it) } }
    fun observeBookmarked(): Flow<List<MessageEntity>> = db.messages().observeBookmarked().map { l -> l.map { unsealMsg(it) } }
    fun observeUsage(): Flow<List<UsageLogEntity>> = db.usage().observeRecent()
    suspend fun clearUsage() = db.usage().clearAll()
    fun observeCostSince(since: Long): Flow<Long> = db.usage().observeCostSince(since)
    fun observeUsageByModelInConversation(convId: String): Flow<List<UsageModelRow>> = db.usage().observeByModelInConversation(convId)

    // Tags
    fun observeTags(): Flow<List<TagEntity>> = db.tags().observeAll()
    fun observeTagsFor(convId: String): Flow<List<TagEntity>> = db.tags().observeForConversation(convId)
    suspend fun createTag(name: String): TagEntity {
        val t = TagEntity("tag_" + newId().take(8), name.trim().removePrefix("#"))
        db.tags().upsert(t); return t
    }
    suspend fun deleteTag(tagId: String) = db.withTransaction {
        db.tags().deleteLinksForTag(tagId); db.tags().delete(tagId)
    }
    suspend fun setTags(convId: String, tagIds: Set<String>) = db.withTransaction {
        db.tags().deleteLinksForConversation(convId)
        if (tagIds.isNotEmpty()) db.tags().insertLinks(tagIds.map { ConversationTagEntity(convId, it) })
    }

    suspend fun searchFiltered(q: String, tagId: String? = null): List<ConversationEntity> =
        db.conversations().searchFiltered(q.trim(), tagId)

    suspend fun getConversation(id: String): ConversationEntity? = db.conversations().get(id)?.let { unsealConv(it) }
    suspend fun getAllConversations(): List<ConversationEntity> = db.conversations().getAll().map { unsealConv(it) }
    suspend fun getMessages(convId: String): List<MessageEntity> = db.messages().getForConversation(convId).map { unsealMsg(it) }
    suspend fun getAttachments(convId: String): List<AttachmentEntity> = db.attachments().getForConversation(convId).map { unsealAtt(it) }
    suspend fun createConversation(c: ConversationEntity) = db.conversations().upsert(sealConv(c))
    suspend fun updateConversation(c: ConversationEntity) = db.conversations().update(sealConv(c))
    suspend fun touch(convId: String) = db.conversations().touch(convId, System.currentTimeMillis())

    suspend fun upsertMessage(m: MessageEntity, isPrivate: Boolean? = null) {
        val priv = isPrivate ?: (db.conversations().get(m.conversationId)?.isPrivate == true)
        db.messages().upsert(sealMsg(m, priv))
    }

    suspend fun getMessage(id: String): MessageEntity? = db.messages().get(id)?.let { unsealMsg(it) }
    suspend fun markInterrupted(): Int = db.messages().markInterrupted()
    fun observeByWorkspace(wsId: String): Flow<List<ConversationEntity>> = db.conversations().observeByWorkspace(wsId)
    suspend fun usageSince(since: Long): List<UsageLogEntity> = db.usage().getSince(since)
    suspend fun deleteMessage(id: String) = db.messages().delete(id)
    suspend fun deleteMessagesAfter(convId: String, afterCreatedAt: Long) = db.messages().deleteAfter(convId, afterCreatedAt)
    suspend fun setBookmark(id: String, b: Boolean) = db.messages().setBookmark(id, b)
    suspend fun selectInGroup(groupId: String, messageId: String) = db.messages().selectInGroup(groupId, messageId)

    suspend fun insertAttachments(list: List<AttachmentEntity>, isPrivate: Boolean? = null) {
        if (list.isEmpty()) return
        val priv = isPrivate ?: (db.conversations().get(list.first().conversationId)?.isPrivate == true)
        db.attachments().insertAll(list.map { sealAtt(it, priv) })
    }

    /** Pindahkan chat Biasa <-> Privat: enkripsi atau dekripsi seluruh isi dalam 1 transaksi. */
    suspend fun setPrivate(convId: String, makePrivate: Boolean) = db.withTransaction {
        val raw = db.conversations().get(convId) ?: return@withTransaction
        if (raw.isPrivate == makePrivate) return@withTransaction
        val plain = unsealConv(raw)
        db.conversations().update(sealConv(plain.copy(isPrivate = makePrivate, workspaceId = if (makePrivate) null else plain.workspaceId)))
        if (makePrivate) db.tags().deleteLinksForConversation(convId)
        db.messages().getForConversation(convId).forEach { m ->
            val p = unsealMsg(m)
            db.messages().upsert(sealMsg(p.copy(bookmarked = if (makePrivate) false else p.bookmarked), makePrivate))
        }
        val atts = db.attachments().getForConversation(convId).map { a -> sealAtt(unsealAtt(a), makePrivate) }
        if (atts.isNotEmpty()) db.attachments().insertAll(atts)
    }

    /** Buat cabang (Fork) dari pesan tertentu tanpa mengubah chat asli. */
    suspend fun fork(convId: String, messageId: String, inclusive: Boolean): String? = db.withTransaction {
        val raw = db.conversations().get(convId) ?: return@withTransaction null
        val src = unsealConv(raw)
        val all = db.messages().getForConversation(convId).map { unsealMsg(it) }
        val idx = all.indexOfFirst { it.id == messageId }
        if (idx < 0) return@withTransaction null
        val picked = all.take(if (inclusive) idx + 1 else idx).filter { it.status != "STREAMING" }
        val now = System.currentTimeMillis()
        val newConvId = newId()
        val idMap = HashMap<String, String>()
        picked.forEach { idMap[it.id] = newId() }
        val keepSummary = src.summaryUpToMessageId != null && idMap.containsKey(src.summaryUpToMessageId)
        val newConv = src.copy(
            id = newConvId,
            title = "Cabang: " + src.title.removePrefix("Cabang: "),
            pinned = false, createdAt = now, updatedAt = now,
            forkedFromId = src.id, forkedFromMessageId = messageId, autoTitled = true,
            summary = if (keepSummary) src.summary else null,
            summaryUpToMessageId = if (keepSummary) idMap[src.summaryUpToMessageId] else null
        )
        db.conversations().upsert(sealConv(newConv))
        picked.forEach { m ->
            db.messages().upsert(sealMsg(m.copy(id = idMap.getValue(m.id), conversationId = newConvId, bookmarked = false), src.isPrivate))
        }
        val attCopies = db.attachments().getForConversation(convId).map { unsealAtt(it) }
            .filter { idMap.containsKey(it.messageId) }
            .map { sealAtt(it.copy(id = newId(), messageId = idMap.getValue(it.messageId), conversationId = newConvId), src.isPrivate) }
        if (attCopies.isNotEmpty()) db.attachments().insertAll(attCopies)
        val tagIds = db.tags().getTagIdsFor(convId)
        if (tagIds.isNotEmpty()) db.tags().insertLinks(tagIds.map { ConversationTagEntity(newConvId, it) })
        newConvId
    }

    suspend fun logUsage(u: UsageLogEntity) = db.usage().insert(u)
    suspend fun totalCostSince(since: Long): Long = db.usage().totalCostSince(since)
    suspend fun deleteConversation(id: String) = db.withTransaction {
        db.tags().deleteLinksForConversation(id)
        db.attachments().deleteForConversation(id)
        db.messages().deleteForConversation(id)
        db.conversations().delete(id)
    }
    suspend fun deleteTrailingAssistant(convId: String) {
        val all = db.messages().getForConversation(convId)
        val lastUser = all.indexOfLast { it.role == "user" }
        all.drop(lastUser + 1).filter { it.role == "assistant" }.forEach { db.messages().delete(it.id) }
    }
}
