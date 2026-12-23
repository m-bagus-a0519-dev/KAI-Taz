package com.kaitaz.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ProviderEntity>>
    @Query("SELECT * FROM providers WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<ProviderEntity?>
    @Query("SELECT * FROM providers WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): ProviderEntity?
    @Query("SELECT * FROM providers WHERE id = :id LIMIT 1")
    suspend fun get(id: String): ProviderEntity?
    @Query("SELECT * FROM providers")
    suspend fun getAll(): List<ProviderEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: ProviderEntity)
    @Query("UPDATE providers SET isActive = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun activate(id: String)
    @Query("UPDATE providers SET lastModelId = :modelId WHERE id = :id")
    suspend fun setLastModel(id: String, modelId: String)
    @Query("DELETE FROM providers WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models WHERE providerId = :providerId ORDER BY name ASC")
    fun observe(providerId: String): Flow<List<ModelEntity>>
    @Query("SELECT * FROM models WHERE providerId = :providerId ORDER BY name ASC")
    suspend fun getAll(providerId: String): List<ModelEntity>
    @Query("SELECT * FROM models")
    suspend fun getEverything(): List<ModelEntity>
    @Query("UPDATE models SET tools = :tools WHERE providerId = :providerId AND id = :id")
    suspend fun setTools(providerId: String, id: String, tools: Boolean)
    @Query("SELECT * FROM models WHERE providerId = :providerId AND id = :id LIMIT 1")
    suspend fun get(providerId: String, id: String): ModelEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: ModelEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(list: List<ModelEntity>)
    @Query("DELETE FROM models WHERE providerId = :providerId AND isPriceManual = 0 AND capsManual = 0")
    suspend fun clearNonManual(providerId: String)
    @Query("DELETE FROM models WHERE providerId = :providerId")
    suspend fun clear(providerId: String)
}

@Dao
interface WorkspaceDao {
    @Query("SELECT * FROM workspaces ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<WorkspaceEntity>>
    @Query("SELECT * FROM workspaces ORDER BY updatedAt DESC")
    suspend fun getAll(): List<WorkspaceEntity>
    @Query("SELECT * FROM workspaces WHERE id = :id LIMIT 1")
    suspend fun get(id: String): WorkspaceEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(w: WorkspaceEntity)
    @Query("DELETE FROM workspaces WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags ORDER BY name ASC")
    fun observeAll(): Flow<List<TagEntity>>
    @Query("SELECT t.* FROM tags t INNER JOIN conversation_tags ct ON ct.tagId = t.id WHERE ct.conversationId = :convId ORDER BY t.name ASC")
    fun observeForConversation(convId: String): Flow<List<TagEntity>>
    @Query("SELECT tagId FROM conversation_tags WHERE conversationId = :convId")
    suspend fun getTagIdsFor(convId: String): List<String>
    @Query("SELECT * FROM tags")
    suspend fun getAll(): List<TagEntity>
    @Query("SELECT * FROM conversation_tags")
    suspend fun getAllLinks(): List<ConversationTagEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: TagEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLinks(links: List<ConversationTagEntity>)
    @Query("DELETE FROM conversation_tags WHERE conversationId = :convId")
    suspend fun deleteLinksForConversation(convId: String)
    @Query("DELETE FROM conversation_tags WHERE tagId = :tagId")
    suspend fun deleteLinksForTag(tagId: String)
    @Query("DELETE FROM tags WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE isPrivate = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeNormal(): Flow<List<ConversationEntity>>
    @Query("SELECT * FROM conversations WHERE isPrivate = 1 ORDER BY pinned DESC, updatedAt DESC")
    fun observePrivate(): Flow<List<ConversationEntity>>
    @Query("""
        SELECT DISTINCT c.* FROM conversations c
        LEFT JOIN messages m ON m.conversationId = c.id
        WHERE c.isPrivate = 0
          AND (:tagId IS NULL OR c.id IN (SELECT conversationId FROM conversation_tags WHERE tagId = :tagId))
          AND (:q = '' OR c.title LIKE '%' || :q || '%' OR m.content LIKE '%' || :q || '%')
        ORDER BY c.pinned DESC, c.updatedAt DESC
    """)
    suspend fun searchFiltered(q: String, tagId: String?): List<ConversationEntity>
    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<ConversationEntity?>
    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun get(id: String): ConversationEntity?
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ConversationEntity>
    @Query("SELECT * FROM conversations WHERE workspaceId = :wsId AND isPrivate = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeByWorkspace(wsId: String): Flow<List<ConversationEntity>>
    @Query("UPDATE conversations SET workspaceId = NULL WHERE workspaceId = :wsId")
    suspend fun detachWorkspace(wsId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(c: ConversationEntity)
    @Update
    suspend fun update(c: ConversationEntity)
    @Query("UPDATE conversations SET updatedAt = :t WHERE id = :id")
    suspend fun touch(id: String, t: Long)
    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :convId ORDER BY createdAt ASC")
    fun observe(convId: String): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :convId ORDER BY createdAt ASC")
    suspend fun getForConversation(convId: String): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun get(id: String): MessageEntity?
    /** Jawaban yang terputus karena app mati di tengah jalan. */
    @Query("UPDATE messages SET status = 'STOPPED' WHERE status = 'STREAMING'")
    suspend fun markInterrupted(): Int
    @Query("SELECT * FROM messages WHERE bookmarked = 1 ORDER BY createdAt DESC")
    fun observeBookmarked(): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages ORDER BY createdAt ASC")
    suspend fun getAll(): List<MessageEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: MessageEntity)
    @Query("UPDATE messages SET bookmarked = :b WHERE id = :id")
    suspend fun setBookmark(id: String, b: Boolean)
    @Query("UPDATE messages SET isSelected = CASE WHEN id = :messageId THEN 1 ELSE 0 END WHERE compareGroupId = :groupId")
    suspend fun selectInGroup(groupId: String, messageId: String)
    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String)
    @Query("DELETE FROM messages WHERE conversationId = :convId AND createdAt > :afterCreatedAt")
    suspend fun deleteAfter(convId: String, afterCreatedAt: Long)
    @Query("DELETE FROM messages WHERE conversationId = :convId")
    suspend fun deleteForConversation(convId: String)
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE conversationId = :convId")
    fun observeForConversation(convId: String): Flow<List<AttachmentEntity>>
    @Query("SELECT * FROM attachments WHERE conversationId = :convId")
    suspend fun getForConversation(convId: String): List<AttachmentEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(list: List<AttachmentEntity>)
    @Query("DELETE FROM attachments WHERE conversationId = :convId")
    suspend fun deleteForConversation(convId: String)
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY pinnedToContext DESC, updatedAt DESC")
    fun observeAll(): Flow<List<NoteEntity>>
    @Query("SELECT * FROM notes WHERE conversationId = :convId OR (:wsId IS NOT NULL AND workspaceId = :wsId) OR pinnedToContext = 1 ORDER BY pinnedToContext DESC, updatedAt DESC")
    fun observeRelevant(convId: String?, wsId: String?): Flow<List<NoteEntity>>
    @Query("SELECT * FROM notes WHERE title LIKE '%' || :q || '%' OR content LIKE '%' || :q || '%' OR tags LIKE '%' || :q || '%' ORDER BY updatedAt DESC LIMIT 20")
    suspend fun search(q: String): List<NoteEntity>
    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1")
    suspend fun get(id: String): NoteEntity?
    @Query("SELECT * FROM notes WHERE LOWER(title) = LOWER(:title) LIMIT 1")
    suspend fun findByTitle(title: String): NoteEntity?
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC")
    suspend fun getAll(): List<NoteEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(n: NoteEntity)
    @Query("UPDATE notes SET workspaceId = NULL WHERE workspaceId = :wsId")
    suspend fun detachWorkspace(wsId: String)
    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: String)

    @Insert
    suspend fun addVersion(v: NoteVersionEntity)
    @Query("SELECT * FROM note_versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC LIMIT 20")
    fun observeVersions(noteId: String): Flow<List<NoteVersionEntity>>
    @Query("SELECT * FROM note_versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun latestVersion(noteId: String): NoteVersionEntity?
    @Query("SELECT * FROM note_versions")
    suspend fun getAllVersions(): List<NoteVersionEntity>
    @Query("DELETE FROM note_versions WHERE id = :id")
    suspend fun deleteVersion(id: Long)
    @Query("DELETE FROM note_versions WHERE noteId = :noteId AND id NOT IN (SELECT id FROM note_versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC LIMIT 20)")
    suspend fun trimVersions(noteId: String)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC")
    suspend fun getAll(): List<MemoryEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: MemoryEntity)
    @Query("SELECT * FROM memories WHERE workspaceId = '' OR workspaceId = :wsId ORDER BY updatedAt DESC")
    suspend fun getRelevant(wsId: String): List<MemoryEntity>
    @Query("DELETE FROM memories WHERE key = :key AND workspaceId = :wsId")
    suspend fun delete(key: String, wsId: String)
    @Query("DELETE FROM memories WHERE workspaceId = :wsId")
    suspend fun deleteForWorkspace(wsId: String)
}

@Dao
interface UsageDao {
    @Query("SELECT * FROM usage_logs ORDER BY createdAt DESC LIMIT 200")
    fun observeRecent(): Flow<List<UsageLogEntity>>
    @Query("SELECT COALESCE(SUM(COALESCE(costRupiah, 0)), 0) FROM usage_logs WHERE createdAt >= :since")
    fun observeCostSince(since: Long): Flow<Long>
    @Query("SELECT COALESCE(SUM(COALESCE(costRupiah, 0)), 0) FROM usage_logs WHERE createdAt >= :since")
    suspend fun totalCostSince(since: Long): Long
    @Query("SELECT * FROM usage_logs")
    suspend fun getAll(): List<UsageLogEntity>
    @Query("SELECT * FROM usage_logs WHERE createdAt >= :since")
    suspend fun getSince(since: Long): List<UsageLogEntity>
    @Query("DELETE FROM usage_logs")
    suspend fun clearAll()
    @Query("""
        SELECT modelId, COUNT(*) AS requests,
               COALESCE(SUM(inputTokens), 0) AS inputTokens,
               COALESCE(SUM(outputTokens), 0) AS outputTokens,
               COALESCE(SUM(cachedTokens), 0) AS cachedTokens,
               COALESCE(SUM(COALESCE(costRupiah, 0)), 0) AS costRupiah,
               SUM(CASE WHEN estimated = 1 THEN 1 ELSE 0 END) AS estimatedCount
        FROM usage_logs
        WHERE conversationId = :convId
        GROUP BY modelId
        ORDER BY costRupiah DESC
    """)
    fun observeByModelInConversation(convId: String): Flow<List<UsageModelRow>>
    @Insert
    suspend fun insert(u: UsageLogEntity)
}
