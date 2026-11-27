package com.aiwx.feature.agent.domain.tool.file

import com.google.gson.JsonArray
import com.google.gson.JsonElement as GsonElement
import com.google.gson.JsonObject as GsonObject
import com.aiwx.core.util.AILogger
import com.aiwx.core.util.FileLogger
import com.aiwx.feature.agent.data.remote.gemini.GeminiApi
import com.aiwx.feature.agent.data.remote.openai.OpenAIApi
import com.aiwx.feature.agent.domain.model.AgentContext
import com.aiwx.feature.agent.domain.provider.enrichWithHttpErrorBody
import com.aiwx.feature.agent.domain.provider.isKeySwitchFailure
import com.aiwx.feature.agent.domain.provider.joinUrl
import com.aiwx.feature.agent.domain.provider.resolveCustomHeaders
import com.aiwx.feature.agent.domain.tool.AbstractContextualTool
import com.aiwx.feature.agent.domain.tool.ParameterType
import com.aiwx.feature.agent.domain.tool.PendingToolPermission
import com.aiwx.feature.agent.domain.tool.ToolCapability
import com.aiwx.feature.agent.domain.tool.ToolParameter
import com.aiwx.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiwx.feature.agent.domain.tool.ToolResult
import com.aiwx.feature.settings.data.repository.ProviderKeyRotator
import com.aiwx.feature.settings.data.repository.VideoGenModelSettingsRepository
import com.aiwx.feature.settings.domain.model.AIProviderConfig
import com.aiwx.feature.settings.domain.model.ProviderType
import com.aiwx.feature.settings.domain.repository.AIProviderRepository
import com.aiwx.feature.workspace.domain.FileAccessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray as KJsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject as KJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/**
 * 视频生成工具：三段式协议（提交任务 → 轮询状态 → 下载成片）。
 *
 * 使用「设置 → 默认模型 → 视频模型」配置的 provider + 模型（如 sora-2 / veo-3），
 * 未配置时返回带设置指引的错误。两条通道：
 * - OpenAI 兼容：`POST /v1/videos` 建任务，`GET /v1/videos/{id}` 轮询，
 *   `GET /v1/videos/{id}/content` 取 mp4（任务对象里带直链时优先用直链）；
 * - Gemini / Veo：`POST /v1beta/models/{model}:predictLongRunning`，
 *   `GET /v1beta/{operation}` 轮询，完成后从 `generatedSamples[].video.uri` 取地址。
 *
 * 成片始终落盘（默认 `~/.aiwx/generated-videos/`），并以 `files` 数组回传宿主本地路径，
 * 聊天区据此就地播放视频。
 */
