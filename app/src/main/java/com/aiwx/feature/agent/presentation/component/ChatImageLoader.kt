package com.aiwx.feature.agent.presentation.component

import android.content.Context

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import com.aiwx.core.ui.AnimatedImages
import com.aiwx.core.ui.DrawablePainter
import com.aiwx.core.ui.ImageSource
import com.aiwx.core.ui.ImageViewerRequest
import com.aiwx.core.ui.decodeSampledBitmap
import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.presentation.AgentAttachment
import com.aiwx.feature.workspace.domain.FileAccessProvider
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "ChatImageLoader"

/**
 * 聊天区图片加载器：把 [ImageSource] 落成 Painter 交给全屏查看器。全项目只有这一份解码策略。
 *
 * [ImageSource.ContainerPath] 经 [FileAccessProvider.copyToLocal] 落到宿主文件 —— 本地 PRoot 模式
 * 只是路径映射、不产生拷贝；远程 SSH 模式会把文件 base64 拉回来写进临时文件。
 *
 * GIF 走 [AnimatedImages] 解成动画 Drawable，其它图继续采样解码为 Bitmap。
 */
internal fun chatImageLoader(
    context: Context,
    fileAccess: FileAccessProvider,
    maxEdge: Int,
    maxPixels: Long
): suspend (ImageSource) -> Painter? = { source ->
    withContext(Dispatchers.IO) {
        try {
            when (source) {
                is ImageSource.LocalFile ->
                    decodeExistingFile(File(source.path), maxEdge, maxPixels)

                is ImageSource.ContainerPath ->
                    decodeExistingFile(fileAccess.copyToLocal(source.path), maxEdge, maxPixels)

                is ImageSource.Base64 ->
                    decodeSampledBitmap(Base64.getDecoder().decode(source.data), maxEdge, maxPixels)
                        ?.let { BitmapPainter(it) }

                is ImageSource.RemoteUrl ->
                    RemoteImageCache.decode(context, source.url, maxEdge, maxPixels)
                        ?.let { BitmapPainter(it) }
            }
        } catch (e: Exception) {
            FileLogger.w(TAG, "图片加载失败: $source", e)
            null
        }
    }
}

private fun decodeExistingFile(file: File, maxEdge: Int, maxPixels: Long): Painter? {
    if (!file.isFile || file.length() <= 0L) return null
    AnimatedImages.decode(file.absolutePath)?.let { return DrawablePainter(it) }
    return decodeSampledBitmap(file.absolutePath, maxEdge, maxPixels)?.let { BitmapPainter(it) }
}

/**
 * 待发送图片附件的查看请求。
 *
 * `localPath` 优先、base64 兜底：`decodeByteArray` 要完整 byte[] 常驻，加上本来就压在内存里的
 * base64 字符串（UTF-16 实占两倍），一张 5MB 的图瞬时要多吃十几 MB；从磁盘解码没这份开销。
 */
internal fun PendingUploadAttachment.toViewerRequest(): ImageViewerRequest = ImageViewerRequest(
    sources = listOfNotNull(
        localPath.takeIf { it.isNotBlank() }?.let { ImageSource.LocalFile(it) },
        image?.base64Data?.takeIf { it.isNotBlank() }?.let { ImageSource.Base64(it) }
    ),
    title = fileName
)

/**
 * 已发送附件的查看请求。
 *
 * 带上 `containerPath` 兜底：远程模式下 `sendFile` 记的 `localPath` 来自 `createTempFile` +
 * `deleteOnExit`，进程重启或缓存被清掉后文件就没了，这时得能退回容器路径重新拉一次。
 */
internal fun AgentAttachment.toViewerRequest(): ImageViewerRequest = ImageViewerRequest(
    sources = listOfNotNull(
        localPath.takeIf { it.isNotBlank() }?.let { ImageSource.LocalFile(it) },
        containerPath.takeIf { it.isNotBlank() }?.let { ImageSource.ContainerPath(it) }
    ),
    title = fileName
)

/**
 * Markdown 内嵌图片的查看请求：link 就是 AI 视角的容器路径。
 *
 * 库把 alt 直接交给 Image 当 contentDescription，不经过 transformer，所以这里拿不到它，
 * 退而取路径末段的文件名当标题。
 */
internal fun markdownViewerRequest(link: String, remote: Boolean = false): ImageViewerRequest =
    ImageViewerRequest(
        sources = listOf(
            if (remote) ImageSource.RemoteUrl(link) else ImageSource.ContainerPath(link)
        ),
        title = link.trimEnd('/').substringAfterLast('/').substringBefore('?')
    )
