package com.aiwx.feature.agent.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiwx.feature.agent.data.local.dao.AgentMessageDao
import com.aiwx.feature.agent.domain.knowledge.KnowledgeEntry
import com.aiwx.feature.agent.domain.knowledge.KnowledgeRepository
import com.aiwx.feature.agent.domain.model.AgentMessage
import com.aiwx.feature.agent.domain.session.SessionUseCase
import com.aiwx.feature.workspace.data.repository.WorkspaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 记忆库的查看范围：全部 / 仅全局 / 某个项目区。 */
sealed interface ProjectFilter {
    data object All : ProjectFilter
    data object Global : ProjectFilter
    data class Project(val path: String) : ProjectFilter
}

/**
 * 记忆知识库页：浏览、搜索、编辑、删除、置顶，以及手动触发一次当前会话抽取。
 *
 * 列表走 Flow 直连 Room，增删改后无需手动刷新；抽取是显式动作，结果用 [message] 回显。
 * 侧边栏按项目区过滤，避免多个工作区的记忆混在一起。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class KnowledgeViewModel @Inject constructor(
    private val repository: KnowledgeRepository,
    private val agentMessageDao: AgentMessageDao,
    private val sessionUseCase: SessionUseCase,
    private val workspaceRepository: WorkspaceRepository
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _projectRoot = MutableStateFlow<String?>(null)
    val projectRoot: StateFlow<String?> = _projectRoot.asStateFlow()

    private val _filter = MutableStateFlow<ProjectFilter>(ProjectFilter.All)
    val filter: StateFlow<ProjectFilter> = _filter.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 所有出现过的项目区，供侧边栏列出。 */
    val projects: StateFlow<List<String>> = repository.observeProjectRoots()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val entries: StateFlow<List<KnowledgeEntry>> =
        combine(_query, _projectRoot, _filter) { query, root, filter -> Triple(query, root, filter) }
            .flatMapLatest { (query, root, filter) ->
                when {
                    // 搜索时跨全部范围找，避免「明明有却搜不到」。
                    query.isNotBlank() -> repository.search(query, root)
                    filter is ProjectFilter.Global -> repository.observeGlobal()
                    filter is ProjectFilter.Project -> repository.observeByProject(filter.path)
                    else -> repository.observeForProject(root)
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { workspaceRepository.currentPath() }
            _projectRoot.value = path.takeIf { it.isNotBlank() }
        }
        // 历史重复清理：抽取去重修好之前落库的重复不会自己消失，进程内首次进页跑一次。
        if (dedupeDone.compareAndSet(false, true)) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { repository.dedupeAll() }
                    .onFailure { com.aiwx.core.util.FileLogger.e("KnowledgeViewModel", "dedupeAll 失败", it) }
            }
        }
    }

    private companion object {
        /** 进程内只清一次：每次进页全表 O(n²) 比较没必要。 */
        val dedupeDone = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    fun setQuery(value: String) {
        _query.value = value
    }

    fun setFilter(value: ProjectFilter) {
        _filter.value = value
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.delete(id) }
        }
    }

    fun deleteAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.deleteAll() }
            _message.value = "已清空知识库"
        }
    }

    fun setPinned(id: Long, pinned: Boolean) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.setPinned(id, pinned) }
        }
    }

    /**
     * 保存条目。[projectRoot] 显式传入：编辑时允许改归属项目区，
     * 不传则落到当前查看范围对应的项目。
     */
    fun save(
        id: Long?,
        title: String,
        content: String,
        tags: String,
        projectRoot: String? = null,
        onResult: (Boolean) -> Unit
    ) {
        if (content.isBlank()) {
            onResult(false)
            return
        }
        val targetRoot = projectRoot ?: when (val f = _filter.value) {
            is ProjectFilter.Project -> f.path
            is ProjectFilter.Global -> null
            ProjectFilter.All -> _projectRoot.value
        }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository.save(
                    id = id,
                    title = title,
                    content = content,
                    tags = tags,
                    projectRoot = targetRoot
                )
            }
            onResult(ok)
        }
    }

    /** 手动从指定会话抽取一次；返回新增条数。 */
    fun extractFromSession(sessionId: String, onDone: (Int) -> Unit) {
        if (sessionId.isBlank()) {
            onDone(0)
            return
        }
        viewModelScope.launch {
            _busy.value = true
            val added = withContext(Dispatchers.IO) {
                runCatching {
                    val session = sessionUseCase.getSessionById(sessionId)
                    val messages = agentMessageDao.getMessagesBySessionOnce(sessionId)
                    repository.extractAndStore(
                        sessionId = sessionId,
                        projectRoot = session?.workspacePath?.takeIf { it.isNotBlank() },
                        messages = messages.mapNotNull { entity ->
                            when (entity.role.uppercase()) {
                                "USER" -> AgentMessage.UserMessage(id = entity.id, content = entity.content)
                                "ASSISTANT" -> AgentMessage.AssistantMessage(id = entity.id, content = entity.content)
                                else -> null
                            }
                        }
                    )
                }.onFailure {
                    com.aiwx.core.util.FileLogger.e("KnowledgeViewModel", "extractFromSession 失败", it)
                }.getOrDefault(0)
            }
            _busy.value = false
            _message.value = if (added > 0) "已提取 $added 条新知识" else "没有新的可提取内容"
            onDone(added)
        }
    }
}
