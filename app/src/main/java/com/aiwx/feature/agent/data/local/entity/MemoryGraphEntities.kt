package com.aiwx.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 记忆图谱节点。
 *
 * 与 `knowledge_entries` 的区别：这里是 Operit 式图谱记忆——节点带重要度/可信度、
 * 可挂标签与有向边、可归属文件夹、可存向量；旧表只存问答文本，靠关键词召回。
 * 旧表数据在 v70 迁移里导入本表（spaceId = [LEGACY_SPACE_ID]），不删旧表以便回滚。
 */
@Entity(
    tableName = "memories",
    indices = [
        Index(value = ["spaceId"]),
        Index(value = ["folderPath"]),
        Index(value = ["title"]),
        Index(value = ["updatedAt"])
    ]
)
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val spaceId: String,
    val title: String,
    val content: String,
    val contentType: String = "text/plain",
    /** 来源：memory_analysis / user_input / legacy_knowledge / merged_from_memory。 */
    val source: String = "unknown",
    /** 可信度 0..1，参与检索打分。 */
    val credibility: Float = 0.5f,
    /** 重要度 0..1，参与检索打分。 */
    val importance: Float = 0.5f,
    val folderPath: String? = null,
    /** 文档节点：外部文档路径与分块索引文件。 */
    val documentPath: String? = null,
    val isDocumentNode: Boolean = false,
    val chunkIndexFilePath: String? = null,
    /** 向量嵌入（FloatArray 序列化），未配置 embedding 时为空。 */
    val embedding: ByteArray? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessedAt: Long
) {
    companion object {
        /** 旧 knowledge_entries 迁移后的归属空间。 */
        const val LEGACY_SPACE_ID = "legacy"
    }
}

/** 记忆标签，parentId 支持层级。 */
@Entity(
    tableName = "memory_tags",
    indices = [Index(value = ["spaceId", "name"], unique = true)]
)
data class MemoryTagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val spaceId: String,
    val name: String,
    val parentId: Long? = null
)

/** 记忆与标签的多对多关联（Room 没有 ObjectBox 的 ToMany，用交叉表）。 */
@Entity(tableName = "memory_tag_cross_ref", primaryKeys = ["memoryId", "tagId"])
data class MemoryTagCrossRef(
    val memoryId: Long,
    val tagId: Long
)

/** 记忆之间的有向边。 */
@Entity(
    tableName = "memory_links",
    indices = [Index(value = ["sourceId"]), Index(value = ["targetId"])]
)
data class MemoryLinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val spaceId: String,
    val sourceId: Long,
    val targetId: Long,
    /** FOLLOWS / CORRECTS / UPDATES / INVOLVES / HAPPENS_AT / PART_OF / ALLIED_WITH / OPPOSES。 */
    val type: String = "related",
    val weight: Float = 1.0f,
    val description: String = ""
)

/** 记忆的任意键值对属性。 */
@Entity(tableName = "memory_properties", indices = [Index(value = ["memoryId"])])
data class MemoryPropertyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryId: Long,
    val key: String,
    val value: String
)

/** 文档节点的内容分块（导入文档时切分）。 */
@Entity(tableName = "memory_chunks", indices = [Index(value = ["memoryId"])])
data class MemoryChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryId: Long,
    val chunkIndex: Int,
    val content: String,
    val embedding: ByteArray? = null
)
