package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.local.dao.AgentMessageDao
import com.aiwx.feature.agent.data.local.entity.MemoryAutoSaveCandidateEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆自动保存调度器（对齐 Operit 的 MemoryAutoSaveScheduler）。
 *
 * 对话结束时只把消息投进候选表，不立刻调模型；调度器每分钟 tick 一次，
 * 按空间间隔（1..30 分钟）检查候选，累计 ≥[MIN_CANDIDATES] 条才真正抽取。
 * 这样寒暄不会为一句"你好"付一次抽取调用，长会话也不会漏。
 */
@Singleton
class MemoryAutoSaveScheduler @Inject constructor(
    private val repository: MemoryGraphRepository,
    private val extractor: MemoryExtractor,
    private val applier: MemoryAnalysisApplier,
    private val providerResolver: MemoryExtractionProviderResolver,
    private val agentMessageDao: AgentMessageDao
) {

    private companion object {
        const val TAG = "MemoryAutoSave"
        const val TICK_MS = 60_000L
        /**
         * 攒够多少条候选才调一次模型。
         *
         * 之前是 1（每轮对话都抽），结果琐碎内容全入库、记忆数量膨胀。
         * 现在攒到 4 条再抽，寒暄和单轮小修不会单独触发一次抽取。
         */
        const val MIN_CANDIDATES = 4
        const val MAX_MESSAGES = 10
        const val MAX_CANDIDATES_PER_RUN = 8
        const val MAX_CANDIDATES_PER_CHAT = 8
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private val running = AtomicBoolean(false)
    private val nextRunAt = ConcurrentHashMap<String, Long>()

    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            FileLogger.i(TAG, "记忆自动保存轮询器已启动")
            while (isActive) {
                delay(TICK_MS)
                runCatching { runOnce() }
                    .onFailure { FileLogger.e(TAG, "自动保存轮次失败", it) }
            }
        }
    }

    /**
     * 跑一轮抽取。[force] 为 true 时跳过间隔限制——对话刚结束时调用，
     * 让记忆实时落库，而不是等下一个 5 分钟窗口。
     */
    suspend fun runOnce(force: Boolean = false) {
        if (!running.compareAndSet(false, true)) return
        try {
            repository.ensureDefaultSpace()
            val spaces = repository.spacesOnce()
            val now = System.currentTimeMillis()
            for (space in spaces) {
                val settings = repository.searchSettingsEntity(space.id)
                val intervalMs = settings.autoSaveIntervalMinutes.coerceIn(1, 30) * 60_000L
                val next = nextRunAt.getOrPut(space.id) { now + intervalMs }
                if (!force && now < next) continue

                val pending = repository.pendingCandidates(space.id)
                FileLogger.i(TAG, "tick space=${space.id} pending=${pending.size} interval=${intervalMs / 60_000}min")
                if (pending.size < MIN_CANDIDATES) {
                    nextRunAt[space.id] = now + intervalMs
                    continue
                }

                val provider = providerResolver.resolve("memory-auto-save-${space.id}")
                if (provider == null) {
                    nextRunAt[space.id] = now + intervalMs
                    continue
                }

                val profile = repository.loadProfile(space.id)
                val profileEnabled = space.profileAutoUpdateEnabled && !space.profileAutoUpdateLocked
                val folders = repository.foldersOnce(space.id)
                val byChat = pending
                    .take(MAX_CANDIDATES_PER_RUN)
                    .groupBy { it.chatId }
                    .mapValues { (_, list) -> list.take(MAX_CANDIDATES_PER_CHAT) }

                var extracted = 0
                for ((chatId, candidates) in byChat) {
                    runCatching {
                        extracted += processChat(
                            spaceId = space.id,
                            chatId = chatId,
                            candidates = candidates,
                            provider = provider,
                            profile = profile,
                            profileEnabled = profileEnabled,
                            folders = folders,
                            customRules = settings.customRules
                        )
                    }.onFailure {
                        FileLogger.e(TAG, "处理会话 $chatId 失败", it)
                        repository.markCandidates(
                            candidates.map { it.id },
                            MemoryAutoSaveCandidateEntity.STATUS_FAILED
                        )
                    }
                }
                nextRunAt[space.id] = now + intervalMs
                repository.clearDoneCandidates(space.id)
                if (extracted > 0) {
                    FileLogger.i(TAG, "空间 ${space.id} 本轮沉淀 $extracted 个节点")
                }
            }
        } finally {
            running.set(false)
        }
    }

    private suspend fun processChat(
        spaceId: String,
        chatId: String,
        candidates: List<MemoryAutoSaveCandidateEntity>,
        provider: com.aiwx.feature.agent.domain.provider.AIProvider,
        profile: String,
        profileEnabled: Boolean,
        folders: List<String>,
        customRules: String
    ): Int {
        val messages = agentMessageDao.getMessagesBySessionOnce(chatId)
        if (messages.isEmpty()) {
            repository.markCandidates(candidates.map { it.id }, MemoryAutoSaveCandidateEntity.STATUS_DONE)
            return 0
        }
        val query = messages.lastOrNull { it.role.equals("USER", ignoreCase = true) }?.content
            ?: return 0
        val solution = messages.lastOrNull { it.role.equals("ASSISTANT", ignoreCase = true) }?.content
            ?: return 0
        val history = messages.takeLast(MAX_MESSAGES).map { it.role to it.content }
        val hits = repository.search(spaceId, query, limit = 15)
        val analysis = extractor.extract(
            provider = provider,
            query = query,
            solution = solution,
            history = history,
            candidates = hits.map { it.memory },
            folders = folders,
            profile = profile,
            profileUpdateEnabled = profileEnabled,
            customRules = customRules
        )
        val applied = applier.apply(spaceId, analysis, profileEnabled)
        repository.markCandidates(candidates.map { it.id }, MemoryAutoSaveCandidateEntity.STATUS_DONE)
        return applied
    }
}
