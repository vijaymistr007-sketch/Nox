package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把一次 LLM 抽取结果落到图谱：merge → update → main → new → links → profile。
 *
 * 顺序与 Operit 的 `saveMemory` 一致：先合并/更新已有节点，再建新节点，
 * 最后连边——这样 links 里的标题能解析到刚合并出来的节点。
 */
@Singleton
class MemoryAnalysisApplier @Inject constructor(
    private val repository: MemoryGraphRepository,
    private val profileRepository: MemoryProfileRepository
) {

    private companion object {
        const val TAG = "MemoryApplier"
    }

    /** 返回本轮新增/更新的节点数。 */
    suspend fun apply(
        spaceId: String,
        analysis: MemoryAnalysis,
        profileUpdateEnabled: Boolean
    ): Int {
        if (analysis.isEmpty) return 0
        val resolved = mutableMapOf<String, Memory>()

        analysis.mergedEntities.forEach { merge ->
            val merged = repository.merge(
                spaceId = spaceId,
                sourceTitles = merge.sourceTitles,
                newTitle = merge.newTitle,
                newContent = merge.newContent,
                newTags = merge.newTags,
                folderPath = merge.folderPath
            )
            if (merged != null) {
                resolved[merged.title] = merged
                FileLogger.i(TAG, "合并 ${merge.sourceTitles} -> ${merge.newTitle}")
            }
        }

        analysis.updatedEntities.forEach { update ->
            val existing = repository.findByTitle(spaceId, update.titleToUpdate).firstOrNull()
            if (existing == null) {
                FileLogger.w(TAG, "update 目标不存在：${update.titleToUpdate}")
                return@forEach
            }
            repository.update(
                id = existing.id,
                content = update.newContent,
                importance = update.newImportance,
                credibility = update.newCredibility
            )
            repository.findById(existing.id)?.let { resolved[it.title] = it }
        }

        analysis.mainProblem?.let { main ->
            val existing = repository.findByTitle(spaceId, main.title).firstOrNull()
            if (existing != null) {
                repository.update(
                    id = existing.id,
                    content = main.content,
                    importance = 0.8f,
                    credibility = 1.0f
                )
                repository.findById(existing.id)?.let { resolved[it.title] = it }
            } else {
                val id = repository.save(
                    spaceId = spaceId,
                    title = main.title,
                    content = main.content,
                    tags = main.tags,
                    folderPath = main.folderPath,
                    importance = 0.8f,
                    credibility = 1.0f,
                    source = "memory_analysis"
                )
                repository.findById(id)?.let { resolved[it.title] = it }
            }
        }

        analysis.extractedEntities.forEach { entity ->
            val alias = entity.aliasFor?.let { aliasTitle ->
                resolved[aliasTitle] ?: repository.findByTitle(spaceId, aliasTitle).firstOrNull()
            }
            if (alias != null) {
                resolved[entity.title] = alias
                return@forEach
            }
            val id = repository.save(
                spaceId = spaceId,
                title = entity.title,
                content = entity.content,
                tags = entity.tags,
                folderPath = entity.folderPath,
                source = "memory_analysis"
            )
            repository.findById(id)?.let { resolved[it.title] = it }
        }

        analysis.links.forEach { link ->
            val source = resolved[link.sourceTitle]
                ?: repository.findByTitle(spaceId, link.sourceTitle).firstOrNull()
            val target = resolved[link.targetTitle]
                ?: repository.findByTitle(spaceId, link.targetTitle).firstOrNull()
            if (source == null || target == null) {
                FileLogger.w(TAG, "连边跳过，节点未找到：${link.sourceTitle} -> ${link.targetTitle}")
                return@forEach
            }
            repository.link(
                spaceId = spaceId,
                sourceId = source.id,
                targetId = target.id,
                type = link.type,
                weight = link.weight,
                description = link.description
            )
        }

        if (profileUpdateEnabled && !analysis.profileMarkdown.isNullOrBlank()) {
            profileRepository.saveAutomatic(spaceId, analysis.profileMarkdown)
        }
        return resolved.size
    }
}
