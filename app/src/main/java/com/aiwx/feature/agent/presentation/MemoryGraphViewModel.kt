package com.aiwx.feature.agent.presentation

import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.local.entity.MemoryExtractionSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemorySearchSettingsEntity
import com.aiwx.feature.agent.data.local.entity.MemorySpaceEntity
import com.aiwx.feature.agent.domain.memorygraph.Memory
import com.aiwx.feature.agent.domain.memorygraph.MemoryAutoSaveScheduler
import com.aiwx.feature.agent.domain.memorygraph.MemoryEdge
import com.aiwx.feature.agent.domain.memorygraph.MemoryGraphRepository
import com.aiwx.feature.agent.domain.memorygraph.MemoryScoreMode
import com.aiwx.feature.agent.domain.memorygraph.MemorySearchHit
import com.aiwx.feature.agent.domain.memorygraph.MemorySpace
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

/**
 * 记忆图谱页：空间切换、文件夹过滤、搜索、编辑、设置、手动抽取。
 *
 * 列表直连 Room Flow，增删改后自动刷新；搜索走混合检索（关键词/标签/语义/图传播）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MemoryGraphViewModel @Inject constructor(
    private val repository: MemoryGraphRepository,
    private val scheduler: MemoryAutoSaveScheduler
) : ViewModel() {

    private val _spaceId = MutableStateFlow(MemorySpaceEntity.DEFAULT_SPACE_ID)
    val spaceId: StateFlow<String> = _spaceId.asStateFlow()

    private val _folder = MutableStateFlow<String?>(null)
    val folder: StateFlow<String?> = _folder.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _searchHits = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    val searchHits: StateFlow<List<MemorySearchHit>> = _searchHits.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /**
     * 力导向布局结果缓存（内存态，不落库）：key = 空间+节点集+画布+seed。
     * 节点多时一次布局要算几秒，重复进出页面每次都重算既卡又跳（先环形再力导向闪两下）；
     * 命中缓存直接稳定落图，只有节点集或画布变了才重算。
     */
    private val layoutCache = HashMap<String, Map<Long, Offset>>()

    fun cachedLayout(key: String): Map<Long, Offset>? =
        synchronized(layoutCache) { layoutCache[key] }

    fun storeLayout(key: String, positions: Map<Long, Offset>) {
        synchronized(layoutCache) {
            // 只保留最近 8 份，够覆盖当前空间与回退空间，避免无限增长。
            if (layoutCache.size >= 8) layoutCache.remove(layoutCache.keys.first())
            layoutCache[key] = positions
        }
    }

    val spaces: StateFlow<List<MemorySpace>> = repository.observeSpaces()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folders: StateFlow<List<String>> = _spaceId
        .flatMapLatest { repository.observeFolders(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val memories: StateFlow<List<Memory>> = combine(_spaceId, _folder) { space, folder ->
        space to folder
    }.flatMapLatest { (space, folder) ->
        repository.observeMemories(space, folder)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val edges: StateFlow<List<MemoryEdge>> = _spaceId
        .flatMapLatest { repository.observeEdges(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val searchSettings: StateFlow<MemorySearchSettingsEntity?> = _spaceId
        .flatMapLatest { repository.observeSearchSettings(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val extractionSettings: StateFlow<MemoryExtractionSettingsEntity?> =
        repository.observeExtractionSettings()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.ensureDefaultSpace() }
                .onFailure { FileLogger.e("MemoryGraphVM", "初始化默认空间失败", it) }
        }
    }

    fun setSpace(id: String) {
        _spaceId.value = id
        _folder.value = null
        _searchHits.value = emptyList()
    }

    fun setFolder(path: String?) {
        _folder.value = path
    }

    fun setQuery(value: String) {
        _query.value = value
        if (value.isBlank()) {
            _searchHits.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.search(_spaceId.value, value, _folder.value, limit = 30)
            }.onSuccess { _searchHits.value = it }
                .onFailure { FileLogger.e("MemoryGraphVM", "搜索失败", it) }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun createSpace(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val id = repository.createSpace(name)
            _spaceId.value = id
            _message.value = "已创建记忆空间"
        }
    }

    fun deleteSpace(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSpace(id)
            if (_spaceId.value == id) _spaceId.value = MemorySpaceEntity.DEFAULT_SPACE_ID
            _message.value = "已删除记忆空间"
        }
    }

    fun save(
        id: Long?,
        title: String,
        content: String,
        tags: List<String>,
        folderPath: String?,
        onDone: (Boolean) -> Unit
    ) {
        if (content.isBlank()) {
            onDone(false)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                if (id == null) {
                    repository.save(
                        spaceId = _spaceId.value,
                        title = title.ifBlank { content.take(24) },
                        content = content,
                        tags = tags,
                        folderPath = folderPath
                    ) > 0
                } else {
                    repository.update(
                        id = id,
                        title = title.ifBlank { content.take(24) },
                        content = content,
                        tags = tags,
                        folderPath = folderPath
                    )
                }
            }.getOrDefault(false)
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { repository.delete(id) }
    }

    fun saveSearchSettings(entity: MemorySearchSettingsEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveSearchSettings(entity)
            _message.value = "检索设置已保存"
        }
    }

    fun saveExtractionSettings(entity: MemoryExtractionSettingsEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveExtractionSettings(entity)
            _message.value = "抽取模型设置已保存"
        }
    }

    fun setProfileAutoUpdate(enabled: Boolean, locked: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setProfileAutoUpdate(_spaceId.value, enabled, locked)
        }
    }

    /** 手动触发一次自动保存轮次（调试/立即沉淀用）。 */
    fun extractNow() {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            runCatching { scheduler.runOnce() }
                .onFailure { FileLogger.e("MemoryGraphVM", "手动抽取失败", it) }
            _busy.value = false
            _message.value = "已触发一次记忆抽取"
        }
    }

    /** 清理低价值记忆（低重要度 + 长期未访问），减少节点数量与连线。 */
    fun pruneLowValue() {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            val removed = runCatching { repository.pruneLowValue(_spaceId.value) }
                .onFailure { FileLogger.e("MemoryGraphVM", "清理低价值记忆失败", it) }
                .getOrDefault(0)
            _busy.value = false
            _message.value = "已清理 $removed 条低价值记忆"
        }
    }

    fun scoreModeLabel(mode: String): String = when (mode) {
        MemoryScoreMode.KEYWORD_FIRST.name -> "关键词优先"
        MemoryScoreMode.SEMANTIC_FIRST.name -> "语义优先"
        else -> "均衡"
    }
}
