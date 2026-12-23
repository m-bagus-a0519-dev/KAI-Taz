package com.kaitaz.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val isActive: Boolean = false,
    val lastModelId: String? = null,
    val currency: String = "IDR", // IDR | USD
    val customHeadersJson: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "models", primaryKeys = ["providerId", "id"])
data class ModelEntity(
    val providerId: String,
    val id: String,
    val name: String,
    val contextLength: Int = 128_000,
    val vision: Boolean = true,
    val tools: Boolean = true,
    val reasoning: Boolean = false,
    val imageGen: Boolean = false,
    val tts: Boolean = false,
    val stt: Boolean = false,
    val videoGen: Boolean = false,
    val musicGen: Boolean = false,
    /** Harga per 1.000.000 token dalam mata uang `currency` (IDR atau USD). */
    val inputPricePer1M: Double = 0.0,
    val outputPricePer1M: Double = 0.0,
    val cacheReadPricePer1M: Double = 0.0,
    val currency: String = "IDR",
    val isPriceManual: Boolean = false,
    /** Tarif media per permintaan (1 gambar / 1 audio / 1 video), dalam mata uang `currency`. */
    val pricePerUnit: Double = 0.0,
    /** true bila kemampuan (gambar/alat/penalaran) diatur manual; tidak ditimpa saat sinkron. */
    val capsManual: Boolean = false,
    /** Pilihan durasi/resolusi/format dan tarif media (MediaCaps), bila diumumkan penyedia. */
    val mediaJson: String? = null
)

@Serializable
@Entity(tableName = "workspaces")
data class WorkspaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val systemPrompt: String = "",
    val defaultModelId: String? = null,
    val refDocsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String
)

@Serializable
@Entity(tableName = "conversation_tags", primaryKeys = ["conversationId", "tagId"])
data class ConversationTagEntity(
    val conversationId: String,
    val tagId: String
)

@Serializable
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val providerId: String,
    val modelId: String,
    val workspaceId: String? = null,
    val systemPrompt: String? = null,
    val summary: String? = null,
    val summaryUpToMessageId: String? = null,
    val isPrivate: Boolean = false,
    val pinned: Boolean = false,
    val activeMode: String = "text", // text | agent | image | tts | stt | video | music
    val reasoningEffort: String = "auto", // auto | none | low | medium | high
    val forkedFromId: String? = null,
    val forkedFromMessageId: String? = null,
    val autoTitled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String, // user | assistant | system
    val content: String,
    val reasoning: String? = null,
    val status: String = "DONE", // STREAMING | DONE | STOPPED | ERROR
    val errorMessage: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val cachedTokens: Int? = null,
    val durationMs: Long? = null,
    val costAmount: Double? = null,
    val currency: String = "IDR",
    val costRupiah: Long? = null,
    val costEstimated: Boolean = false,
    val toolTraceJson: String? = null,
    val sourcesJson: String? = null,
    val artifactsJson: String? = null,
    val compareGroupId: String? = null,
    val bookmarked: Boolean = false,
    val isSelected: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "attachments")
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val messageId: String,
    val conversationId: String,
    val fileName: String,
    val mimeType: String,
    val localPath: String,
    val kind: String, // image | document | audio
    val extractedText: String? = null,
    val pageCount: Int? = null,
    val estTokens: Int = 0
)

@Serializable
@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    val workspaceId: String? = null,
    val conversationId: String? = null,
    val tags: String = "",
    val pinnedToContext: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "memories", primaryKeys = ["key", "workspaceId"])
data class MemoryEntity(
    val key: String,
    val value: String,
    /** Kosong = memori umum (berlaku di semua chat). */
    val workspaceId: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    /** true = selalu dikirim ke setiap chat; selain itu hanya bila cocok dengan pertanyaan. */
    val core: Boolean = false,
    /** Nilai sebelum digantikan, untuk tombol Kembalikan. */
    val previous: String? = null
)

/** Isi catatan sebelum diubah, untuk Riwayat & Urungkan. */
@Serializable
@Entity(tableName = "note_versions")
data class NoteVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: String,
    val title: String,
    val content: String,
    val source: String = "user", // user | ai
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "usage_logs")
data class UsageLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: String? = null,
    val conversationTitle: String = "",
    val isPrivate: Boolean = false,
    val providerId: String,
    val modelId: String,
    val kind: String = "chat", // chat | title | summary | workflow | image | tts | stt | video | music
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    val costRupiah: Long? = null,
    val estimated: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class UsageModelRow(
    val modelId: String,
    val requests: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val costRupiah: Long,
    val estimatedCount: Int
)
