package com.aiwx.feature.agent.domain.memorygraph

import java.security.MessageDigest

/**
 * 记忆图谱的文本工具：归一化、分词、标题提取。
 *
 * 与 `domain/knowledge/KnowledgeText` 同源，但独立一份——记忆图谱要按 Operit 的
 * 片段匹配语义走（英文按词、中文按 2-gram），不跟知识库的 Jaccard 去重耦合。
 */
internal object MemoryText {

    private val PUNCT = Regex("[\\s\\p{Punct}，。！？；：、“”‘’（）《》【】…—·～]+")

    private val STOPWORDS = setOf(
        "的", "了", "是", "在", "和", "与", "就", "都", "也", "要", "这", "那",
        "我", "你", "他", "它", "们", "一个", "可以", "需要", "如果", "因为",
        "所以", "但是", "然后", "现在", "已经", "还是", "不是", "没有", "什么",
        "怎么", "这个", "那个", "我们", "你们", "他们", "一下", "这样", "那样"
    )

    fun normalize(text: String): String = text.lowercase().replace(PUNCT, "")

    fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(normalize(text).toByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** 检索用分词：英文/数字/路径按词，中文按 2-gram，去停用词与重复。 */
    fun tokenize(text: String): List<String> {
        val out = LinkedHashSet<String>()
        val lower = text.lowercase()
        Regex("[a-z0-9_./-]{2,}").findAll(lower).forEach { out += it.value }
        val cjk = lower.filter { it in '\u4e00'..'\u9fff' }
        for (i in 0 until cjk.length - 1) {
            val bigram = cjk.substring(i, i + 2)
            if (bigram !in STOPWORDS) out += bigram
        }
        return out.toList()
    }

    /** 取首句作为标题，超长截断。 */
    fun titleOf(text: String, maxChars: Int = 32): String {
        val firstLine = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        val sentence = firstLine.split('。', '！', '？', '.', '!', '?', '\n')
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        val base = sentence.ifBlank { firstLine }
        return if (base.length <= maxChars) base else base.take(maxChars) + "…"
    }
}
