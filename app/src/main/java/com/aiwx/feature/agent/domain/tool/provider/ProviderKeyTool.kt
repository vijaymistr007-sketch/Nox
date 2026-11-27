package com.aiwx.feature.agent.domain.tool.provider

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.domain.model.AgentContext
import com.aiwx.feature.agent.domain.tool.AbstractContextualTool
import com.aiwx.feature.agent.domain.tool.ParameterType
import com.aiwx.feature.agent.domain.tool.ToolCapability
import com.aiwx.feature.agent.domain.tool.ToolParameter
import com.aiwx.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiwx.feature.agent.domain.tool.ToolResult
import com.aiwx.feature.settings.data.remote.ModelApiService
import com.aiwx.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aiwx.feature.settings.domain.model.AIProviderConfig
import com.aiwx.feature.settings.domain.repository.AIProviderRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * 供应商凭据工具：直接返回解密后的 API Key / Base URL / 模型名。
 *
 * 数据库里的 `apiKeys` 是 AIWXENC1 加密串，模型自己读库只会看到密文，进而跑去反编译 APK 找解密实现。
 * 这个工具把「读凭据」变成一次工具调用，模型不需要碰数据库，也不需要知道加密格式。
 *
 * 另外回答两类自省问题：
 * - 配了多少个供应商、各有多少 Key、哪个是本会话正在用的（`current` 字段）；
 * - `test=true` 时对指定供应商/模型发一条极短请求，直接给出连通性、耗时与失败原因。
 */
