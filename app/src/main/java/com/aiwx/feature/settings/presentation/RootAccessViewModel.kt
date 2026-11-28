package com.aiwx.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiwx.feature.agent.domain.root.RootConsent
import com.aiwx.feature.agent.domain.root.RootConsentStore
import com.aiwx.feature.agent.domain.root.SuRunner
import com.aiwx.feature.settings.data.repository.RootSettings
import com.aiwx.feature.settings.data.repository.RootSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RootAccessState(
    val checking: Boolean = true,
    val available: Boolean = false,
    val consent: RootConsent = RootConsent.UNKNOWN,
    /** 权限范围设置：允许访问其他应用数据 / 跳过逐次确认。 */
    val allowOtherAppsData: Boolean = false,
    val skipConfirmation: Boolean = false,
    /** 最近一次探测的诊断明细（su 路径 + 每次尝试的退出码与输出）。 */
    val diagnosis: String = ""
)

/** 软件权限页的 Root 入口：检测 su 可用性，管理 root 使用授权开关。 */
@HiltViewModel
class RootAccessViewModel @Inject constructor(
    private val suRunner: SuRunner,
    private val consentStore: RootConsentStore,
    private val settingsRepository: RootSettingsRepository
) : ViewModel() {

    private val _state = MutableStateFlow(RootAccessState())
    val state: StateFlow<RootAccessState> = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                _state.update {
                    it.copy(
                        allowOtherAppsData = settings.allowOtherAppsData,
                        skipConfirmation = settings.skipConfirmation
                    )
                }
            }
        }
    }

    fun refresh() {
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            val available = runCatching { suRunner.isAvailable() }.getOrDefault(false)
            _state.update {
                it.copy(
                    checking = false,
                    available = available,
                    consent = consentStore.current(),
                    diagnosis = suRunner.lastDiagnosis
                )
            }
        }
    }

    /** 设置页手动开启 root 权限。 */
    fun grantConsent() {
        consentStore.set(RootConsent.GRANTED)
        _state.update { it.copy(consent = RootConsent.GRANTED) }
    }

    /** 关闭 root 权限：之后所有 root 调用都会被拒绝，直到重新开启。 */
    fun revokeConsent() {
        consentStore.set(RootConsent.DENIED)
        _state.update { it.copy(consent = RootConsent.DENIED) }
    }

    fun setAllowOtherAppsData(value: Boolean) {
        viewModelScope.launch { settingsRepository.setAllowOtherAppsData(value) }
    }

    fun setSkipConfirmation(value: Boolean) {
        viewModelScope.launch { settingsRepository.setSkipConfirmation(value) }
    }
}
