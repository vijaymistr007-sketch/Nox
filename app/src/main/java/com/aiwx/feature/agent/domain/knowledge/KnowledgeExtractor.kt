package com.aiwx.feature.agent.domain.knowledge

import com.aiwx.feature.agent.domain.model.AgentMessage

/** 抽取出的候选条目，尚未落库。 */
data class KnowledgeCandidate(
    val title: String,
    val content: String,
    val tags: String,
    val sourceMessageId: String
)

/**
 * 会话内容 → 知识条目的抽取器。
 *
 * 全自动，不依赖模型判断：每一轮「用户提问 + 助手最终回复」都沉淀成一条，
 * 另外把带长期约定语气的用户消息单独抽成一条偏好条目。
 *
 * 刻意不用 LLM：抽取发生在每轮对话结束后，走模型会额外计费、增加延迟，
 * 且离线/无 key 时整条链路会断。质量靠去重与召回排序控制，而不是靠抽取时筛掉。
 */
internal object KnowledgeExtractor {

    /** 用户表达长期偏好或项目约定的信号词，命中时额外抽一条偏好条目。 */
    private val PREFERENCE_SIGNALS = listOf(
        "记住", "以后", "今后", "总是", "永远", "不要", "别用", "必须", "务必",
        "约定", "规范", "偏好", "习惯", "统一", "禁止", "只能用", "一律", "默认",
        "改成", "换成", "固定", "统一用", "都按", "按这个", "标准是", "规则是"
    )

    /** 单条正文上限：知识库是索引不是存档，超长内容截断。 */
    private const val MAX_CONTENT = 800

    /** 一轮问答里用户侧、助手侧各自保留的字数。 */
    private const val MAX_QUESTION = 240
    private const val MAX_ANSWER = 480

    /** 助手回复短于此长度视为寒暄/中间态，不沉淀。 */
    private const val MIN_ANSWER = 20

    fun extract(messages: List<AgentMessage>): List<KnowledgeCandidate> {
        val out = mutableListOf<KnowledgeCandidate>()
        var pendingUser: AgentMessage.UserMessage? = null

        for (message in messages) {
            when (message) {
                is AgentMessage.UserMessage -> {
                    pendingUser = message
                    // 偏好/约定单独成条：这类内容需要独立召回，混在问答里会被稀释。
                    val text = message.content.trim()
                    if (text.length >= 10 && PREFERENCE_SIGNALS.any { text.contains(it) }) {
                        out += candidate(text, message.id, "偏好,约定")
                    }
                }

                is AgentMessage.AssistantMessage -> {
                    // 带 toolCalls 的是过程描述，不是结论；只收最终回复。
                    if (message.toolCalls.isNotEmpty()) continue
                    val answer = message.content.trim()
                    if (answer.length < MIN_ANSWER) continue
                    val user = pendingUser ?: continue
                    out += turnCandidate(user, message)
                    pendingUser = null
                }

                is AgentMessage.ToolResultMessage -> Unit
            }
        }
        return out
    }

    /** 一轮问答合成一条：标题取问题，正文是「问 + 答」的压缩版。 */
    private fun turnCandidate(
        user: AgentMessage.UserMessage,
        assistant: AgentMessage.AssistantMessage
    ): KnowledgeCandidate {
        val question = user.content.trim().take(MAX_QUESTION)
        val answer = assistant.content.trim().take(MAX_ANSWER)
        val content = "问：$question\n答：$answer"
        return KnowledgeCandidate(
            title = KnowledgeText.titleOf(question),
            content = if (content.length <= MAX_CONTENT) content else content.take(MAX_CONTENT) + "…",
            tags = keywordsOf(question + " " + answer),
            sourceMessageId = assistant.id
        )
    }

    private fun candidate(text: String, messageId: String, baseTags: String): KnowledgeCandidate {
        val content = if (text.length <= MAX_CONTENT) text else text.take(MAX_CONTENT) + "…"
        return KnowledgeCandidate(
            title = KnowledgeText.titleOf(text),
            content = content,
            tags = (baseTags.split(',') + keywordsOf(text).split(','))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(","),
            sourceMessageId = messageId
        )
    }

    private fun keywordsOf(text: String): String =
        KnowledgeText.tokenize(text)
            .filter { it.length >= 3 && it.any { c -> c.isLetter() } }
            .take(6)
            .joinToString(",")
}
