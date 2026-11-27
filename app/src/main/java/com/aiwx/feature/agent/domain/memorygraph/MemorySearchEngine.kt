package com.aiwx.feature.agent.domain.memorygraph

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆混合检索：关键词 + 标签 + 语义 + 图传播，RRF 融合。
 *
 * 与 Operit 的 `MemoryRepository.searchMemories` 对齐：
 * - 每路信号按排名算 `1/(K+rank)`，再乘节点 importance 与权重；
 * - 关键词/标签额外乘覆盖率加成（命中片段越多分越高）；
 * - 图传播取 top10 种子节点，沿边把分数传给邻居；
 * - 最后按 scoreMode 调整三路权重，过滤低于阈值的候选。
 *
 * 全量在内存里打分：记忆量通常几百到几千，比在 SQL 里拼四路 UNION 简单且可解释。
 */
@Singleton
class MemorySearchEngine @Inject constructor(
    private val embeddingService: CloudEmbeddingService
) {

    private companion object {
        const val RRF_K = 60.0
        const val COVERAGE_BONUS = 0.6
        const val RELEVANCE_THRESHOLD = 0.025
        const val GRAPH_SEED_COUNT = 10
        const val GRAPH_BASE_BOOST = 0.03
    }

    private class ScoreParts {
        var keyword = 0.0
        var tag = 0.0
        var semantic = 0.0
        var edge = 0.0
        var total = 0.0
    }

    suspend fun search(
        memories: List<Memory>,
        tagMap: Map<Long, List<String>>,
        edges: List<MemoryEdge>,
        query: String,
        config: MemorySearchConfig,
        cloud: CloudEmbeddingConfig,
        limit: Int = 15
    ): List<MemorySearchHit> {
        if (memories.isEmpty()) return emptyList()
        val tokens = MemoryText.tokenize(query)
        if (tokens.isEmpty()) return emptyList()

        val (keywordMultiplier, semanticMultiplier, edgeMultiplier) = when (config.scoreMode) {
            MemoryScoreMode.BALANCED -> Triple(1.0, 1.0, 1.0)
            MemoryScoreMode.KEYWORD_FIRST -> Triple(1.3, 0.8, 0.9)
            MemoryScoreMode.SEMANTIC_FIRST -> Triple(0.8, 1.3, 1.1)
        }
        val keywordWeight = config.keywordWeight.coerceAtLeast(0f) * keywordMultiplier
        val tagWeight = config.tagWeight.coerceAtLeast(0f) * keywordMultiplier
        val semanticWeight = config.vectorWeight.coerceAtLeast(0f) * semanticMultiplier
        val edgeWeight = config.edgeWeight.coerceAtLeast(0f) * edgeMultiplier

        val parts = HashMap<Long, ScoreParts>(memories.size)

        fun add(id: Long, block: ScoreParts.() -> Unit) {
            val p = parts.getOrPut(id) { ScoreParts() }
            p.block()
        }

        // 1. 标题片段匹配：命中片段数决定排名与覆盖率加成。
        if (keywordWeight > 0.0) {
            val titleMatches = memories.mapNotNull { memory ->
                val matched = tokens.count { memory.title.contains(it, ignoreCase = true) }
                if (matched > 0) memory to matched else null
            }.sortedByDescending { it.second }
            titleMatches.forEachIndexed { index, (memory, matched) ->
                val base = 1.0 / (RRF_K + index + 1)
                val coverage = 1.0 + COVERAGE_BONUS * matched.toDouble() / tokens.size
                val score = base * memory.importance * keywordWeight * coverage
                add(memory.id) {
                    keyword += score
                    total += score
                }
            }
        }

        // 2. 标签片段匹配。
        if (tagWeight > 0.0) {
            val tagMatches = memories.mapNotNull { memory ->
                val tags = tagMap[memory.id].orEmpty()
                if (tags.isEmpty()) return@mapNotNull null
                val matched = tokens.count { token -> tags.any { it.contains(token, ignoreCase = true) } }
                if (matched > 0) memory to matched else null
            }.sortedByDescending { it.second }
            tagMatches.forEachIndexed { index, (memory, matched) ->
                val base = 1.0 / (RRF_K + index + 1)
                val coverage = 1.0 + COVERAGE_BONUS * matched.toDouble() / tokens.size
                val score = base * memory.importance * tagWeight * coverage
                add(memory.id) {
                    tag += score
                    total += score
                }
            }
        }

        // 3. 反向包含：查询里直接出现记忆标题（"长安大学在西安" 命中 "长安大学"）。
        if (keywordWeight > 0.0) {
            val reverseMatches = memories.filter { memory ->
                memory.title.length >= 2 && query.contains(memory.title, ignoreCase = true)
            }
            reverseMatches.forEachIndexed { index, memory ->
                val score = 1.0 / (RRF_K + index + 1) * memory.importance * keywordWeight
                add(memory.id) {
                    keyword += score
                    total += score
                }
            }
        }

        // 4. 语义：只有配置了云 embedding 且节点有向量时才参与。
        if (semanticWeight > 0.0 && cloud.isReady()) {
            val queryVector = embeddingService.embed(cloud, query)
            if (queryVector != null) {
                val semanticMatches = memories.mapNotNull { memory ->
                    val vector = EmbeddingCodec.decode(memory.embedding) ?: return@mapNotNull null
                    val similarity = EmbeddingCodec.cosine(queryVector, vector)
                    if (similarity <= 0f) null else memory to similarity
                }.sortedByDescending { it.second }
                semanticMatches.forEachIndexed { index, (memory, similarity) ->
                    val base = 1.0 / (RRF_K + index + 1)
                    val score = base * memory.importance * semanticWeight * similarity
                    add(memory.id) {
                        semantic += score
                        total += score
                    }
                }
            }
        }

        // 5. 图传播：top10 种子沿出边/入边把分数传给邻居。
        if (edgeWeight > 0.0 && edges.isNotEmpty()) {
            val seeds = parts.entries.sortedByDescending { it.value.total }.take(GRAPH_SEED_COUNT)
            val bySource = edges.groupBy { it.sourceId }
            val byTarget = edges.groupBy { it.targetId }
            val baseBoost = GRAPH_BASE_BOOST * edgeWeight
            seeds.forEach { (seedId, seedParts) ->
                val seedScore = seedParts.total
                bySource[seedId].orEmpty().forEach { link ->
                    val propagated = seedScore * link.weight * edgeWeight + baseBoost
                    add(link.targetId) {
                        this.edge += propagated
                        total += propagated
                    }
                }
                byTarget[seedId].orEmpty().forEach { link ->
                    val propagated = seedScore * link.weight * edgeWeight + baseBoost
                    add(link.sourceId) {
                        this.edge += propagated
                        total += propagated
                    }
                }
            }
        }

        val byId = memories.associateBy { it.id }
        return parts.entries
            .filter { it.value.total >= RELEVANCE_THRESHOLD }
            .sortedWith(
                compareByDescending<Map.Entry<Long, ScoreParts>> { it.value.total }
                    .thenBy { byId[it.key]?.content?.length ?: Int.MAX_VALUE }
            )
            .take(limit)
            .mapNotNull { (id, p) ->
                val memory = byId[id] ?: return@mapNotNull null
                MemorySearchHit(
                    memory = memory,
                    score = p.total,
                    keywordScore = p.keyword,
                    tagScore = p.tag,
                    semanticScore = p.semantic,
                    edgeScore = p.edge
                )
            }
    }
}
