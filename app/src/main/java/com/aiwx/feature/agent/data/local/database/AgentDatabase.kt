package com.aiwx.feature.agent.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.aiwx.feature.agent.data.local.dao.AgentMessageDao
import com.aiwx.feature.agent.data.local.dao.ChatSessionDao
import com.aiwx.feature.agent.data.local.dao.CheckpointDao
import com.aiwx.feature.agent.data.local.dao.KnowledgeEntryDao
import com.aiwx.feature.agent.data.local.dao.LlmCallRecordDao
import com.aiwx.feature.agent.data.local.dao.MemoryCandidateDao
import com.aiwx.feature.agent.data.local.dao.MemoryChunkDao
import com.aiwx.feature.agent.data.local.dao.MemoryDao
import com.aiwx.feature.agent.data.local.dao.MemoryLinkDao
import com.aiwx.feature.agent.data.local.dao.MemorySettingsDao
import com.aiwx.feature.agent.data.local.dao.MemorySpaceDao
import com.aiwx.feature.agent.data.local.dao.MemoryTagDao
import com.aiwx.feature.agent.data.local.dao.RootGrantDao
import com.aiwx.feature.agent.data.local.dao.TodoItemDao
import com.aiwx.feature.agent.data.local.entity.AgentMessageEntity
import com.aiwx.feature.agent.data.local.entity.ChatSessionEntity
import com.aiwx.feature.agent.data.local.entity.CheckpointEntity
import com.aiwx.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.aiwx.feature.agent.data.local.entity.KnowledgeEntryEntity
import com.aiwx.feature.agent.data.local.entity.LlmCallRecordEntity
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
import com.aiwx.feature.agent.data.local.entity.RootGrantEntity
import com.aiwx.feature.agent.data.local.entity.TodoItemEntity
import com.aiwx.feature.backup.data.local.dao.BackupTargetDao
import com.aiwx.feature.backup.data.local.entity.BackupTargetEntity
import com.aiwx.feature.settings.data.local.dao.AIProviderDao
import com.aiwx.feature.settings.data.local.entity.AIProviderEntity
import com.aiwx.feature.workspace.data.local.dao.RemoteConnectionDao
import com.aiwx.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.aiwx.feature.workspace.data.local.entity.RemoteMountEntity

@Database(
    entities = [AgentMessageEntity::class, ChatSessionEntity::class, AIProviderEntity::class, RemoteConnectionEntity::class, RemoteMountEntity::class, TodoItemEntity::class, CheckpointEntity::class, CheckpointFileSnapshotEntity::class, LlmCallRecordEntity::class, BackupTargetEntity::class, RootGrantEntity::class, KnowledgeEntryEntity::class, MemorySpaceEntity::class, MemoryEntity::class, MemoryTagEntity::class, MemoryTagCrossRef::class, MemoryLinkEntity::class, MemoryPropertyEntity::class, MemoryChunkEntity::class, MemoryAutoSaveCandidateEntity::class, MemorySearchSettingsEntity::class, MemoryExtractionSettingsEntity::class],
    version = AgentDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentMessageDao(): AgentMessageDao
    abstract fun chatSessionDao(): ChatSessionDao
    abstract fun aiProviderDao(): AIProviderDao
    abstract fun remoteConnectionDao(): RemoteConnectionDao
    abstract fun todoItemDao(): TodoItemDao
    abstract fun checkpointDao(): CheckpointDao
    abstract fun llmCallRecordDao(): LlmCallRecordDao
    abstract fun backupTargetDao(): BackupTargetDao
    abstract fun rootGrantDao(): RootGrantDao
    abstract fun knowledgeEntryDao(): KnowledgeEntryDao
    abstract fun memorySpaceDao(): MemorySpaceDao
    abstract fun memoryDao(): MemoryDao
    abstract fun memoryTagDao(): MemoryTagDao
    abstract fun memoryLinkDao(): MemoryLinkDao
    abstract fun memoryChunkDao(): MemoryChunkDao
    abstract fun memoryCandidateDao(): MemoryCandidateDao
    abstract fun memorySettingsDao(): MemorySettingsDao

    companion object {
        const val SCHEMA_VERSION = 71

        /** 数据库文件名（落在 `databases/` 下，另有 Room 默认 WAL 模式产生的 `-wal`/`-shm`）。 */
        const val DATABASE_NAME = "aiwx_agent_db"
    }
}
