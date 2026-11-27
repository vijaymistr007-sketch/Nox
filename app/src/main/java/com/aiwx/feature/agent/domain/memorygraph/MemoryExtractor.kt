package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.domain.model.AgentMessage
import com.aiwx.feature.agent.domain.prompt.SystemPromptProvider
import com.aiwx.feature.agent.domain.provider.AIProvider
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM 记忆抽取器：把一轮对话分析成图谱指令（main/new/update/merge/links/profile_markdown）。
 *
 * 与 Operit 的 `MemoryLibrary.generateAnalysis` 对齐：提示词走 assets（用户可在
 * `~/.aiwx/prompts/agent/memory-extraction.md` 覆盖），输出严格 JSON，解析失败按空结果处理
 * （宁可这轮不记，也不要把半截 JSON 写进库）。
 */
@Singleton
class MemoryExtractor @Inject constructor(
    private val promptProvider: SystemPromptProvider
) {

    private companion object {
        const val TAG = "MemoryExtractor"
        const val PROMPT_FILE = "agent/memory-extraction.md"
        const val MAX_HISTORY = 10
        const val MAX_QUERY = 3000
        const val MAX_SOLUTION = 3000
        const val MAX_HISTORY_ITEM = 2000
        const val MAX_CANDIDATES = 15
    }

    suspend fun extract(
        provider: AIProvider,
        query: String,
        solution: String,
        history: List<Pair<String, String>>,
        candidates: List<Memory>,
        folders: List<String>,
        profile: String,
        profileUpdateEnabled: Boolean,
        customRules: String
    ): MemoryAnalysis {
        val systemPrompt = buildSystemPrompt(
            candidates = candidates,
            folders = folders,
            profile = profile,
            profileUpdateEnabled = profileUpdateEnabled,
            customRules = customRules
        )
        val userMessage = buildUserMessage(query, solution, history)
        val response = provider.complete(
            systemPrompt = systemPrompt,
            messages = listOf(AgentMessage.UserMessage(content = userMessage)),
            tools = emptyList()
        )
        return parseAnalysis(response.content)
    }

    private fun buildSystemPrompt(
        candidates: List<Memory>,
        folders: List<String>,
        profile: String,
        profileUpdateEnabled: Boolean,
        customRules: String
    ): String {
        val template = promptProvider.resolvePrompt(PROMPT_FILE)
        val duplicates = buildDuplicatesPart(candidates)
        val existing = if (candidates.isEmpty()) {
            "【已有记忆样本】\n（本轮没有检索到相关记忆）\n"
        } else {
            "【已有记忆样本（检索线索，不是事实证据）】\n" +
                candidates.take(MAX_CANDIDATES).joinToString("\n") {
                    "- \"${it.title}\": ${it.content.take(150).replace("\n", " ")}..."
                } + "\n"
        }
        val folderPart = if (folders.isEmpty()) {
            "【现有文件夹】\n（暂无，可自行创建）\n"
        } else {
            "【现有文件夹】\n" + folders.joinToString("\n") { "- $it" } + "\n"
        }
        val customBlock = if (customRules.isBlank()) {
            ""
        } else {
            "\n【用户指定的记忆提取附加规则】\n<memory_extraction_custom_rules>\n$customRules\n</memory_extraction_custom_rules>\n" +
                "使用这些规则细化记忆领域、入库重点、文件夹、标签或写法。写入前筛选、证据要求和严格 JSON 输出协议仍然必须遵守。\n"
        }
        val profileBlock = if (profileUpdateEnabled) {
            "\n【当前记忆空间资料】\n当前记忆空间拥有以下 Markdown 用户资料：\n<user_profile_document>\n$profile\n</user_profile_document>\n\n" +
                "当本轮明确确认了稳定的用户偏好、约束、身份事实或交流方式时，保留已有 Markdown 中仍有价值的全部内容，" +
                "并在 `profile_markdown` 中返回完整替换文档。没有充分依据时返回 JSON null。不得删除已有有效内容、记录临时要求或写入常识。\n"
        } else {
            ""
        }
        val profileSchemaLine = if (profileUpdateEnabled) {
            "、`profile_markdown`"
        } else {
            ""
        }
        return template
            .replace("{{DUPLICATES}}", duplicates)
            .replace("{{EXISTING_MEMORIES}}", existing)
            .replace("{{EXISTING_FOLDERS}}", folderPart)
            .replace("{{CUSTOM_RULES}}", customBlock)
            .replace("{{PROFILE_BLOCK}}", profileBlock)
            .replace("{{PROFILE_SCHEMA_LINE}}", profileSchemaLine)
    }

    /** 同名节点超过 1 个时明确告诉模型「这些重复，用 merge」。 */
    private fun buildDuplicatesPart(candidates: List<Memory>): String {
        val duplicates = candidates.groupBy { it.title }.filterValues { it.size > 1 }
        if (duplicates.isEmpty()) return ""
        return "【检测到重复标题】\n" + duplicates.entries.joinToString("\n") { (title, list) ->
            "- \"$title\" 存在 ${list.size} 条同名记忆，请用 `merge` 合并成一条。"
        } + "\n"
    }

    private fun buildUserMessage(
        query: String,
        solution: String,
        history: List<Pair<String, String>>
    ): String = buildString {
        appendLine("问题：")
        appendLine(query.take(MAX_QUERY))
        appendLine()
        appendLine("解决方案：")
        appendLine(solution.take(MAX_SOLUTION))
        appendLine()
        val recent = history.takeLast(MAX_HISTORY)
        if (recent.isNotEmpty()) {
            appendLine("历史记录：")
            recent.forEachIndexed { index, (role, content) ->
                appendLine("#${index + 1} $role: ${content.take(MAX_HISTORY_ITEM)}")
            }
        }
    }

    /** 从模型输出里抠出 JSON 对象：兼容 ```json 包裹与前后解释文字。 */
    internal fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```").find(trimmed)?.groupValues?.getOrNull(1)
        val candidate = (fenced ?: trimmed).trim()
        val start = candidate.indexOf('{')
        val end = candidate.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return candidate.substring(start, end + 1)
    }

    internal fun parseAnalysis(raw: String): MemoryAnalysis {
        val json = extractJsonObject(raw) ?: run {
            FileLogger.w(TAG, "抽取结果不是 JSON，忽略：${raw.take(200)}")
            return MemoryAnalysis()
        }
        if (json == "{}") return MemoryAnalysis()
        val obj = runCatching { JSONObject(json) }.getOrElse {
            FileLogger.w(TAG, "JSON 解析失败：${it.message}")
            return MemoryAnalysis()
        }
        return MemoryAnalysis(
            mainProblem = obj.optJSONObject("main")?.toEntity(),
            extractedEntities = obj.optJSONArray("new").toEntities(),
            updatedEntities = obj.optJSONArray("update").toUpdates(),
            mergedEntities = obj.optJSONArray("merge").toMerges(),
            links = obj.optJSONArray("links").toLinks(),
            profileMarkdown = obj.optString("profile_markdown")
                .takeIf { it.isNotBlank() && it != "null" }
        )
    }

    private fun JSONObject.toEntity(): ParsedEntity? {
        val title = optString("title").trim()
        val content = optString("content").trim()
        if (title.isEmpty() || content.isEmpty()) return null
        return ParsedEntity(
            title = title,
            content = content,
            tags = optJSONArray("tags").toStringList(),
            aliasFor = optString("alias_for").takeIf { it.isNotBlank() && it != "null" },
            folderPath = optString("folder_path").trim()
        )
    }

    private fun JSONArray?.toEntities(): List<ParsedEntity> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it)?.toEntity() }
    }

    private fun JSONArray?.toUpdates(): List<ParsedUpdate> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            val obj = optJSONObject(index) ?: return@mapNotNull null
            val title = obj.optString("title").trim()
            val content = obj.optString("content").trim()
            if (title.isEmpty() || content.isEmpty()) return@mapNotNull null
            ParsedUpdate(
                titleToUpdate = title,
                newContent = content,
                reason = obj.optString("reason"),
                newCredibility = obj.optUnitFloat("credibility"),
                newImportance = obj.optUnitFloat("importance")
            )
        }
    }

    private fun JSONArray?.toMerges(): List<ParsedMerge> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            val obj = optJSONObject(index) ?: return@mapNotNull null
            val sources = obj.optJSONArray("source_titles").toStringList()
            val title = obj.optString("title").trim()
            val content = obj.optString("content").trim()
            if (sources.size < 2 || title.isEmpty() || content.isEmpty()) return@mapNotNull null
            ParsedMerge(
                sourceTitles = sources,
                newTitle = title,
                newContent = content,
                newTags = obj.optJSONArray("tags").toStringList(),
                folderPath = obj.optString("folder_path").trim(),
                reason = obj.optString("reason")
            )
        }
    }

    private fun JSONArray?.toLinks(): List<ParsedLink> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            val obj = optJSONObject(index) ?: return@mapNotNull null
            val source = obj.optString("source").trim()
            val target = obj.optString("target").trim()
            val type = obj.optString("type").trim()
            if (source.isEmpty() || target.isEmpty() || type.isEmpty()) return@mapNotNull null
            ParsedLink(
                sourceTitle = source,
                targetTitle = target,
                type = type,
                description = obj.optString("description"),
                weight = obj.optUnitFloat("weight") ?: 1.0f
            )
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).trim().takeIf { s -> s.isNotEmpty() } }
    }

    private fun JSONObject.optUnitFloat(key: String): Float? {
        if (!has(key) || isNull(key)) return null
        val value = optDouble(key, Double.NaN)
        if (value.isNaN()) return null
        return value.toFloat().coerceIn(0f, 1f)
    }
}
