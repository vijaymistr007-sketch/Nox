package com.aiwx.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 记忆空间：一个独立的记忆库。
 *
 * 与 Operit 的 MemorySpace 对齐——每个空间有自己的节点、标签、边、检索权重和
 * Markdown 用户资料；角色/会话可绑定不同空间，互不污染。
 */
@Entity(tableName = "memory_spaces")
data class MemorySpaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** 是否允许 LLM 自动维护 profile_markdown。 */
    val profileAutoUpdateEnabled: Boolean = true,
    /** 锁定后即使开关打开也不再自动改资料。 */
    val profileAutoUpdateLocked: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
) {
    companion object {
        const val DEFAULT_SPACE_ID = "default"
        const val DEFAULT_SPACE_NAME = "默认记忆空间"
    }
}

/** 每个记忆空间一份检索与自动保存设置。 */
@Entity(tableName = "memory_search_settings")
data class MemorySearchSettingsEntity(
    @PrimaryKey val spaceId: String,
    /** BALANCED / KEYWORD_FIRST / SEMANTIC_FIRST。 */
    val scoreMode: String = "BALANCED",
    val keywordWeight: Float = 10.0f,
    val tagWeight: Float = 0.0f,
    val vectorWeight: Float = 0.0f,
    val edgeWeight: Float = 0.4f,
    /** 自动保存间隔，1..30 分钟；默认 10 分钟，避免频繁抽取把琐碎内容入库。 */
    val autoSaveIntervalMinutes: Int = 10,
    /** 用户自定义提取规则，注入抽取提示词。 */
    val customRules: String = "",
    val cloudEmbeddingEnabled: Boolean = false,
    val cloudEmbeddingEndpoint: String = "",
    val cloudEmbeddingApiKey: String = "",
    val cloudEmbeddingModel: String = ""
)

/**
 * 记忆抽取模型选择（全局一份）。
 *
 * [followChatModel] 为 true 时用会话当前 provider/model；否则用 [providerId] + [model]。
 */
@Entity(tableName = "memory_extraction_settings")
data class MemoryExtractionSettingsEntity(
    @PrimaryKey val id: Int = 0,
    val followChatModel: Boolean = true,
    val providerId: String = "",
    val model: String = ""
)