class ProviderKeyTool @Inject constructor(
    private val aiProviderRepository: AIProviderRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val modelApiService: ModelApiService
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "ProviderKeyTool"
    }

    override val name = "provider_key"
    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_AGENT_CONFIG, ToolCapability.NETWORK_WRITE)

    override val description =
        "读取当前供应商清单与 API Key、Base URL、模型名，并可用最小请求测试连通性。" +
            "需要调用模型接口、跑 CLI（claude/openai 等）、查余额，或想确认「我现在用的是哪个供应商和模型」时用它。" +
            "数据库里的 Key 是加密的（AIWXENC1），不要直接读数据库或反编译 APK 找解密实现——本工具返回的就是明文。" +
            "容器环境变量 AIWX_PROVIDER_API_KEY 也指向同一个 Key。"

    override val parameters: Map<String, ToolParameter> = mapOf(
        "provider" to ToolParameter(
            name = "provider",
            type = ParameterType.STRING,
            description = "供应商名称或 id；留空返回全部供应商清单（含各自 Key 数量）",
            required = false
        ),
        "test" to ToolParameter(
            name = "test",
            type = ParameterType.BOOLEAN,
            description = "传 true 时对该供应商（及 model 指定的模型）发一条极短请求，返回可用性、耗时与错误详情",
            required = false
        ),
        "model" to ToolParameter(
            name = "model",
            type = ParameterType.STRING,
            description = "测试用的模型名；留空用该供应商当前选中的模型",
            required = false
        )
    )

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult {
        return try {
            val providers = aiProviderRepository.getAllProviders().first()
            val target = args["provider"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() }
            val shouldTest = args["test"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
            val requestedModel = args["model"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() }

            // 不传 provider 时列出全部供应商，而不是只报第一个——
            // 用户配了多个供应商时，只返回第一个会被误读成「只有一个」。
            if (target == null) {
                val current = currentProviderAndModel(context, providers)
                // 当前会话在用的供应商排最前：模型常常只看列表首项就下结论，
                // 按 sortOrder 排会让它误以为「第一个」就是自己。
                val ordered = providers.sortedByDescending { if (it.id == current.first) 1 else 0 }
                val list = buildJsonArray {
                    ordered.forEach { p ->
                        add(buildJsonObject {
                            put("name", p.name)
                            put("id", p.id)
                            put("type", p.type.name)
                            put("baseUrl", p.effectiveBaseUrl(p.firstUsableApiKey))
                            put("model", p.effectiveModel)
                            put("keyCount", p.apiKeys.count { it.value.isNotBlank() })
                            put("multiKeyEnabled", p.multiKeyEnabled)
                            put("enabled", p.isEnabled)
                            put("hasUsableKey", p.hasUsableApiKey)
                            put("current", p.id == current.first)
                        })
                    }
                }
                val currentProvider = providers.firstOrNull { it.id == current.first }
                return ToolResult.Success(buildJsonObject {
                    put("count", providers.size)
                    put("enabledCount", providers.count { it.isEnabled })
                    put("usableCount", providers.count { it.isEnabled && it.hasUsableApiKey })
                    put("currentProviderId", current.first.orEmpty())
                    put("currentProviderName", current.second ?: "")
                    put("currentModel", current.third.orEmpty())
                    currentProvider?.let { p ->
                        put("currentProvider", buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("type", p.type.name)
                            put("baseUrl", p.effectiveBaseUrl(p.firstUsableApiKey))
                            put("model", current.third ?: p.effectiveModel)
                            put("keyCount", p.apiKeys.count { it.value.isNotBlank() })
                        })
                    }
                    put("providers", list)
                })
            }

            val provider = providers.firstOrNull {
                it.id == target || it.name.equals(target, ignoreCase = true)
            } ?: return ToolResult.Error("找不到供应商：$target", "PROVIDER_NOT_FOUND")

            val key = provider.firstUsableApiKey
            if (key.isBlank()) {
                return ToolResult.Error("「${provider.name}」没有可用的 Key", "NO_API_KEY")
            }
            val model = requestedModel ?: provider.effectiveModel
            val configuredKeys = provider.apiKeys.count { it.value.isNotBlank() }

            val testResult = if (shouldTest) {
                modelApiService.testModel(
                    baseUrl = provider.baseUrl,
                    apiKey = key,
                    type = provider.type,
                    useFullUrl = provider.useFullUrl,
                    useResponseApi = provider.useResponseApi,
                    model = model,
                    customHeaders = provider.customHeaders
                )
            } else {
                null
            }

            val payload = buildJsonObject {
                put("name", provider.name)
                put("id", provider.id)
                put("type", provider.type.name)
                put("baseUrl", provider.effectiveBaseUrl(key))
                put("model", model)
                put("apiKey", key)
                // 实际配置的 Key 数量（多 Key 列表里的非空项），与「当前生效」分开报，
                // 否则多 Key 开关没开时会被误读成只有 1 个。
                put("keyCount", configuredKeys)
                put("multiKeyEnabled", provider.multiKeyEnabled)
                put("effectiveKeyCount", provider.effectiveApiKeys.size)
                put("enabled", provider.isEnabled)
                put("isCurrent", provider.id == context.providerId)
                testResult?.let { result ->
                    put("testSuccess", result.success)
                    put("testLatencyMs", result.latencyMs)
                    put("testMessage", result.message)
                    put("testResponseCode", result.responseCode)
                    if (result.errorDetail.isNotBlank()) put("testErrorDetail", result.errorDetail)
                }
            }
            if (testResult != null && !testResult.success) {
                return ToolResult.Error(
                    "供应商「${provider.name}」模型 $model 测试失败：${testResult.message}",
                    "MODEL_TEST_FAILED"
                )
            }
            ToolResult.Success(payload)
        } catch (e: Exception) {
            FileLogger.e(TAG, "provider_key 工具执行失败", e)
            ToolResult.Error("读取供应商凭据失败：${e.message}")
        }
    }

    /**
     * 当前会话实际使用的 供应商 id / 名称 / 模型：
     * 优先会话绑定值，未绑定时回退「设置 → 默认模型」。
     */
    private suspend fun currentProviderAndModel(
        context: AgentContext,
        providers: List<AIProviderConfig>
    ): Triple<String?, String?, String?> {
        var providerId = context.providerId?.takeIf { it.isNotBlank() }
        var model = context.model?.takeIf { it.isNotBlank() }
        if (providerId == null) {
            providerId = defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
        }
        if (model == null) {
            model = defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
        }
        if (model == null) {
            model = providers.firstOrNull { it.id == providerId }?.effectiveModel
        }
        return Triple(providerId, providers.firstOrNull { it.id == providerId }?.name, model)
    }
}