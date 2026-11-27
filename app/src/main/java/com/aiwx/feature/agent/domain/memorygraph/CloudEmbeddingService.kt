package com.aiwx.feature.agent.domain.memorygraph

import com.aiwx.core.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 云 embedding：OpenAI 兼容的 `/v1/embeddings`。
 *
 * Operit 也只有云 embedding（没有本地 ONNX），所以这里对齐同一形态：
 * 用户填 endpoint + apiKey + model，未配置时语义检索自动跳过，不影响关键词检索。
 */
@Singleton
class CloudEmbeddingService @Inject constructor() {

    private companion object {
        const val TAG = "CloudEmbedding"
        const val TIMEOUT_SECONDS = 30L
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** 生成单条文本的向量；失败返回 null，调用方按「无语义信号」处理。 */
    suspend fun embed(config: CloudEmbeddingConfig, text: String): FloatArray? = withContext(Dispatchers.IO) {
        if (!config.isReady() || text.isBlank()) return@withContext null
        val url = buildUrl(config.endpoint)
        val body = JSONObject()
            .put("model", config.model)
            .put("input", text.take(8000))
            .toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json".toMediaType()))
            .apply {
                if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}")
            }
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    FileLogger.w(TAG, "embedding 失败 HTTP ${response.code}: ${raw.take(200)}")
                    return@use null
                }
                val json = JSONObject(raw)
                val array = json.optJSONArray("data") ?: return@use null
                if (array.length() == 0) return@use null
                val embedding = array.getJSONObject(0).optJSONArray("embedding") ?: return@use null
                FloatArray(embedding.length()) { embedding.getDouble(it).toFloat() }
            }
        }.onFailure {
            FileLogger.e(TAG, "embedding 请求异常", it)
        }.getOrNull()
    }

    /** endpoint 允许填到 `/v1` 或完整 `/v1/embeddings`，两种都兼容。 */
    private fun buildUrl(endpoint: String): String {
        val trimmed = endpoint.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/embeddings") -> trimmed
            trimmed.endsWith("/v1") -> "$trimmed/embeddings"
            else -> "$trimmed/v1/embeddings"
        }
    }
}
