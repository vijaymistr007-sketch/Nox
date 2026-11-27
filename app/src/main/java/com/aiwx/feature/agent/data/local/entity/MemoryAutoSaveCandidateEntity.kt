package com.aiwx.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 自动保存候选：对话里待抽取的消息。
 *
 * 不在每轮结束时立刻调模型，而是先落候选，由调度器按空间间隔批量抽取——
 * 这样短会话不会为一句寒暄付一次抽取调用，长会话也不会漏。
 */
@Entity(
    tableName = "memory_auto_save_candidates",
    indices = [Index(value = ["spaceId", "status"]), Index(value = ["chatId"])]
)
data class MemoryAutoSaveCandidateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val spaceId: String,
    val chatId: String,
    val messageId: String,
    val content: String,
    /** pending / done / failed。 */
    val status: String = STATUS_PENDING,
    val createdAt: Long
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_DONE = "done"
        const val STATUS_FAILED = "failed"
    }
}
