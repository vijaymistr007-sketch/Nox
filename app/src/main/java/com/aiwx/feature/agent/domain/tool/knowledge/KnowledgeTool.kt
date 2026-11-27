package com.aiwx.feature.agent.domain.tool.knowledge

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.domain.knowledge.KnowledgeRepository
import com.aiwx.feature.agent.domain.model.AgentContext
import com.aiwx.feature.agent.domain.tool.AbstractContextualTool
import com.aiwx.feature.agent.domain.tool.ParameterType
import com.aiwx.feature.agent.domain.tool.ToolCapability
import com.aiwx.feature.agent.domain.tool.ToolParameter
import com.aiwx.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiwx.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

/**
 * 记忆知识库工具：让模型主动检索与写入会话沉淀下来的结论。
 *
 * 与 `memory` 工具的分工：memory 是用户/模型显式维护的长期指令（Markdown 文件，进 system prompt）；
 * 本工具操作的是会话过程中自动抽取的零散事实（Room 表，按关键词召回，不进 system prompt）。
 */
class KnowledgeTool @Inject constructor(
    private val knowledgeRepository: KnowledgeRepository
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "KnowledgeTool"
        const val SEARCH_LIMIT = 8
        const val LIST_LIMIT = 20
    }

    override val name = "knowledge"
    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_AGENT_CONFIG, ToolCapability.MODIFY_AGENT_CONFIG)

    override fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        return when (args["action"]?.jsonPrimitive?.contentOrNull) {
            "search", "list" -> setOf(ToolCapability.READ_AGENT_CONFIG)
            else -> capabilities
        }
    }

    override val description =
        "检索或写入「记忆知识库」——历史会话里自动沉淀的结论、踩过的坑、项目约定。" +
            "每轮对话会自动召回相关内容并附在用户消息前；需要更精确地找某条历史结论时用 search，" +
            "发现值得跨会话保留的事实（用户偏好、项目约定、踩坑结论）时用 save 主动记一条。"

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "操作类型：search=按关键词检索；list=列出最近的条目；save=写入一条新知识；delete=按 id 删除",
            enum = listOf("search", "list", "save", "delete"),
            required = true
        ),
        "query" to ToolParameter(
            name = "query",
            type = ParameterType.STRING,
            description = "search 的检索词，用空格分隔多个关键词（中文按词、英文按单词匹配）。",
            required = false
        ),
        "title" to ToolParameter(
            name = "title",
            type = ParameterType.STRING,
            description = "save 的标题，一句话概括这条知识；省略时取正文首句。",
            required = false
        ),
        "content" to ToolParameter(
            name = "content",
            type = ParameterType.STRING,
            description = "save 的正文，写清事实本身与适用条件，不要写过程。",
            required = false
        ),
        "tags" to ToolParameter(
            name = "tags",
            type = ParameterType.STRING,
            description = "save 的标签，逗号分隔，用于提升召回命中率。",
            required = false
        ),
        "id" to ToolParameter(
            name = "id",
            type = ParameterType.INTEGER,
            description = "delete 要删除的条目 id（从 search/list 结果里取）。",
            required = false
        )
    )

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return ToolResult.Error("缺少必需参数：action", "MISSING_ACTION")
        val projectRoot = context.projectRoot.takeIf { it.isNotBlank() }

        return try {
            when (action) {
                "search" -> handleSearch(args, projectRoot)
                "list" -> handleList(projectRoot)
                "save" -> handleSave(args, projectRoot, context.sessionId)
                "delete" -> handleDelete(args)
                else -> ToolResult.Error("不支持的操作：$action", "UNSUPPORTED_ACTION")
            }
        } catch (e: Exception) {
            FileLogger.e(TAG, "knowledge 工具执行失败: ${e.message}", e)
            ToolResult.Error("知识库操作失败：${e.message}")
        }
    }

    private suspend fun handleSearch(args: Map<String, JsonElement>, projectRoot: String?): ToolResult {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim()
        if (query.isNullOrEmpty()) return ToolResult.Error("search 操作缺少必需参数：query", "MISSING_QUERY")
        val hits = knowledgeRepository.recall(query, projectRoot, SEARCH_LIMIT)
        if (hits.isEmpty()) return ToolResult.Success(JsonPrimitive("没有匹配的知识条目。"))
        val text = hits.joinToString("\n") { hit ->
            "- [${hit.id}] ${hit.title}：${hit.content.replace("\n", " ").take(300)}"
        }
        return ToolResult.Success(JsonPrimitive("匹配到 ${hits.size} 条：\n$text"))
    }

    private suspend fun handleList(projectRoot: String?): ToolResult {
        val all = knowledgeRepository.listForProject(projectRoot, LIST_LIMIT)
        if (all.isEmpty()) return ToolResult.Success(JsonPrimitive("知识库还是空的。"))
        val text = all.joinToString("\n") { entry ->
            "- [${entry.id}] ${entry.title}（召回 ${entry.hitCount} 次）"
        }
        return ToolResult.Success(JsonPrimitive("最近 ${all.size} 条知识：\n$text"))
    }

    private suspend fun handleSave(
        args: Map<String, JsonElement>,
        projectRoot: String?,
        sessionId: String?
    ): ToolResult {
        val content = args["content"]?.jsonPrimitive?.contentOrNull?.trim()
        if (content.isNullOrEmpty()) return ToolResult.Error("save 操作缺少必需参数：content", "MISSING_CONTENT")
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val tags = args["tags"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val ok = knowledgeRepository.save(
            id = null,
            title = title,
            content = content,
            tags = tags,
            projectRoot = projectRoot,
            sessionId = sessionId
        )
        return if (ok) ToolResult.Success(JsonPrimitive("已写入知识库。"))
        else ToolResult.Error("写入失败", "SAVE_FAILED")
    }

    private suspend fun handleDelete(args: Map<String, JsonElement>): ToolResult {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim()?.toLongOrNull()
            ?: return ToolResult.Error("delete 操作缺少必需参数：id", "MISSING_ID")
        knowledgeRepository.delete(id)
        return ToolResult.Success(JsonPrimitive("已删除条目 $id。"))
    }
}
