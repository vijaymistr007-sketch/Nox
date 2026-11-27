package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.local.dao.MemoryCandidateDao
import com.aiwx.feature.agent.data.local.dao.MemoryDao
import com.aiwx.feature.agent.data.local.dao.MemoryLinkDao
import com.aiwx.feature.agent.data.local.dao.MemorySettingsDao
import com.aiwx.feature.agent.data.local.dao.MemorySpaceDao
import com.aiwx.feature.agent.data.local.dao.MemoryTagDao
import com.aiwx.feature.agent.data.local.entity.MemoryAutoSaveCandidateEntity
import com.aiwx.feature.agent.data.local.entity.MemoryEntity
import com.aiwx.feature.agent.data.local.entity.MemoryExtractionSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemoryLinkEntity
import com.aiwx.feature.agent.data.local.entity.MemorySearchSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemorySpaceEntity
import com.aiwx.feature.agent.data.local.entity.MemoryTagCrossRef
import com.aiwx.feature.agent.data.local.entity.MemoryTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆图谱仓库：空间、节点、标签、边、检索、设置、自动保存候选。
 *
 * 与 Operit 的 `MemoryRepository` 对齐，但落在 Room 上：
 * - 节点/标签/边分表，标签用交叉表（Room 没有 ObjectBox 的 ToMany）；
 * - 合并（merge）在一个事务里重定向所有边、删源节点、重建向量；
 * - 检索委托 [MemorySearchEngine]，本类只负责取数据与写回。
 */
