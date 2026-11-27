package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.domain.provider.AIProvider
import com.aiwx.feature.agent.domain.provider.ProviderInstanceFactory
import com.aiwx.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aiwx.feature.settings.domain.model.AIProviderConfig
import com.aiwx.feature.settings.domain.repository.AIProviderRepository
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 解析记忆抽取用的 provider。
 *
 * 两种模式（对应设置里的切换）：
 * - 跟随当前：用「新会话默认模型」；没配就取第一个启用且有 Key 的供应商；
 * - 指定模型：用设置里存的 providerId + model。
 *
 * 与聊天 provider 分开实例，避免抽取调用污染主对话的 Key 粘性与日志。
 */
@Singleton
class MemoryExtractionProviderResolver @Inject constructor(
    private val repository: MemoryGraphRepository,
    private val aiProviderRepository: AIProviderRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val providerFactory: ProviderInstanceFactory
) {

    private companion object {
        const val TAG = "MemoryProviderResolver"
    }

    suspend fun resolve(scopeId: String): AIProvider? {
        val settings = repository.extractionSettings()
        val config = if (settings.followChatModel) {
            val providerId = defaultModelSettingsRepository.getDefaultProviderId()
            val model = defaultModelSettingsRepository.getDefaultModel()
            val preferred = providerId.takeIf { it.isNotBlank() }
                ?.let { aiProviderRepository.getProviderById(it) }
            (preferred ?: firstEnabled())?.withModel(model)
        } else {
            aiProviderRepository.getProviderById(settings.providerId)?.withModel(settings.model)
        }
        if (config == null || !config.isEnabled || !config.hasUsableApiKey) {
            FileLogger.w(TAG, "没有可用的抽取 provider（followChat=${settings.followChatModel}）")
            return null
        }
        return runCatching { providerFactory.create(config, scopeId) }
            .onFailure { FileLogger.e(TAG, "创建抽取 provider 失败", it) }
            .getOrNull()
    }

    private suspend fun firstEnabled(): AIProviderConfig? =
        aiProviderRepository.getAllProviders().firstOrNull()
            ?.firstOrNull { it.isEnabled && it.hasUsableApiKey }

    private fun AIProviderConfig.withModel(model: String): AIProviderConfig =
        if (model.isBlank()) this else copy(selectedModel = model)
}
