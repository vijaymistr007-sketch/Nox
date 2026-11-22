package com.nox.feature.agent.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.nox.feature.agent.data.local.dao.AgentMessageDao
import com.nox.feature.agent.data.local.dao.ChatSessionDao
import com.nox.feature.agent.data.local.dao.CheckpointDao
import com.nox.feature.agent.data.local.dao.KnowledgeEntryDao
import com.nox.feature.agent.data.local.dao.LlmCallRecordDao
import com.nox.feature.agent.data.local.dao.MemoryCandidateDao
import com.nox.feature.agent.data.local.dao.MemoryChunkDao
import com.nox.feature.agent.data.local.dao.MemoryDao
import com.nox.feature.agent.data.local.dao.MemoryLinkDao
import com.nox.feature.agent.data.local.dao.MemorySettingsDao
import com.nox.feature.agent.data.local.dao.MemorySpaceDao
import com.nox.feature.agent.data.local.dao.MemoryTagDao
import com.nox.feature.agent.data.local.dao.RootGrantDao
import com.nox.feature.agent.data.local.dao.TodoItemDao
import com.nox.feature.agent.data.local.entity.AgentMessageEntity
import com.nox.feature.agent.data.local.entity.ChatSessionEntity
import com.nox.feature.agent.data.local.entity.CheckpointEntity
import com.nox.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.nox.feature.agent.data.local.entity.KnowledgeEntryEntity
import com.nox.feature.agent.data.local.entity.LlmCallRecordEntity
import com.nox.feature.agent.data.local.entity.MemoryAutoSaveCandidateEntity
import com.nox.feature.agent.data.local.entity.MemoryChunkEntity
import com.nox.feature.agent.data.local.entity.MemoryEntity
import com.nox.feature.agent.data.local.entity.MemoryExtractionSettingsEntity
import com.nox.feature.agent.data.local.entity.MemoryLinkEntity
import com.nox.feature.agent.data.local.entity.MemoryPropertyEntity
import com.nox.feature.agent.data.local.entity.MemorySearchSettingsEntity
import com.nox.feature.agent.data.local.entity.MemorySpaceEntity
import com.nox.feature.agent.data.local.entity.MemoryTagCrossRef
import com.nox.feature.agent.data.local.entity.MemoryTagEntity
import com.nox.feature.agent.data.local.entity.RootGrantEntity
import com.nox.feature.agent.data.local.entity.TodoItemEntity
import com.nox.feature.backup.data.local.dao.BackupTargetDao
import com.nox.feature.backup.data.local.entity.BackupTargetEntity
import com.nox.feature.settings.data.local.dao.AIProviderDao
import com.nox.feature.settings.data.local.entity.AIProviderEntity
import com.nox.feature.workspace.data.local.dao.RemoteConnectionDao
import com.nox.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.nox.feature.workspace.data.local.entity.RemoteMountEntity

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
        const val SCHEMA_VERSION = 70

        /** 数据库文件名（落在 `databases/` 下，另有 Room 默认 WAL 模式产生的 `-wal`/`-shm`）。 */
        const val DATABASE_NAME = "nox_agent_db"
    }
}