@Singleton
class MemoryGraphRepository @Inject constructor(
    private val spaceDao: MemorySpaceDao,
    private val memoryDao: MemoryDao,
    private val tagDao: MemoryTagDao,
    private val linkDao: MemoryLinkDao,
    private val candidateDao: MemoryCandidateDao,
    private val settingsDao: MemorySettingsDao,
    private val searchEngine: MemorySearchEngine,
    private val embeddingService: CloudEmbeddingService,
    private val profileRepository: MemoryProfileRepository
) {

    private companion object {
        const val TAG = "MemoryGraph"
    }

    // ---------- 空间 ----------

    fun observeSpaces(): Flow<List<MemorySpace>> = spaceDao.observeAll().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun spacesOnce(): List<MemorySpace> = withContext(Dispatchers.IO) {
        spaceDao.allOnce().map { it.toDomain() }
    }

    suspend fun ensureDefaultSpace() = withContext(Dispatchers.IO) {
        if (spaceDao.findById(MemorySpaceEntity.DEFAULT_SPACE_ID) == null) {
            val now = System.currentTimeMillis()
            spaceDao.upsert(
                MemorySpaceEntity(
                    id = MemorySpaceEntity.DEFAULT_SPACE_ID,
                    name = MemorySpaceEntity.DEFAULT_SPACE_NAME,
                    createdAt = now,
                    updatedAt = now
                )
            )
            settingsDao.upsertSearchSettings(
                MemorySearchSettingsEntity(spaceId = MemorySpaceEntity.DEFAULT_SPACE_ID)
            )
        }
    }

    suspend fun createSpace(name: String): String = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        spaceDao.upsert(
            MemorySpaceEntity(
                id = id,
                name = name.ifBlank { "记忆空间" },
                createdAt = now,
                updatedAt = now
            )
        )
        settingsDao.upsertSearchSettings(MemorySearchSettingsEntity(spaceId = id))
        id
    }

    suspend fun deleteSpace(id: String) = withContext(Dispatchers.IO) {
        if (id == MemorySpaceEntity.DEFAULT_SPACE_ID) return@withContext
        memoryDao.deleteBySpace(id)
        linkDao.deleteBySpace(id)
        candidateDao.deleteBySpace(id)
        spaceDao.delete(id)
    }

    suspend fun setProfileAutoUpdate(spaceId: String, enabled: Boolean, locked: Boolean) =
        withContext(Dispatchers.IO) {
            val space = spaceDao.findById(spaceId) ?: return@withContext
            spaceDao.upsert(
                space.copy(
                    profileAutoUpdateEnabled = enabled,
                    profileAutoUpdateLocked = locked,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

    // ---------- 节点 ----------

    fun observeMemories(spaceId: String, folderPath: String? = null): Flow<List<Memory>> =
        memoryDao.observeByFolder(spaceId, folderPath).map { list -> list.map { it.toDomain() } }

    fun observeFolders(spaceId: String): Flow<List<String>> = memoryDao.observeFolders(spaceId)

    suspend fun foldersOnce(spaceId: String): List<String> = withContext(Dispatchers.IO) {
        memoryDao.foldersOnce(spaceId)
    }

    suspend fun findById(id: Long): Memory? = withContext(Dispatchers.IO) {
        memoryDao.findById(id)?.toDomain()
    }

    suspend fun findByTitle(spaceId: String, title: String): List<Memory> = withContext(Dispatchers.IO) {
        memoryDao.findByTitle(spaceId, title).map { it.toDomain() }
    }

    suspend fun allMemories(spaceId: String): List<Memory> = withContext(Dispatchers.IO) {
        memoryDao.allBySpace(spaceId).map { it.toDomain() }
    }

    suspend fun save(
        spaceId: String,
        title: String,
        content: String,
        tags: List<String> = emptyList(),
        folderPath: String? = null,
        importance: Float = 0.5f,
        credibility: Float = 0.5f,
        source: String = "user_input"
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cloud = cloudConfig(spaceId)
        val embedding = embeddingService.embed(cloud, "$title\n$content")
        val id = memoryDao.upsert(
            MemoryEntity(
                uuid = UUID.randomUUID().toString(),
                spaceId = spaceId,
                title = title,
                content = content,
                source = source,
                credibility = credibility.coerceIn(0f, 1f),
                importance = importance.coerceIn(0f, 1f),
                folderPath = normalizeFolder(folderPath),
                embedding = EmbeddingCodec.encode(embedding),
                createdAt = now,
                updatedAt = now,
                lastAccessedAt = now
            )
        )
        tags.forEach { addTag(id, spaceId, it) }
        id
    }

    suspend fun update(
        id: Long,
        title: String? = null,
        content: String? = null,
        tags: List<String>? = null,
        folderPath: String? = null,
        importance: Float? = null,
        credibility: Float? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val existing = memoryDao.findById(id) ?: return@withContext false
        val nextTitle = title ?: existing.title
        val nextContent = content ?: existing.content
        val cloud = cloudConfig(existing.spaceId)
        val embedding = if (title != null || content != null) {
            embeddingService.embed(cloud, "$nextTitle\n$nextContent")
        } else {
            EmbeddingCodec.decode(existing.embedding)
        }
        memoryDao.upsert(
            existing.copy(
                title = nextTitle,
                content = nextContent,
                folderPath = normalizeFolder(folderPath ?: existing.folderPath),
                importance = (importance ?: existing.importance).coerceIn(0f, 1f),
                credibility = (credibility ?: existing.credibility).coerceIn(0f, 1f),
                embedding = EmbeddingCodec.encode(embedding),
                updatedAt = System.currentTimeMillis()
            )
        )
        if (tags != null) {
            tagDao.clearTags(id)
            tags.forEach { addTag(id, existing.spaceId, it) }
        }
        true
    }

    /**
     * 合并多个同名/重复节点：新建合并节点 → 重定向所有边 → 删除源节点。
     * 与 Operit 的 `mergeMemories` 同语义。
     */
    suspend fun merge(
        spaceId: String,
        sourceTitles: List<String>,
        newTitle: String,
        newContent: String,
        newTags: List<String>,
        folderPath: String
    ): Memory? = withContext(Dispatchers.IO) {
        val sources = sourceTitles.distinct()
            .flatMap { memoryDao.findByTitle(spaceId, it) }
            .distinctBy { it.id }
        if (sources.size < 2) {
            FileLogger.w(TAG, "merge 跳过：源节点不足 2 个，titles=$sourceTitles")
            return@withContext null
        }
        val sourceIds = sources.map { it.id }.toSet()
        val now = System.currentTimeMillis()
        val cloud = cloudConfig(spaceId)
        val embedding = embeddingService.embed(cloud, "$newTitle\n$newContent")
        val mergedId = memoryDao.upsert(
            MemoryEntity(
                uuid = UUID.randomUUID().toString(),
                spaceId = spaceId,
                title = newTitle,
                content = newContent,
                source = "merged_from_memory",
                folderPath = normalizeFolder(folderPath),
                embedding = EmbeddingCodec.encode(embedding),
                createdAt = now,
                updatedAt = now,
                lastAccessedAt = now
            )
        )
        newTags.forEach { addTag(mergedId, spaceId, it) }

        // 重定向边：源/目标落在被合并集合里的，改指向新节点。
        val touched = sourceIds.flatMap { linkDao.touching(it) }.distinctBy { it.id }
        touched.forEach { link ->
            val nextSource = if (link.sourceId in sourceIds) mergedId else link.sourceId
            val nextTarget = if (link.targetId in sourceIds) mergedId else link.targetId
            if (nextSource == nextTarget) {
                linkDao.deleteById(link.id)
            } else {
                linkDao.upsert(link.copy(sourceId = nextSource, targetId = nextTarget))
            }
        }
        sourceIds.forEach { id ->
            tagDao.clearTags(id)
            memoryDao.deleteById(id)
        }
        memoryDao.findById(mergedId)?.toDomain()
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        linkDao.deleteTouching(id)
        tagDao.clearTags(id)
        memoryDao.deleteById(id)
    }

    /**
     * 清理低价值记忆：重要度低于 [maxImportance] 且超过 [olderThanDays] 天未访问。
     *
     * 记忆数量膨胀后节点图会变卡、连线也会乱；给用户一个手动清理入口，
     * 默认只删「低重要度 + 长期没人看」的条目，不动近期访问过的。
     */
    suspend fun pruneLowValue(
        spaceId: String,
        maxImportance: Float = 0.3f,
        olderThanDays: Int = 90
    ): Int = withContext(Dispatchers.IO) {
        val before = System.currentTimeMillis() - olderThanDays * 24L * 60 * 60 * 1000
        val targets = memoryDao.lowValue(spaceId, maxImportance, before)
        targets.forEach { memory ->
            linkDao.deleteTouching(memory.id)
            tagDao.clearTags(memory.id)
            memoryDao.deleteById(memory.id)
        }
        targets.size
    }

    // ---------- 标签 ----------

    suspend fun addTag(memoryId: Long, spaceId: String, name: String) = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext
        val existing = tagDao.findByName(spaceId, trimmed)
        val tagId = existing?.id ?: run {
            tagDao.insertIgnore(MemoryTagEntity(spaceId = spaceId, name = trimmed))
            tagDao.findByName(spaceId, trimmed)?.id
        } ?: return@withContext
        tagDao.addCrossRef(MemoryTagCrossRef(memoryId, tagId))
    }

    suspend fun tagsOf(memoryId: Long): List<String> = withContext(Dispatchers.IO) {
        val ids = tagDao.tagIdsOf(memoryId)
        if (ids.isEmpty()) return@withContext emptyList()
        tagDao.findByIds(ids).map { it.name }
    }

    /** 一次性加载空间内所有标签关联，供检索打分。 */
    suspend fun tagMap(spaceId: String): Map<Long, List<String>> = withContext(Dispatchers.IO) {
        val tags = tagDao.allBySpace(spaceId).associateBy { it.id }
        if (tags.isEmpty()) return@withContext emptyMap()
        tagDao.allCrossRefs()
            .filter { it.tagId in tags }
            .groupBy { it.memoryId }
            .mapValues { (_, refs) -> refs.mapNotNull { tags[it.tagId]?.name } }
    }

    // ---------- 边 ----------

    suspend fun link(
        spaceId: String,
        sourceId: Long,
        targetId: Long,
        type: String,
        weight: Float = 1.0f,
        description: String = ""
    ) = withContext(Dispatchers.IO) {
        if (sourceId == targetId) return@withContext
        val existing = linkDao.find(sourceId, targetId, type)
        linkDao.upsert(
            existing?.copy(weight = weight.coerceIn(0f, 1f), description = description)
                ?: MemoryLinkEntity(
                    spaceId = spaceId,
                    sourceId = sourceId,
                    targetId = targetId,
                    type = type,
                    weight = weight.coerceIn(0f, 1f),
                    description = description
                )
        )
    }

    suspend fun edges(spaceId: String): List<MemoryEdge> = withContext(Dispatchers.IO) {
        linkDao.allBySpace(spaceId).map {
            MemoryEdge(it.id, it.sourceId, it.targetId, it.type, it.weight, it.description)
        }
    }

    fun observeEdges(spaceId: String): Flow<List<MemoryEdge>> =
        linkDao.observeBySpace(spaceId).map { list ->
            list.map { MemoryEdge(it.id, it.sourceId, it.targetId, it.type, it.weight, it.description) }
        }

    // ---------- 检索 ----------

    suspend fun search(
        spaceId: String,
        query: String,
        folderPath: String? = null,
        limit: Int = 15
    ): List<MemorySearchHit> = withContext(Dispatchers.IO) {
        val memories = memoryDao.allBySpace(spaceId)
            .filter { folderPath == null || it.folderPath == folderPath }
            .map { it.toDomain() }
        if (memories.isEmpty()) return@withContext emptyList()
        val config = searchConfig(spaceId)
        val cloud = cloudConfig(spaceId)
        val hits = searchEngine.search(
            memories = memories,
            tagMap = tagMap(spaceId),
            edges = edges(spaceId),
            query = query,
            config = config,
            cloud = cloud,
            limit = limit
        )
        if (hits.isNotEmpty()) {
            memoryDao.markAccessed(hits.map { it.memory.id }, System.currentTimeMillis())
        }
        hits
    }

    // ---------- 设置 ----------

    suspend fun searchConfig(spaceId: String): MemorySearchConfig = withContext(Dispatchers.IO) {
        val entity = settingsDao.searchSettings(spaceId)
        MemorySearchConfig(
            scoreMode = runCatching {
                MemoryScoreMode.valueOf(entity?.scoreMode ?: "BALANCED")
            }.getOrDefault(MemoryScoreMode.BALANCED),
            keywordWeight = entity?.keywordWeight ?: 10.0f,
            tagWeight = entity?.tagWeight ?: 0.0f,
            vectorWeight = entity?.vectorWeight ?: 0.0f,
            edgeWeight = entity?.edgeWeight ?: 0.4f
        )
    }

    suspend fun searchSettingsEntity(spaceId: String): MemorySearchSettingsEntity =
        withContext(Dispatchers.IO) {
            settingsDao.searchSettings(spaceId) ?: MemorySearchSettingsEntity(spaceId = spaceId)
        }

    fun observeSearchSettings(spaceId: String): Flow<MemorySearchSettingsEntity?> =
        settingsDao.observeSearchSettings(spaceId)

    suspend fun saveSearchSettings(entity: MemorySearchSettingsEntity) = withContext(Dispatchers.IO) {
        settingsDao.upsertSearchSettings(entity)
    }

    suspend fun cloudConfig(spaceId: String): CloudEmbeddingConfig = withContext(Dispatchers.IO) {
        val entity = settingsDao.searchSettings(spaceId)
        CloudEmbeddingConfig(
            enabled = entity?.cloudEmbeddingEnabled ?: false,
            endpoint = entity?.cloudEmbeddingEndpoint.orEmpty(),
            apiKey = entity?.cloudEmbeddingApiKey.orEmpty(),
            model = entity?.cloudEmbeddingModel.orEmpty()
        )
    }

    suspend fun extractionSettings(): MemoryExtractionSettingsEntity = withContext(Dispatchers.IO) {
        settingsDao.extractionSettings() ?: MemoryExtractionSettingsEntity()
    }

    fun observeExtractionSettings(): Flow<MemoryExtractionSettingsEntity?> =
        settingsDao.observeExtractionSettings()

    suspend fun saveExtractionSettings(entity: MemoryExtractionSettingsEntity) =
        withContext(Dispatchers.IO) { settingsDao.upsertExtractionSettings(entity) }

    // ---------- 自动保存候选 ----------

    suspend fun enqueueCandidate(spaceId: String, chatId: String, messageId: String, content: String) =
        withContext(Dispatchers.IO) {
            if (content.isBlank()) return@withContext
            candidateDao.insertIgnore(
                MemoryAutoSaveCandidateEntity(
                    spaceId = spaceId,
                    chatId = chatId,
                    messageId = messageId,
                    content = content,
                    createdAt = System.currentTimeMillis()
                )
            )
        }

    suspend fun pendingCandidates(spaceId: String): List<MemoryAutoSaveCandidateEntity> =
        withContext(Dispatchers.IO) { candidateDao.pendingBySpace(spaceId) }

    suspend fun pendingCount(spaceId: String): Int = withContext(Dispatchers.IO) {
        candidateDao.pendingCount(spaceId)
    }

    suspend fun markCandidates(ids: List<Long>, status: String) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) candidateDao.setStatus(ids, status)
    }

    suspend fun clearDoneCandidates(spaceId: String) = withContext(Dispatchers.IO) {
        candidateDao.clearDone(spaceId)
    }

    // ---------- 资料 ----------

    suspend fun loadProfile(spaceId: String): String = profileRepository.load(spaceId)

    suspend fun saveProfile(spaceId: String, markdown: String): Boolean =
        profileRepository.save(spaceId, markdown)

    // ---------- 映射 ----------

    private fun normalizeFolder(path: String?): String? =
        path?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }

    private fun MemorySpaceEntity.toDomain() = MemorySpace(
        id = id,
        name = name,
        profileAutoUpdateEnabled = profileAutoUpdateEnabled,
        profileAutoUpdateLocked = profileAutoUpdateLocked
    )

    private fun MemoryEntity.toDomain() = Memory(
        id = id,
        uuid = uuid,
        spaceId = spaceId,
        title = title,
        content = content,
        contentType = contentType,
        source = source,
        credibility = credibility,
        importance = importance,
        folderPath = folderPath,
        isDocumentNode = isDocumentNode,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastAccessedAt = lastAccessedAt,
        embedding = embedding
    )
}
