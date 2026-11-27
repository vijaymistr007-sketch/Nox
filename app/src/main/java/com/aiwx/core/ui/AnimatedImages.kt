package com.aiwx.core.ui

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import com.aiwx.core.util.FileLogger
import java.io.File

/**
 * GIF 动图支持。
 *
 * 聊天区所有图片原本统一走 `BitmapFactory`，GIF 只显示首帧。这里用 `ImageDecoder`
 * 解出 [AnimatedImageDrawable]（API 28+），再用 [DrawablePainter] 接到 Compose。
 * API 26-27 没有 ImageDecoder，回退为静态首帧（调用方继续用 decodeSampledBitmap）。
 */
object AnimatedImages {

    private const val TAG = "AnimatedImages"

    /** 按扩展名判断是否为 GIF（聊天区路径都带扩展名，读魔数没必要）。 */
    fun isGif(path: String): Boolean =
        path.substringAfterLast('.', "").equals("gif", ignoreCase = true)

    /**
     * 解码 GIF 为动画 Drawable；非 GIF、API < 28、解码失败都返回 null。
     *
     * 返回的 Drawable 已设置无限循环并 start()，调用方只需渲染。
     */
    fun decode(path: String): Drawable? {
        if (!isGif(path)) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            val source = ImageDecoder.createSource(file)
            val drawable = ImageDecoder.decodeDrawable(source)
            if (drawable is AnimatedImageDrawable) {
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                drawable.start()
            }
            drawable
        } catch (e: Exception) {
            FileLogger.w(TAG, "GIF 解码失败: $path", e)
            null
        }
    }
}

/**
 * 把 Android [Drawable] 画进 Compose 的 Painter。
 *
 * 动画重绘靠 [Drawable.Callback.invalidateDrawable]：Drawable 每次请求重绘就递增
 * [invalidateTick]，而 [onDraw] 里读这个状态会让 Compose 在 draw 阶段记录依赖，
 * 状态变化时只重绘、不重组。
 */
class DrawablePainter(private val drawable: Drawable) : Painter() {

    private var invalidateTick by mutableIntStateOf(0)

    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            invalidateTick++
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, whenParam: Long) = Unit

        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }

    init {
        drawable.callback = callback
    }

    override val intrinsicSize: Size
        get() = Size(
            drawable.intrinsicWidth.toFloat().coerceAtLeast(0f),
            drawable.intrinsicHeight.toFloat().coerceAtLeast(0f)
        )

    override fun DrawScope.onDraw() {
        // 读一下：让 draw 阶段订阅 invalidateTick，动画帧到来时触发重绘。
        invalidateTick
        drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
        drawable.draw(drawContext.canvas.nativeCanvas)
    }
}
