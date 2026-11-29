package com.aiwx.feature.agent.presentation.component

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aiwx.R
import com.aiwx.core.ui.AnimatedImages
import com.aiwx.core.ui.DrawablePainter
import com.aiwx.core.ui.LocalImageViewer
import com.aiwx.core.ui.MARKDOWN_MAX_EDGE
import com.aiwx.core.ui.MARKDOWN_MAX_PIXELS
import com.aiwx.core.ui.decodeSampledBitmap
import com.aiwx.core.util.FileLogger
import compose.icons.FeatherIcons
import compose.icons.feathericons.Video
import com.aiwx.feature.workspace.domain.FileAccessProvider
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Markdown 图片 transformer 的 CompositionLocal。
 * 默认空实现（返回 null）不渲染图片节点，与引入本功能前的行为一致。
 */
internal val LocalMarkdownImageTransformer = staticCompositionLocalOf<ImageTransformer> { NoOpImageTransformer }

/** 打开全屏视频播放器的回调（markdown 视频卡片点击时用）。 */
internal val LocalVideoPlayerHost = staticCompositionLocalOf<(Uri) -> Unit> { {} }

/** 视频扩展名：markdown 里以图片语法出现的视频按这个判定。 */
private val MARKDOWN_VIDEO_EXTENSIONS = listOf(".mp4", ".webm", ".mov", ".m4v", ".mkv", ".3gp")

internal fun isMarkdownVideoLink(link: String): Boolean {
    val clean = link.substringBefore('?').substringBefore('#').lowercase()
    return MARKDOWN_VIDEO_EXTENSIONS.any { clean.endsWith(it) }
}

private object NoOpImageTransformer : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData? = null
}

/**
 * 只加载本地图片的 markdown 图片渲染器。
 *
 * 支持 AI 容器视角的本地路径（`~/workspace/...`、容器绝对路径、相对路径）与 `file://`，
 * 经 [FileAccessProvider.copyToLocal] 落到宿主文件（远程模式自动下载到临时文件）；
 * 网络协议（http/https/data/content 等）一律不渲染。
 *
 * 正文里按 [MARKDOWN_MAX_EDGE] 采样、限高等比缩放（GIF 只显示首帧）；点一下拉起全屏查看器
 * 看原图，那边会按屏幕尺寸重新解码一份更清晰的。
 */
internal class MarkdownImageTransformer(
    internal val fileAccess: FileAccessProvider
) : ImageTransformer {

    @Composable
    override fun transform(link: String): ImageData? {
        // 视频：取首帧做缩略图，点击拉起全屏播放器。放在这里而不是只靠自定义 image 组件，
        // 是因为库对图片节点一定会走 transformer，这条路径最稳。
        if (isMarkdownVideoLink(link)) return videoImageData(link)
        val remote = RemoteImageCache.isRemote(link)
        if (!remote && !isLocalPath(link)) return null
        val context = LocalContext.current
        val painter by produceState<Painter?>(initialValue = null, key1 = link) {
            value = withContext(Dispatchers.IO) {
                if (remote) {
                    RemoteImageCache.decode(context, link, MARKDOWN_MAX_EDGE, MARKDOWN_MAX_PIXELS)
                        ?.let { BitmapPainter(it) }
                } else {
                    decode(link)
                }
            }
        }
        val p = painter ?: return null
        val viewer = LocalImageViewer.current
        val clickLabel = stringResource(R.string.common_image_preview)
        // remember 住 modifier：ImageData 是 data class，每帧换一个新 Modifier 实例会让它的
        // equals 恒不成立，白白触发下游重组。
        val modifier = remember(link, viewer, clickLabel) {
            Modifier
                .fillMaxWidth()
                .heightIn(max = MAX_HEIGHT_DP)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = clickLabel) {
                    viewer.show(markdownViewerRequest(link, remote))
                }
        }
        return ImageData(painter = p, modifier = modifier, contentScale = ContentScale.Fit)
    }

    private fun decode(url: String): Painter? {
        return try {
            val file = fileAccess.copyToLocal(url)
            if (!file.isFile || file.length() <= 0L) return null
            // GIF 走动画解码（不采样，保留帧数据）；其它图继续采样解码。
            AnimatedImages.decode(file.absolutePath)?.let { return DrawablePainter(it) }
            decodeSampledBitmap(file.absolutePath, MARKDOWN_MAX_EDGE)?.let { BitmapPainter(it) }
        } catch (e: Exception) {
            FileLogger.w(TAG, "markdown 本地图片解码失败: $url", e)
            null
        }
    }

    private fun isLocalPath(url: String): Boolean {
        val u = url.trim()
        if (u.isEmpty()) return false
        if (u.startsWith("file://")) return true
        // 带 :// 的其它协议（http/https/data/content/ftp...）一律视为非本地
        return !u.contains("://")
    }

    private companion object {
        const val TAG = "MarkdownImage"
        /** 显示最大高度（dp），超长图等比缩放。 */
        val MAX_HEIGHT_DP = 320.dp
    }
}

/**
 * markdown 视频卡片：本地文件取首帧当缩略图（取不到用视频图标占位），点击打开全屏播放器。
 * 远程 http(s) 视频不预取首帧（要整段下载），直接用占位图标，点击交给 ExoPlayer 流式播放。
 */
@Composable
private fun MarkdownImageTransformer.videoImageData(link: String): ImageData? {
    val context = LocalContext.current
    val host = LocalVideoPlayerHost.current
    val remote = RemoteImageCache.isRemote(link)

    var mediaUri by remember(link) { mutableStateOf<Uri?>(null) }
    val painter by produceState<Painter?>(initialValue = null, key1 = link) {
        value = withContext(Dispatchers.IO) {
            if (remote) {
                mediaUri = Uri.parse(link)
                null
            } else {
                runCatching {
                    val file = fileAccess.copyToLocal(link)
                    mediaUri = Uri.fromFile(file)
                    firstFrame(file.absolutePath)?.asImageBitmap()?.let { BitmapPainter(it) }
                }.getOrNull()
            }
        }
    }

    val p = painter ?: rememberVectorPainter(FeatherIcons.Video)
    val modifier = remember(link, host, mediaUri) {
        Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                val uri = mediaUri
                if (uri != null) host(uri)
            }
    }
    return ImageData(painter = p, modifier = modifier, contentScale = ContentScale.Fit)
}

/** 取视频首帧；失败返回 null（调用方用占位图标）。 */
private fun firstFrame(path: String): android.graphics.Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (e: Exception) {
        FileLogger.w("MarkdownVideo", "取视频首帧失败: $path", e)
        null
    } finally {
        runCatching { retriever.release() }
    }
}
