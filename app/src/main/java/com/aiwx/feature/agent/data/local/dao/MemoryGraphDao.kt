package com.aiwx.feature.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.aiwx.feature.agent.data.local.entity.MemoryAutoSaveCandidateEntity
import com.aiwx.feature.agent.data.local.entity.MemoryChunkEntity
import com.aiwx.feature.agent.data.local.entity.MemoryEntity
import com.aiwx.feature.agent.data.local.entity.MemoryExtractionSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemoryLinkEntity
import com.aiwx.feature.agent.data.local.entity.MemoryPropertyEntity
import com.aiwx.feature.agent.data.local.entity.MemorySearchSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemorySpaceEntity
import com.aiwx.feature.agent.data.local.entity.MemoryTagCrossRef
import com.aiwx.feature.agent.data.local.entity.MemoryTagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MemorySpaceDao {
    @Query("SELECT * FROM memory_spaces ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<MemorySpaceEntity>>

    @Query("SELECT * FROM memory_spaces ORDER BY createdAt ASC")
    suspend fun allOnce(): List<MemorySpaceEntity>

    @Query("SELECT * FROM memory_spaces WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MemorySpaceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(space: MemorySpaceEntity)

    @Query("DELETE FROM memory_spaces WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE spaceId = :spaceId ORDER BY importance DESC, updatedAt DESC")
    fun observeBySpace(spaceId: String): Flow<List<MemoryEntity>>

    @Query(
        """
        SELECT * FROM memories
        WHERE spaceId = :spaceId AND (:folderPath IS NULL OR folderPath = :folderPath)
        ORDER BY importance DESC, updatedAt DESC
        """
    )
    fun observeByFolder(spaceId: String, folderPath: String?): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE spaceId = :spaceId")
    suspend fun allBySpace(spaceId: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE spaceId = :spaceId AND folderPath = :folderPath")
    suspend fun byFolder(spaceId: String, folderPath: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): MemoryEntity?

    @Query("SELECT * FROM memories WHERE spaceId = :spaceId AND title = :title")
    suspend fun findByTitle(spaceId: String, title: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE spaceId = :spaceId AND title LIKE '%' || :fragment || '%'")
    suspend fun findByTitleFragment(spaceId: String, fragment: String): List<MemoryEntity>

    @Query(
        """
        SELECT * FROM memories
        WHERE spaceId = :spaceId
          AND (title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%')
        ORDER BY importance DESC, updatedAt DESC
        LIMIT :limit
        """
    )
    suspend fun searchText(spaceId: String, query: String, limit: Int): List<MemoryEntity>

    @Query("SELECT DISTINCT folderPath FROM memories WHERE spaceId = :spaceId AND folderPath IS NOT NULL AND folderPath != '' ORDER BY folderPath")
    fun observeFolders(spaceId: String): Flow<List<String>>

    @Query("SELECT DISTINCT folderPath FROM memories WHERE spaceId = :spaceId AND folderPath IS NOT NULL AND folderPath != '' ORDER BY folderPath")
    suspend fun foldersOnce(spaceId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: MemoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(memories: List<MemoryEntity>)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memories WHERE spaceId = :spaceId")
    suspend fun deleteBySpace(spaceId: String)

    @Query("UPDATE memories SET lastAccessedAt = :now WHERE id IN (:ids)")
    suspend fun markAccessed(ids: List<Long>, now: Long)

    @Query("UPDATE memories SET embedding = :embedding WHERE id = :id")
    suspend fun updateEmbedding(id: Long, embedding: ByteArray?)

    @Query("SELECT COUNT(*) FROM memories WHERE spaceId = :spaceId")
    suspend fun count(spaceId: String): Int

    /** 低价值记忆：重要度低于阈值且长期未访问（lastAccessedAt 为空视为从未访问）。 */
    @Query(
        """
        SELECT * FROM memories
        WHERE spaceId = :spaceId
          AND importance < :maxImportance
          AND (lastAccessedAt IS NULL OR lastAccessedAt < :before)
        """
    )
    suspend fun lowValue(spaceId: String, maxImportance: Float, before: Long): List<MemoryEntity>
}

@Dao
interface MemoryTagDao {
    @Query("SELECT * FROM memory_tags WHERE spaceId = :spaceId ORDER BY name ASC")
    fun observeBySpace(spaceId: String): Flow<List<MemoryTagEntity>>

    @Query("SELECT * FROM memory_tags WHERE spaceId = :spaceId")
    suspend fun allBySpace(spaceId: String): List<MemoryTagEntity>

    @Query("SELECT * FROM memory_tags WHERE spaceId = :spaceId AND name = :name LIMIT 1")
    suspend fun findByName(spaceId: String, name: String): MemoryTagEntity?

    @Query("SELECT * FROM memory_tags WHERE id IN (:ids)")
    suspend fun findByIds(ids: List<Long>): List<MemoryTagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(tag: MemoryTagEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tag: MemoryTagEntity): Long

    @Query("DELETE FROM memory_tags WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM memory_tag_cross_ref")
    suspend fun allCrossRefs(): List<MemoryTagCrossRef>

    @Query("SELECT tagId FROM memory_tag_cross_ref WHERE memoryId = :memoryId")
    suspend fun tagIdsOf(memoryId: Long): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCrossRef(ref: MemoryTagCrossRef)

    @Query("DELETE FROM memory_tag_cross_ref WHERE memoryId = :memoryId")
    suspend fun clearTags(memoryId: Long)

    @Query("DELETE FROM memory_tag_cross_ref WHERE tagId = :tagId")
    suspend fun clearTagRefs(tagId: Long)
}

@Dao
interface MemoryLinkDao {
    @Query("SELECT * FROM memory_links WHERE spaceId = :spaceId")
    fun observeBySpace(spaceId: String): Flow<List<MemoryLinkEntity>>

    @Query("SELECT * FROM memory_links WHERE spaceId = :spaceId")
    suspend fun allBySpace(spaceId: String): List<MemoryLinkEntity>

    @Query("SELECT * FROM memory_links WHERE sourceId = :id OR targetId = :id")
    suspend fun touching(id: Long): List<MemoryLinkEntity>

    @Query("SELECT * FROM memory_links WHERE sourceId = :sourceId AND targetId = :targetId AND type = :type LIMIT 1")
    suspend fun find(sourceId: Long, targetId: Long, type: String): MemoryLinkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(link: MemoryLinkEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(links: List<MemoryLinkEntity>)

    @Query("DELETE FROM memory_links WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memory_links WHERE sourceId = :id OR targetId = :id")
    suspend fun deleteTouching(id: Long)

    @Query("DELETE FROM memory_links WHERE spaceId = :spaceId")
    suspend fun deleteBySpace(spaceId: String)
}

@Dao
interface MemoryChunkDao {
    @Query("SELECT * FROM memory_chunks WHERE memoryId = :memoryId ORDER BY chunkIndex ASC")
    suspend fun byMemory(memoryId: Long): List<MemoryChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chunks: List<MemoryChunkEntity>)

    @Query("DELETE FROM memory_chunks WHERE memoryId = :memoryId")
    suspend fun deleteByMemory(memoryId: Long)
}

@Dao
interface MemoryCandidateDao {
    @Query("SELECT * FROM memory_auto_save_candidates WHERE spaceId = :spaceId AND status IN ('pending', 'failed') ORDER BY createdAt ASC")
    suspend fun pendingBySpace(spaceId: String): List<MemoryAutoSaveCandidateEntity>

    @Query("SELECT * FROM memory_auto_save_candidates WHERE status IN ('pending', 'failed') ORDER BY createdAt ASC")
    suspend fun allPending(): List<MemoryAutoSaveCandidateEntity>

    @Query("SELECT COUNT(*) FROM memory_auto_save_candidates WHERE spaceId = :spaceId AND status IN ('pending', 'failed')")
    suspend fun pendingCount(spaceId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(candidate: MemoryAutoSaveCandidateEntity): Long

    @Query("UPDATE memory_auto_save_candidates SET status = :status WHERE id IN (:ids)")
    suspend fun setStatus(ids: List<Long>, status: String)

    @Query("DELETE FROM memory_auto_save_candidates WHERE spaceId = :spaceId AND status = 'done'")
    suspend fun clearDone(spaceId: String)

    @Query("DELETE FROM memory_auto_save_candidates WHERE spaceId = :spaceId")
    suspend fun deleteBySpace(spaceId: String)
}

@Dao
interface MemorySettingsDao {
    @Query("SELECT * FROM memory_search_settings WHERE spaceId = :spaceId LIMIT 1")
    suspend fun searchSettings(spaceId: String): MemorySearchSettingsEntity?

    @Query("SELECT * FROM memory_search_settings WHERE spaceId = :spaceId LIMIT 1")
    fun observeSearchSettings(spaceId: String): Flow<MemorySearchSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSearchSettings(settings: MemorySearchSettingsEntity)

    @Query("SELECT * FROM memory_extraction_settings WHERE id = 0 LIMIT 1")
    suspend fun extractionSettings(): MemoryExtractionSettingsEntity?

    @Query("SELECT * FROM memory_extraction_settings WHERE id = 0 LIMIT 1")
    fun observeExtractionSettings(): Flow<MemoryExtractionSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExtractionSettings(settings: MemoryExtractionSettingsEntity)
}
