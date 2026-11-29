package com.aiwx.feature.agent.domain.tool.session

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.local.dao.AgentMessageDao
import com.aiwx.feature.agent.data.local.dao.ChatSessionDao
import com.aiwx.feature.agent.domain.model.AgentContext
import com.aiwx.feature.agent.domain.tool.AbstractContextualTool
import com.aiwx.feature.agent.domain.tool.ParameterType
import com.aiwx.feature.agent.domain.tool.ToolCapability
import com.aiwx.feature.agent.domain.tool.ToolParameter
import com.aiwx.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiwx.feature.agent.domain.tool.ToolResult
import com.aiwx.feature.workspace.data.repository.WorkspaceRepository
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * 历史会话查询：让模型知道「上一个会话在做什么」，从而接续任务。
 *
 * - `action=list`：列出当前工作区最近的会话（标题、更新时间、消息数、最后一条用户消息摘要）；
 * - `action=read`：读取指定会话的最近若干条消息（截断），用于接续上下文。
 *
 * 只读，不修改任何会话状态。
 */
class SessionTool @Inject constructor(
    private val chatSessionDao: ChatSessionDao,
    private val agentMessageDao: AgentMessageDao,
    private val workspaceRepository: WorkspaceRepository
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "SessionTool"
        const val DEFAULT_LIST_LIMIT = 10
        const val MAX_LIST_LIMIT = 30
        const val DEFAULT_READ_LIMIT = 30
        const val MAX_READ_LIMIT = 100
        const val PREVIEW_CHARS = 120
        const val MESSAGE_CHARS = 600
    }

    override val name = "sessions"

    override val description =
        "查询历史会话，用于接续之前未完成的任务。action=\"list\" 列出当前工作区最近的会话" +
            "（标题、时间、消息数、最后一条用户消息摘要）；action=\"read\" 读取指定会话的最近消息。" +
            "用户说「继续上个会话」「接着之前的做」时，先用 list 找到目标会话，再 read 读取上下文。"

    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_AGENT_CONFIG)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "list 或 read",
            required = true
        ),
        "sessionId" to ToolParameter(
            name = "sessionId",
            type = ParameterType.STRING,
            description = "action=read 时的会话 id（从 list 结果里取）",
            required = false
        ),
        "limit" to ToolParameter(
            name = "limit",
            type = ParameterType.INTEGER,
            description = "list 默认 $DEFAULT_LIST_LIMIT（上限 $MAX_LIST_LIMIT）；read 默认 $DEFAULT_READ_LIMIT（上限 $MAX_READ_LIMIT）",
            required = false
        )
    )

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: return ToolResult.Error("缺少必需参数：action", "MISSING_ACTION")
        val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()

        return try {
            when (action) {
                "list" -> listSessions(limit)
                "read" -> {
                    val sessionId = args["sessionId"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: return ToolResult.Error("action=read 需要 sessionId", "MISSING_SESSION_ID")
                    readSession(sessionId, limit)
                }
                else -> ToolResult.Error("action 只能是 list 或 read", "INVALID_ACTION")
            }
        } catch (e: Exception) {
            FileLogger.e(TAG, "sessions 工具失败: action=$action", e)
            ToolResult.Error("查询会话失败：${e.message}", "SESSION_QUERY_FAILED")
        }
    }

    private suspend fun listSessions(limit: Int?): ToolResult {
        val workspace = workspaceRepository.currentPath()
        val take = (limit ?: DEFAULT_LIST_LIMIT).coerceIn(1, MAX_LIST_LIMIT)
        val sessions = chatSessionDao.getRootSessionsByWorkspaceOnce(workspace).take(take)
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val items = sessions.map { session ->
            val messages = agentMessageDao.getMessagesBySessionOnce(session.id)
            val lastUser = messages.lastOrNull { it.role == "USER" }?.content
                ?.replace('\n', ' ')?.take(PREVIEW_CHARS)
            buildJsonObject {
                put("sessionId", session.id)
                put("title", session.title)
                put("updatedAt", fmt.format(Date(session.updatedAt)))
                put("messageCount", messages.size)
                put("goal", session.goal ?: "")
                put("lastUserMessage", lastUser ?: "")
            }
        }
        val text = buildString {
            append("当前工作区最近 ${items.size} 个会话：\n")
            items.forEachIndexed { index, item ->
                val obj = item
                append("\n${index + 1}. [${obj["sessionId"]?.jsonPrimitive?.contentOrNull}] ")
                append(obj["title"]?.jsonPrimitive?.contentOrNull)
                append("（${obj["updatedAt"]?.jsonPrimitive?.contentOrNull}，${obj["messageCount"]?.jsonPrimitive?.contentOrNull} 条消息）")
                val goal = obj["goal"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (goal.isNotBlank()) append("\n   目标：$goal")
                val last = obj["lastUserMessage"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (last.isNotBlank()) append("\n   最后一条用户消息：$last")
            }
            append("\n\n需要接续某个会话时，用 action=read + sessionId 读取它的最近消息。")
        }
        return ToolResult.Success(JsonPrimitive(text))
    }

    private suspend fun readSession(sessionId: String, limit: Int?): ToolResult {
        val take = (limit ?: DEFAULT_READ_LIMIT).coerceIn(1, MAX_READ_LIMIT)
        val session = chatSessionDao.getById(sessionId)
            ?: return ToolResult.Error("会话不存在：$sessionId", "SESSION_NOT_FOUND")
        val messages = agentMessageDao.getMessagesBySessionOnce(sessionId).takeLast(take)
        if (messages.isEmpty()) {
            return ToolResult.Success(JsonPrimitive("会话「${session.title}」还没有消息。"))
        }
        val text = buildString {
            append("会话「${session.title}」最近 ${messages.size} 条消息：\n")
            messages.forEach { message ->
                val role = when (message.role) {
                    "USER" -> "用户"
                    "ASSISTANT" -> "助手"
                    "TOOL" -> "工具(${message.toolName ?: "?"})"
                    else -> message.role
                }
                val body = message.content.replace('\n', ' ').take(MESSAGE_CHARS)
                if (body.isNotBlank()) append("\n[$role] $body")
            }
            append("\n\n以上是历史上下文；继续任务前先确认当前工作区状态是否与历史一致。")
        }
        return ToolResult.Success(JsonPrimitive(text))
    }
}
