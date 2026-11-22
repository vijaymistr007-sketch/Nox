package com.nox.feature.agent.domain.tool.provider

import com.nox.core.util.FileLogger
import com.nox.feature.agent.domain.model.AgentContext
import com.nox.feature.agent.domain.tool.AbstractContextualTool
import com.nox.feature.agent.domain.tool.ParameterType
import com.nox.feature.agent.domain.tool.ToolCapability
import com.nox.feature.agent.domain.tool.ToolParameter
import com.nox.feature.agent.domain.tool.ToolPermissionPolicy
import com.nox.feature.agent.domain.tool.ToolResult
import com.nox.feature.settings.domain.repository.AIProviderRepository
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
 * 数据库里的 `apiKeys` 是 NOXENC1 加密串，模型自己读库只会看到密文，进而跑去反编译 APK 找解密实现。
 * 这个工具把「读凭据」变成一次工具调用，模型不需要碰数据库，也不需要知道加密格式。
 */
class ProviderKeyTool @Inject constructor(
    private val aiProviderRepository: AIProviderRepository
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "ProviderKeyTool"
    }

    override val name = "provider_key"
    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_AGENT_CONFIG)

    override val description =
        "读取当前启用供应商的 API Key、Base URL 与模型名。需要调用模型接口、跑 CLI（claude/openai 等）" +
            "或查余额时用它。数据库里的 Key 是加密的（NOXENC1），不要直接读数据库或反编译 APK 找解密实现——" +
            "本工具返回的就是明文。容器环境变量 NOX_PROVIDER_API_KEY 也指向同一个 Key。"

    override val parameters: Map<String, ToolParameter> = mapOf(
        "provider" to ToolParameter(
            name = "provider",
            type = ParameterType.STRING,
            description = "供应商名称或 id；留空取第一个启用且有 Key 的供应商",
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

            // 不传 provider 时列出全部启用且有 Key 的供应商，而不是只报第一个——
            // 用户配了多个供应商时，只返回第一个会被误读成「只有一个」。
            if (target == null) {
                val enabled = providers.filter { it.isEnabled && it.hasUsableApiKey }
                if (enabled.isEmpty()) {
                    return ToolResult.Error("没有启用且填了 Key 的供应商", "PROVIDER_NOT_FOUND")
                }
                val list = buildJsonArray {
                    enabled.forEach { p ->
                        add(buildJsonObject {
                            put("name", p.name)
                            put("type", p.type.name)
                            put("baseUrl", p.effectiveBaseUrl(p.firstUsableApiKey))
                            put("model", p.effectiveModel)
                            put("keyCount", p.apiKeys.count { it.value.isNotBlank() })
                            put("multiKeyEnabled", p.multiKeyEnabled)
                        })
                    }
                }
                return ToolResult.Success(buildJsonObject {
                    put("count", enabled.size)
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
            val configuredKeys = provider.apiKeys.count { it.value.isNotBlank() }
            val payload = buildJsonObject {
                put("name", provider.name)
                put("type", provider.type.name)
                put("baseUrl", provider.effectiveBaseUrl(key))
                put("model", provider.effectiveModel)
                put("apiKey", key)
                // 实际配置的 Key 数量（多 Key 列表里的非空项），与「当前生效」分开报，
                // 否则多 Key 开关没开时会被误读成只有 1 个。
                put("keyCount", configuredKeys)
                put("multiKeyEnabled", provider.multiKeyEnabled)
                put("effectiveKeyCount", provider.effectiveApiKeys.size)
            }
            ToolResult.Success(payload)
        } catch (e: Exception) {
            FileLogger.e(TAG, "provider_key 工具执行失败", e)
            ToolResult.Error("读取供应商凭据失败：${e.message}")
        }
    }
}