class GenerateVideoTool @Inject constructor(
    private val fileAccess: FileAccessProvider,
    private val videoGenModelSettingsRepository: VideoGenModelSettingsRepository,
    private val aiProviderRepository: AIProviderRepository,
    private val openAIApi: OpenAIApi,
    private val geminiApi: GeminiApi,
    private val httpClient: OkHttpClient,
    private val keyRotator: ProviderKeyRotator
) : AbstractContextualTool() {

    override val name = "generateVideo"
    override val description =
        "根据文本描述生成短视频并保存到工作区，聊天区可直接播放。走「提交任务 → 轮询 → 下载」三段式，" +
            "异步生成耗时从几十秒到几分钟不等。使用「设置 → 默认模型 → 视频模型」配置的供应商与模型，" +
            "直接调用即可，无需先查询配置；未配置时工具会返回设置指引。"
    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.NETWORK_WRITE, ToolCapability.WRITE_WORKSPACE)
    override val parameters = mapOf(
        "prompt" to ToolParameter(
            name = "prompt",
            type = ParameterType.STRING,
            description = "视频内容的详细描述（主体、动作、镜头、风格、光线、氛围等）。",
            required = true
        ),
        "size" to ToolParameter(
            name = "size",
            type = ParameterType.STRING,
            description = "视频分辨率，如 1280x720（横屏）、720x1280（竖屏）、1024x1024（方形）。留空用模型默认。",
            required = false
        ),
        "seconds" to ToolParameter(
            name = "seconds",
            type = ParameterType.INTEGER,
            description = "视频时长（秒）；Sora 支持 4 / 8 / 12，Veo 常见 8。留空用模型默认。",
            required = false
        ),
        "output_path" to ToolParameter(
            name = "output_path",
            type = ParameterType.STRING,
            description = "保存路径（可选）。不传默认保存到 $DEFAULT_OUTPUT_DIR/；传了则保存到指定路径，如 ~/workspace/assets/clip.mp4。",
            required = false
        ),
        "timeout_seconds" to ToolParameter(
            name = "timeout_seconds",
            type = ParameterType.INTEGER,
            description = "等待生成完成的最长秒数，默认 $DEFAULT_TIMEOUT_SECONDS，范围 $MIN_TIMEOUT_SECONDS-$MAX_TIMEOUT_SECONDS。",
            required = false
        )
    )

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val outputPath = args["output_path"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val size = args["size"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val seconds = args["seconds"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "确认生成视频",
            summary = "AI 请求调用视频模型生成短视频（耗时可能较长）",
            details = buildString {
                append("提示词：").append(prompt)
                if (size.isNotBlank()) append("\n尺寸：").append(size)
                if (seconds.isNotBlank()) append("\n时长：").append(seconds).append(" 秒")
                append("\n保存到：").append(outputPath.ifBlank { "$DEFAULT_OUTPUT_DIR/" })
            },
            argsPreview = argsPreview
        )
    }

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult = withContext(Dispatchers.IO) {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isEmpty()) {
            return@withContext ToolResult.Error("缺少必需参数：prompt", "MISSING_PROMPT")
        }
        val size = args["size"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }
        val seconds = args["seconds"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?.takeIf { it > 0 }
        val outputPath = args["output_path"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }
        val timeoutSeconds = (args["timeout_seconds"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: DEFAULT_TIMEOUT_SECONDS).coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)

        val cursor = LogCursor()
        var lastProviderId = ""
        var activeApiKey = ""
        try {
            val provider = resolveVideoGenProvider()
            lastProviderId = provider.id
            activeApiKey = keyRotator.activeKey(provider, context.sessionId) ?: provider.firstUsableApiKey
            val model = provider.effectiveModel
            FileLogger.i(
                TAG,
                "generateVideo provider=${provider.id} model=$model prompt=$prompt size=$size seconds=$seconds"
            )
            if (provider.type == ProviderType.GEMINI) {
                runGeminiChannel(
                    provider, activeApiKey, model, prompt, size, seconds,
                    outputPath, timeoutSeconds, context.sessionId, cursor
                )
            } else {
                runOpenAIChannel(
                    provider, activeApiKey, model, prompt, size, seconds,
                    outputPath, timeoutSeconds, context.sessionId, cursor
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            if (activeApiKey.isNotEmpty() && enriched.isKeySwitchFailure()) {
                keyRotator.reportFailure(lastProviderId, context.sessionId, activeApiKey)
            }
            FileLogger.e(TAG, "generateVideo 失败", enriched)
            AILogger.logError(context.sessionId, lastProviderId, enriched, cursor.seq)
            ToolResult.Error(enriched.message ?: "视频生成调用失败", "VIDEO_GEN_FAILED")
        }
    }

    private suspend fun resolveVideoGenProvider(): AIProviderConfig {
        val providerId = videoGenModelSettingsRepository.getVideoGenProviderId().trim()
        val model = videoGenModelSettingsRepository.getVideoGenModel().trim()
        if (providerId.isEmpty() || model.isEmpty()) {
            throw IllegalStateException("未配置视频模型：请到「设置 → 默认模型 → 视频模型」中选择支持视频生成的模型（如 sora-2 / veo-3）。")
        }
        val config = aiProviderRepository.getProviderById(providerId)
            ?: throw IllegalStateException("视频模型配置的供应商不存在或已被删除，请到「设置 → 默认模型 → 视频模型」重新选择。")
        if (!config.isEnabled) throw IllegalStateException("视频模型配置的供应商「${config.name}」未启用。")
        if (!config.hasUsableApiKey) throw IllegalStateException("视频模型配置的供应商「${config.name}」未填写 API Key。")
        return config.copy(selectedModel = model)
    }

    /** OpenAI 兼容通道：POST /v1/videos → GET /v1/videos/{id} → 下载成片。 */
    private suspend fun runOpenAIChannel(
        provider: AIProviderConfig,
        apiKey: String,
        model: String,
        prompt: String,
        size: String?,
        seconds: Int?,
        outputPath: String?,
        timeoutSeconds: Int,
        sessionId: String?,
        cursor: LogCursor
    ): ToolResult {
        val authorization = "Bearer $apiKey"
        val headers = resolveCustomHeaders(provider.customHeaders, sessionId, apiKey)
        val createUrl = if (provider.useFullUrl) provider.baseUrl else joinUrl(provider.baseUrl, "v1/videos")
        val body = linkedMapOf<String, Any?>("model" to model, "prompt" to prompt)
        // OpenAI 官方把 seconds 定义成字符串枚举（"4" / "8" / "12"），聚合网关通常照抄。
        seconds?.let { body["seconds"] = it.toString() }
        size?.let { body["size"] = it }

        cursor.seq = AILogger.logRequest(sessionId, provider.id, model, "POST", createUrl, body)
        val created = openAIApi.createVideo(createUrl, authorization, headers, body)
        AILogger.logResponse(sessionId, provider.id, created, cursor.seq)

        val videoId = created.str("id")
        if (videoId.isNullOrBlank()) {
            // 少数网关提交即返回成片直链，没有任务 id，直接下载即可。
            val direct = extractVideoUrl(created)
            if (direct.isNullOrBlank()) {
                throw IllegalStateException(
                    "视频任务创建失败：响应缺少 id（${created.toString().take(300)}）"
                )
            }
            return downloadAndPersist(
                provider, model, direct, null, authorization, headers, outputPath
            )
        }

        val pollUrl = joinUrl(provider.baseUrl, "v1/videos/$videoId")
        val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
        while (true) {
            cursor.seq = AILogger.logRequest(sessionId, provider.id, model, "GET", pollUrl, null)
            val polled = openAIApi.getVideo(pollUrl, authorization, headers)
            AILogger.logResponse(sessionId, provider.id, polled, cursor.seq)
            val status = polled.str("status")?.lowercase()
            FileLogger.i(TAG, "generateVideo 轮询 $videoId status=$status")
            when (status) {
                "failed", "error", "cancelled", "canceled", "expired" -> {
                    val reason = extractErrorMessage(polled) ?: "视频生成失败（status=$status）"
                    return ToolResult.Error(reason, "VIDEO_GEN_FAILED")
                }
                "completed", "succeeded", "success", "done" -> {
                    val direct = extractVideoUrl(polled)
                    val contentUrl = joinUrl(provider.baseUrl, "v1/videos/$videoId/content")
                    return downloadAndPersist(
                        provider, model, direct, contentUrl, authorization, headers, outputPath
                    )
                }
            }
            if (status == null) {
                // 没有 status 字段的网关：有直链就当完成，没有就继续等。
                extractVideoUrl(polled)?.let { direct ->
                    return downloadAndPersist(
                        provider, model, direct, null, authorization, headers, outputPath
                    )
                }
            }
            if (System.currentTimeMillis() + POLL_INTERVAL_MS > deadline) {
                return ToolResult.Error(
                    "等待视频生成超时（${timeoutSeconds} 秒）。任务 $videoId 可能仍在渠道后台生成，" +
                        "可稍后重试或到渠道后台查看。",
                    "VIDEO_GEN_TIMEOUT"
                )
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /** Gemini / Veo 通道：predictLongRunning → 轮询 operation → 下载 uri。 */
    private suspend fun runGeminiChannel(
        provider: AIProviderConfig,
        apiKey: String,
        model: String,
        prompt: String,
        size: String?,
        seconds: Int?,
        outputPath: String?,
        timeoutSeconds: Int,
        sessionId: String?,
        cursor: LogCursor
    ): ToolResult {
        if (provider.useFullUrl) {
            throw IllegalStateException(
                "视频模型走 Gemini/Veo 时不能用「完整 URL」模式：轮询需要按 baseUrl 派生 operation 地址，" +
                    "请在该供应商设置里关闭完整 URL。"
            )
        }
        val headers = resolveCustomHeaders(provider.customHeaders, sessionId, apiKey)
        val createUrl = joinUrl(provider.baseUrl, "v1beta/models/$model:predictLongRunning")
        val instance = linkedMapOf<String, Any?>("prompt" to prompt)
        val params = linkedMapOf<String, Any?>()
        aspectRatioFor(size)?.let { params["aspectRatio"] = it }
        seconds?.let { params["durationSeconds"] = it }
        val body = linkedMapOf<String, Any?>("instances" to listOf(instance))
        if (params.isNotEmpty()) body["parameters"] = params

        cursor.seq = AILogger.logRequest(sessionId, provider.id, model, "POST", createUrl, body)
        val created = geminiApi.postJson(createUrl, apiKey, headers, body)
        AILogger.logResponse(sessionId, provider.id, created, cursor.seq)
        val operation = created.str("name")
            ?: throw IllegalStateException(
                "Veo 任务创建失败：响应缺少 operation name（${created.toString().take(300)}）"
            )

        val pollUrl = joinUrl(provider.baseUrl, "v1beta/$operation")
        val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
        while (true) {
            cursor.seq = AILogger.logRequest(sessionId, provider.id, model, "GET", pollUrl, null)
            val polled = geminiApi.getJson(pollUrl, apiKey, headers)
            AILogger.logResponse(sessionId, provider.id, polled, cursor.seq)
            val done = polled.get("done")?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.asBoolean == true
            FileLogger.i(TAG, "generateVideo(Veo) 轮询 $operation done=$done")
            if (done) {
                extractErrorMessage(polled)?.let { return ToolResult.Error(it, "VIDEO_GEN_FAILED") }
                val uri = extractVeoUri(polled)
                    ?: return ToolResult.Error(
                        "Veo 任务已完成但未返回视频地址：${polled.toString().take(400)}",
                        "EMPTY_RESULT"
                    )
                return downloadAndPersist(
                    provider, model, withGeminiKey(uri, apiKey), null, null, headers, outputPath
                )
            }
            if (System.currentTimeMillis() + POLL_INTERVAL_MS > deadline) {
                return ToolResult.Error(
                    "等待视频生成超时（${timeoutSeconds} 秒）。任务 $operation 可能仍在渠道后台生成。",
                    "VIDEO_GEN_TIMEOUT"
                )
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /**
     * 下载成片并落盘：优先用任务对象里的直链（[directUrl]），没有才回落到渠道的内容端点
     * （[fallbackUrl]，OpenAI 的 `/v1/videos/{id}/content`）。
     */
    private fun downloadAndPersist(
        provider: AIProviderConfig,
        model: String,
        directUrl: String?,
        fallbackUrl: String?,
        authorization: String?,
        extraHeaders: Map<String, String>,
        outputPath: String?
    ): ToolResult {
        val url = directUrl ?: fallbackUrl
            ?: throw IllegalStateException("渠道未返回可下载的视频地址")
        val builder = Request.Builder().url(url).get()
        // 只对渠道自身域名带鉴权头：直链常在第三方 CDN 上，别把 Key 送过去。
        if (!authorization.isNullOrBlank() && isSameHost(url, provider.baseUrl)) {
            builder.header("Authorization", authorization)
        }
        extraHeaders.forEach { (key, value) -> builder.header(key, value) }

        httpClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val detail = runCatching { response.body?.string()?.take(400) }.getOrNull()
                throw IOException(
                    "下载视频失败 HTTP ${response.code}" +
                        if (detail.isNullOrBlank()) "" else "：$detail"
                )
            }
            val body = response.body ?: throw IOException("视频响应体为空")
            val contentLength = body.contentLength()
            if (contentLength > MAX_VIDEO_BYTES) {
                throw IOException("视频超过 ${MAX_VIDEO_BYTES / 1024 / 1024}MB 限制")
            }
            val container = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            val format = formatForContentType(container)
            val basePath = outputPath ?: createDefaultBasePath()
            val targetPath = ensureExtension(basePath, format)
            val overwrite = outputPath != null
            val written = try {
                body.byteStream().use { input ->
                    fileAccess.writeStream(
                        targetPath,
                        SizeLimitedInputStream(input, MAX_VIDEO_BYTES),
                        overwrite = overwrite
                    )
                }
            } catch (e: Exception) {
                runCatching { fileAccess.delete(targetPath) }
                throw e
            }
            if (written <= 0L) {
                runCatching { fileAccess.delete(targetPath) }
                throw IOException("下载到的视频为空")
            }
            val mime = mimeForFormat(format)
            val displayPath = fileAccess.toDisplayPath(targetPath)
            val localFile = fileAccess.copyToLocal(targetPath)
            val fileName = targetPath.substringAfterLast('/')
            val sizeBytes = runCatching { fileAccess.fileSize(targetPath) }.getOrDefault(written)
            val content = buildString {
                append("已生成视频并保存至 ").append(displayPath)
                appendLine()
                append("模型：").append(model).append("，格式：").append(mime)
                append("，大小：").append(formatSize(sizeBytes))
            }
            val fileObject = KJsonObject(
                mapOf(
                    "path" to JsonPrimitive(displayPath),
                    "local_path" to JsonPrimitive(localFile.absolutePath),
                    "name" to JsonPrimitive(fileName),
                    "mime_type" to JsonPrimitive(mime),
                    "size_bytes" to JsonPrimitive(sizeBytes),
                    "is_image" to JsonPrimitive(false)
                )
            )
            return ToolResult.Success(
                KJsonObject(
                    mapOf(
                        "status" to JsonPrimitive("generated"),
                        "content" to JsonPrimitive(content),
                        "video_path" to JsonPrimitive(displayPath),
                        "model" to JsonPrimitive(model),
                        "size_bytes" to JsonPrimitive(sizeBytes),
                        "files" to KJsonArray(listOf(fileObject))
                    )
                )
            )
        }
    }

    private fun createDefaultBasePath(): String =
        "$DEFAULT_OUTPUT_DIR/gen_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"

    /** 输出路径派生：已有同名扩展名则保留，否则补上真实格式后缀。 */
    private fun ensureExtension(basePath: String, format: String): String {
        val slash = basePath.lastIndexOf('/')
        val dot = basePath.lastIndexOf('.').takeIf { it > slash } ?: -1
        return if (dot > 0) basePath else "$basePath.$format"
    }

    private fun formatForContentType(contentType: String?): String = when {
        contentType == null -> FORMAT_MP4
        contentType.contains("webm") -> FORMAT_WEBM
        contentType.contains("quicktime") -> FORMAT_MOV
        contentType.contains("matroska") -> FORMAT_MKV
        else -> FORMAT_MP4
    }

    private fun mimeForFormat(format: String): String = when (format) {
        FORMAT_WEBM -> "video/webm"
        FORMAT_MOV -> "video/quicktime"
        FORMAT_MKV -> "video/x-matroska"
        else -> "video/mp4"
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
        bytes >= 1024L -> String.format(Locale.US, "%.0fKB", bytes / 1024.0)
        else -> "${bytes}B"
    }

    private fun isSameHost(url: String, baseUrl: String): Boolean = runCatching {
        URI(url).host.equals(URI(baseUrl).host, ignoreCase = true)
    }.getOrDefault(true)

    /** 直链下载：给 Gemini 的 uri 补上 key 参数（官方要求）时避免重复追加。 */
    private fun withGeminiKey(uri: String, apiKey: String): String {
        if (apiKey.isBlank() || uri.contains("key=")) return uri
        val separator = if (uri.contains('?')) '&' else '?'
        return "$uri${separator}key=$apiKey"
    }

    private fun aspectRatioFor(size: String?): String? {
        val normalized = size?.trim()?.lowercase() ?: return null
        val parts = normalized.split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        if (width <= 0 || height <= 0) return null
        return when {
            width == height -> "1:1"
            width > height -> "16:9"
            else -> "9:16"
        }
    }

    /** OpenAI 视频任务里的成片直链：顶层字段优先，其次常见容器里的第一项。 */
    private fun extractVideoUrl(obj: GsonObject): String? {
        for (key in URL_KEYS) {
            obj.str(key)?.let { return it }
        }
        for (container in listOf("data", "output", "result", "video", "videos", "content")) {
            val element = obj.get(container) ?: continue
            val first: GsonElement? = when {
                element.isJsonArray -> element.asJsonArray.firstOrNull()
                element.isJsonObject -> element
                else -> null
            }
            pickUri(first)?.let { return it }
        }
        return null
    }

    /** Veo operation 结果里的视频地址：兼容 generatedSamples / generatedVideos / predictions 等形状。 */
    private fun extractVeoUri(obj: GsonObject): String? {
        val response = obj.get("response")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        response.get("generateVideoResponse")?.takeIf { it.isJsonObject }?.asJsonObject?.let { gvr ->
            for (container in listOf("generatedSamples", "generatedVideos", "predictions", "videos")) {
                (gvr.get(container) as? JsonArray)?.forEach { element ->
                    pickUri(element)?.let { return it }
                }
            }
        }
        for (container in listOf("generatedSamples", "generatedVideos", "predictions", "videos")) {
            (response.get(container) as? JsonArray)?.forEach { element ->
                pickUri(element)?.let { return it }
            }
        }
        return pickUri(response)
    }

    private fun pickUri(element: GsonElement?): String? {
        val obj = element?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        obj.get("video")?.takeIf { it.isJsonObject }?.asJsonObject?.let { video ->
            for (key in URL_KEYS) {
                video.get(key)?.takeIf { it.isJsonPrimitive }?.asString
                    ?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        for (key in URL_KEYS) {
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun extractErrorMessage(obj: GsonObject): String? {
        obj.get("error")?.let { error ->
            if (error.isJsonObject) {
                error.asJsonObject.str("message")?.let { return it }
            }
            if (error.isJsonPrimitive) {
                error.asString.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        obj.str("message")?.let { return it }
        obj.str("failure_reason")?.let { return it }
        obj.str("error_message")?.let { return it }
        (obj.get("errors") as? JsonArray)?.firstOrNull()?.let { first ->
            if (first.isJsonObject) first.asJsonObject.str("message")?.let { return it }
        }
        return null
    }

    private fun GsonObject.str(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

    /** 轮询序号游标：各通道内部写入，调用方在异常兜底时读它记错误日志。 */
    private class LogCursor(var seq: Int = 0)

    /** 边读边卡上限，避免大视频把内存吃满。 */
    private class SizeLimitedInputStream(
        private val delegate: InputStream,
        private val limit: Long
    ) : InputStream() {
        private var total = 0L

        override fun read(): Int {
            val value = delegate.read()
            if (value >= 0) {
                total += 1
                checkLimit()
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = delegate.read(b, off, len)
            if (read > 0) {
                total += read
                checkLimit()
            }
            return read
        }

        private fun checkLimit() {
            if (total > limit) {
                throw IOException("视频超过 ${limit / 1024 / 1024}MB 限制")
            }
        }

        override fun close() = delegate.close()
    }

    internal companion object {
        const val TAG = "GenerateVideoTool"
        const val DEFAULT_OUTPUT_DIR = "~/.aiwx/generated-videos"
        const val DEFAULT_TIMEOUT_SECONDS = 600
        const val MIN_TIMEOUT_SECONDS = 30
        const val MAX_TIMEOUT_SECONDS = 1800
        const val MAX_VIDEO_BYTES = 200L * 1024 * 1024
        const val POLL_INTERVAL_MS = 5_000L
        const val FORMAT_MP4 = "mp4"
        const val FORMAT_WEBM = "webm"
        const val FORMAT_MOV = "mov"
        const val FORMAT_MKV = "mkv"
        private val URL_KEYS = listOf("url", "video_url", "output_url", "download_url", "content_url", "uri", "gcsUri")
    }
}