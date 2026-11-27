package com.aiwx.feature.agent.domain.memorygraph

import java.nio.ByteBuffer

/** 记忆空间（领域模型）。 */
data class MemorySpace(
    val id: String,
    val name: String,
    val profileAutoUpdateEnabled: Boolean,
    val profileAutoUpdateLocked: Boolean
)

/** 记忆节点（领域模型）。 */
data class Memory(
    val id: Long,
    val uuid: String,
    val spaceId: String,
    val title: String,
    val content: String,
    val contentType: String,
    val source: String,
    val credibility: Float,
    val importance: Float,
    val folderPath: String?,
    val isDocumentNode: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessedAt: Long,
    val tags: List<String> = emptyList(),
    /** 向量嵌入，未配置云 embedding 时为 null。 */
    val embedding: ByteArray? = null
)

/** 记忆边（领域模型）。 */
data class MemoryEdge(
    val id: Long,
    val sourceId: Long,
    val targetId: Long,
    val type: String,
    val weight: Float,
    val description: String
)

enum class MemoryScoreMode { BALANCED, KEYWORD_FIRST, SEMANTIC_FIRST }

/** 检索配置，对应 Operit 的 MemorySearchConfig。 */
data class MemorySearchConfig(
    val scoreMode: MemoryScoreMode = MemoryScoreMode.BALANCED,
    val keywordWeight: Float = 10.0f,
    val tagWeight: Float = 0.0f,
    val vectorWeight: Float = 0.0f,
    val edgeWeight: Float = 0.4f
)

/** 检索结果：分数 + 分项，供调试面板展示。 */
data class MemorySearchHit(
    val memory: Memory,
    val score: Double,
    val keywordScore: Double = 0.0,
    val tagScore: Double = 0.0,
    val semanticScore: Double = 0.0,
    val edgeScore: Double = 0.0
)

/** 云 embedding 配置。 */
data class CloudEmbeddingConfig(
    val enabled: Boolean = false,
    val endpoint: String = "",
    val apiKey: String = "",
    val model: String = ""
) {
    fun isReady(): Boolean = enabled && endpoint.isNotBlank() && model.isNotBlank()
}

/** LLM 抽取出的实体。 */
data class ParsedEntity(
    val title: String,
    val content: String,
    val tags: List<String>,
    val aliasFor: String?,
    val folderPath: String
)

data class ParsedUpdate(
    val titleToUpdate: String,
    val newContent: String,
    val reason: String,
    val newCredibility: Float?,
    val newImportance: Float?
)

data class ParsedMerge(
    val sourceTitles: List<String>,
    val newTitle: String,
    val newContent: String,
    val newTags: List<String>,
    val folderPath: String,
    val reason: String
)

data class ParsedLink(
    val sourceTitle: String,
    val targetTitle: String,
    val type: String,
    val description: String,
    val weight: Float
)

/** 一次抽取的完整结果，对应 Operit 的 ParsedAnalysis。 */
data class MemoryAnalysis(
    val mainProblem: ParsedEntity? = null,
    val extractedEntities: List<ParsedEntity> = emptyList(),
    val links: List<ParsedLink> = emptyList(),
    val updatedEntities: List<ParsedUpdate> = emptyList(),
    val mergedEntities: List<ParsedMerge> = emptyList(),
    val profileMarkdown: String? = null
) {
    val isEmpty: Boolean
        get() = mainProblem == null && extractedEntities.isEmpty() && links.isEmpty() &&
            updatedEntities.isEmpty() && mergedEntities.isEmpty() && profileMarkdown == null
}

/** FloatArray <-> ByteArray，供 Room 的 BLOB 列存取向量。 */
internal object EmbeddingCodec {
    fun encode(vector: FloatArray?): ByteArray? {
        if (vector == null || vector.isEmpty()) return null
        val buffer = ByteBuffer.allocate(vector.size * 4)
        vector.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    fun decode(bytes: ByteArray?): FloatArray? {
        if (bytes == null || bytes.size < 4 || bytes.size % 4 != 0) return null
        val buffer = ByteBuffer.wrap(bytes)
        return FloatArray(bytes.size / 4) { buffer.getFloat() }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na <= 0.0 || nb <= 0.0) return 0f
        return (dot / (Math.sqrt(na) * Math.sqrt(nb))).toFloat()
    }
}
