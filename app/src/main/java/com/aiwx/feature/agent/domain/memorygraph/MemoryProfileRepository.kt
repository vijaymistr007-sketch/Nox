package com.aiwx.feature.agent.domain.memorygraph

import android.content.Context
import com.aiwx.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆空间的 Markdown 用户资料（对齐 Operit 的 profile_markdown）。
 *
 * 存成文件而不是数据库列：资料是长文本、需要用户直接编辑，放 `~/.aiwx/memory/<spaceId>/profile.md`
 * 既能在文件管理器里改，也能被容器内的模型读到。
 */
@Singleton
class MemoryProfileRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {

    private companion object {
        const val TAG = "MemoryProfile"
        const val FILE_NAME = "profile.md"
    }

    private fun fileFor(spaceId: String): File =
        File(context.filesDir, "aiwx/memory/$spaceId/$FILE_NAME")

    suspend fun load(spaceId: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val file = fileFor(spaceId)
            if (file.isFile) file.readText() else ""
        }.onFailure {
            FileLogger.e(TAG, "读取资料失败 spaceId=$spaceId", it)
        }.getOrDefault("")
    }

    suspend fun save(spaceId: String, markdown: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val file = fileFor(spaceId)
            file.parentFile?.mkdirs()
            file.writeText(markdown)
            true
        }.onFailure {
            FileLogger.e(TAG, "写入资料失败 spaceId=$spaceId", it)
        }.getOrDefault(false)
    }

    /** 自动更新：由调用方先检查空间的开关与锁定状态。 */
    suspend fun saveAutomatic(spaceId: String, markdown: String): Boolean {
        if (markdown.isBlank()) return false
        return save(spaceId, markdown)
    }
}
