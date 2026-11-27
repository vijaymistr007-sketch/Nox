package com.aiwx.feature.agent.domain.knowledge

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.local.dao.KnowledgeEntryDao
import com.aiwx.feature.agent.data.local.entity.KnowledgeEntryEntity
import com.aiwx.feature.agent.domain.model.AgentMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** 知识库条目（领域模型，与 Room 实体解耦，UI 只认这个）。 */
data class KnowledgeEntry(
    val id: Long,
    val title: String,
    val content: String,
    val tags: List<String>,
    val projectRoot: String?,
    val sessionId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val hitCount: Int,
    val pinned: Boolean
)

/**
 * 记忆知识库门面：抽取、去重、召回、增删改查。
 *
 * 去重两道闸：SQL 唯一索引挡完全相同的正文；相似度合并挡「换个说法讲同一件事」。
 * 召回是关键词加权打分，不做向量——本地跑 embedding 成本与复杂度都不划算，
 * 而知识条目普遍短、术语密集，词面匹配的召回率已经够用。
 */
@Singleton
class KnowledgeRepository @Inject constructor(
    private val dao: KnowledgeEntryDao
) {

    companion object {
        /** 相似度合并阈值：低于它视为不同事实。 */
        private const val SIMILARITY_MERGE = 0.72

        /** 召回候选池上限：按最近更新取这么多条再打分，避免全表扫描。 */
        private const val CANDIDATE_LIMIT = 300

        /** 去重候选池上限：去重要看到足够多的历史条目，比召回池放宽。 */
        private const val DEDUPE_CANDIDATE_LIMIT = 1000

        /** 召回条数上限。 */
        private const val RECALL_LIMIT = 5

        /** 召回块总字数上限，防止把上下文吃满。 */
        private const val RECALL_BLOCK_MAX_CHARS = 1200

        /** 单条召回最低分：命中标题（2.0）或两个正文词（2.0）即入选。 */
        private const val RECALL_MIN_SCORE = 2.0
    }

    fun observeAll(): Flow<List<KnowledgeEntry>> = dao.observeAll().mapToDomain()

    /** 所有出现过的项目区（去重）。 */
    fun observeProjectRoots(): Flow<List<String>> = dao.observeProjectRoots()

    /** 只看全局条目（未绑定项目区）。 */
    fun observeGlobal(): Flow<List<KnowledgeEntry>> = dao.observeGlobal().mapToDomain()

    /** 只看指定项目区的条目。 */
    fun observeByProject(projectRoot: String): Flow<List<KnowledgeEntry>> =
        dao.observeByProject(projectRoot).mapToDomain()

    fun observeForProject(projectRoot: String?): Flow<List<KnowledgeEntry>> =
        dao.observeForProject(projectRoot).mapToDomain()

    fun search(query: String, projectRoot: String?): Flow<List<KnowledgeEntry>> =
        dao.search(query, projectRoot).mapToDomain()

    suspend fun count(): Int = dao.count()

    /** 最近条目（供工具 list 与页面排序用），全局 + 当前工作区。 */
    suspend fun listForProject(projectRoot: String?, limit: Int): List<KnowledgeEntry> =
        dao.candidates(projectRoot, limit).map { it.toDomain() }

    suspend fun delete(id: Long) = dao.deleteById(id)

    suspend fun deleteAll() = dao.deleteAll()

    suspend fun setPinned(id: Long, pinned: Boolean) =
        dao.setPinned(id, pinned, System.currentTimeMillis())

    /** 手动新增/编辑：编辑时重算指纹，撞唯一索引则覆盖原条目。 */
    suspend fun save(
        id: Long?,
        title: String,
        content: String,
        tags: String,
        projectRoot: String?,
        sessionId: String? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        val hash = KnowledgeText.hash(content)
        val existing = dao.findByHash(hash)
        val entity = KnowledgeEntryEntity(
            id = id ?: existing?.id ?: 0,
            title = title.ifBlank { KnowledgeText.titleOf(content) },
            content = content,
            tags = tags,
            projectRoot = projectRoot,
            sessionId = sessionId,
            sourceMessageIds = existing?.sourceMessageIds.orEmpty(),
            contentHash = hash,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            hitCount = existing?.hitCount ?: 0,
            lastRecalledAt = existing?.lastRecalledAt,
            pinned = existing?.pinned ?: false
        )
        return runCatching { dao.upsert(entity) }.isSuccess
    }

    /**
     * 从会话消息里抽取条目并落库，返回新增条数。
     *
     * 去重候选池取全局而不是当前 projectRoot：同一轮问答会在不同会话、不同工作区下被反复抽到，
     * 只按 projectRoot 取候选会让跨区重复永远发现不了（记忆库页显示成两条一模一样的卡片）。
     * 合并时保留原条目的 projectRoot，不把已有条目搬到别的区。
     */
    suspend fun extractAndStore(
        sessionId: String?,
        projectRoot: String?,
        messages: List<AgentMessage>
    ): Int {
        val candidates = KnowledgeExtractor.extract(messages)
        FileLogger.i("KnowledgeRepository", "extract: messages=${messages.size} candidates=${candidates.size} root=$projectRoot")
        if (candidates.isEmpty()) return 0

        val existing = dao.candidates(null, DEDUPE_CANDIDATE_LIMIT)
        val indexed = existing
            .map { it to KnowledgeText.tokenize(it.title + " " + it.content) }
            .toMutableList()
        val byTitle = existing.associateByTo(HashMap()) { KnowledgeText.normalize(it.title) }
        val now = System.currentTimeMillis()
        var inserted = 0

        for (candidate in candidates) {
            val hash = KnowledgeText.hash(candidate.content)
            if (dao.findByHash(hash) != null) continue

            val titleKey = KnowledgeText.normalize(candidate.title)
            val tokens = KnowledgeText.tokenize(candidate.title + " " + candidate.content)
            // 同标题优先：问答条目的标题就是问题，同一个问题换个答案仍是同一事实。
            // 只靠正文 Jaccard 时，答案措辞一变就掉到阈值以下，于是同一问题反复入库。
            val similar = byTitle[titleKey]?.let { hit ->
                hit to indexed.firstOrNull { it.first.id == hit.id }?.second.orEmpty()
            } ?: indexed.firstOrNull { (_, other) ->
                KnowledgeText.jaccard(tokens, other) >= SIMILARITY_MERGE
            }

            if (similar != null) {
                // 同一事实换个说法：保留信息量更大的那份，刷新时间戳，不新增条目。
                val (hit, _) = similar
                val merged = if (candidate.content.length > hit.content.length) {
                    hit.copy(
                        title = candidate.title,
                        content = candidate.content,
                        tags = mergeTags(hit.tags, candidate.tags),
                        contentHash = hash,
                        updatedAt = now
                    )
                } else {
                    hit.copy(tags = mergeTags(hit.tags, candidate.tags), updatedAt = now)
                }
                dao.upsert(merged)
                // 索引同步刷新：同一批候选里后面的条目要跟合并后的结果比，而不是旧快照。
                byTitle[titleKey] = merged
                val at = indexed.indexOfFirst { it.first.id == hit.id }
                if (at >= 0) {
                    indexed[at] = merged to KnowledgeText.tokenize(merged.title + " " + merged.content)
                }
                continue
            }

            val entity = KnowledgeEntryEntity(
                title = candidate.title,
                content = candidate.content,
                tags = candidate.tags,
                projectRoot = projectRoot,
                sessionId = sessionId,
                sourceMessageIds = candidate.sourceMessageId,
                contentHash = hash,
                createdAt = now,
                updatedAt = now
            )
            val rowId = dao.insertIgnore(entity)
            if (rowId > 0) {
                inserted++
                val stored = entity.copy(id = rowId)
                byTitle[titleKey] = stored
                indexed += stored to tokens
            }
        }
        return inserted
    }

    /**
     * 合并历史重复条目，返回删除条数。
     *
     * 抽取逻辑修好之前落库的重复不会自己消失，进记忆库页时跑一次清掉：
     * 同标题（归一化后）或正文相似度达阈值的只留一条，保留信息量更大的那份，
     * 标签取并集、置顶取或，避免合并丢信息。
     */
    suspend fun dedupeAll(): Int {
        val all = dao.allOnce()
        if (all.size < 2) return 0
        val kept = mutableListOf<Pair<KnowledgeEntryEntity, Set<String>>>()
        var removed = 0
        // 新的优先保留：updatedAt 降序，先到的作为保留项。
        for (entity in all.sortedByDescending { it.updatedAt }) {
            val titleKey = KnowledgeText.normalize(entity.title)
            val tokens = KnowledgeText.tokenize(entity.title + " " + entity.content)
            val dupIndex = kept.indexOfFirst { (other, otherTokens) ->
                KnowledgeText.normalize(other.title) == titleKey ||
                    KnowledgeText.jaccard(tokens, otherTokens) >= SIMILARITY_MERGE
            }
            if (dupIndex < 0) {
                kept += entity to tokens
                continue
            }
            val (other, _) = kept[dupIndex]
            val winner = if (entity.content.length > other.content.length) {
                entity.copy(
                    tags = mergeTags(other.tags, entity.tags),
                    pinned = other.pinned || entity.pinned
                )
            } else {
                other.copy(
                    tags = mergeTags(other.tags, entity.tags),
                    pinned = other.pinned || entity.pinned
                )
            }
            dao.upsert(winner)
            dao.deleteById(if (winner.id == entity.id) other.id else entity.id)
            kept[dupIndex] = winner to KnowledgeText.tokenize(winner.title + " " + winner.content)
            removed++
        }
        if (removed > 0) FileLogger.i("KnowledgeRepository", "dedupeAll: 合并删除 $removed 条重复")
        return removed
    }

    /** 按关键词加权打分召回；返回按分数降序的条目。 */
    suspend fun recall(query: String, projectRoot: String?, limit: Int = RECALL_LIMIT): List<KnowledgeEntry> {
        val queryTokens = KnowledgeText.tokenize(query)
        if (queryTokens.isEmpty()) return emptyList()

        val candidates = dao.candidates(projectRoot, CANDIDATE_LIMIT)
        if (candidates.isEmpty()) return emptyList()

        val scored = candidates.mapNotNull { entity ->
            val titleTokens = KnowledgeText.tokenize(entity.title)
            val tagTokens = KnowledgeText.tokenize(entity.tags)
            val contentTokens = KnowledgeText.tokenize(entity.content)
            var score = 0.0
            for (token in queryTokens) {
                score += when {
                    token in titleTokens -> 2.0
                    token in tagTokens -> 1.5
                    token in contentTokens -> 1.0
                    else -> 0.0
                }
            }
            if (score < RECALL_MIN_SCORE) return@mapNotNull null
            entity to score
        }
            // 同分时短条目优先：长文命中同样多词时信息密度更低。
            .sortedWith(
                compareByDescending<Pair<KnowledgeEntryEntity, Double>> { it.second }
                    .thenBy { it.first.content.length }
            )
            .take(limit)

        if (scored.isEmpty()) return emptyList()
        dao.markRecalled(scored.map { it.first.id }, System.currentTimeMillis())
        return scored.map { it.first.toDomain() }
    }

    /**
     * 组装注入到本轮请求的召回块；无命中返回 null。
     *
     * 输出的是「参考材料」而不是指令，措辞上明确让模型自行判断是否适用，
     * 避免历史结论覆盖当前用户的新要求。
     */
    suspend fun buildRecallBlock(query: String, projectRoot: String?): String? {
        val hits = recall(query, projectRoot)
        if (hits.isEmpty()) return null
        val builder = StringBuilder()
        builder.append("【记忆知识库·自动召回】系统根据你本次提问从历史会话中检索到 ${hits.size} 条相关结论，")
        builder.append("供参考；与当前要求冲突时以当前要求为准。需要更多细节可用 knowledge 工具 search。\n")
        for (hit in hits) {
            val line = "- ${hit.title}：${hit.content.replace("\n", " ").take(200)}\n"
            if (builder.length + line.length > RECALL_BLOCK_MAX_CHARS) break
            builder.append(line)
        }
        return builder.toString().trimEnd()
    }

    private fun mergeTags(a: String, b: String): String =
        (a.split(',') + b.split(','))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")

    private fun KnowledgeEntryEntity.toDomain() = KnowledgeEntry(
        id = id,
        title = title,
        content = content,
        tags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        projectRoot = projectRoot,
        sessionId = sessionId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        hitCount = hitCount,
        pinned = pinned
    )

    private fun Flow<List<KnowledgeEntryEntity>>.mapToDomain(): Flow<List<KnowledgeEntry>> =
        map { list -> list.map { it.toDomain() } }
}
