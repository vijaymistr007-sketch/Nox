package com.aiwx.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aiwx.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.keyRotationDataStore by preferencesDataStore(
    name = "key_rotation_state",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Key 轮换状态的持久化：顺序游标 + 冷却截止时间。
 *
 * 为什么需要持久化：轮换游标和冷却如果只存在内存里，App 重启就回到第一个 Key，
 * 用户刚用完的 Key 会被立刻重新选中，等于「重启即失效」。
 *
 * 读写模型：DataStore 是异步的，而 [ProviderKeyRotator.activeKey] 是同步 API（在请求路径上），
 * 所以这里维护一份内存快照供同步读，写入时异步落盘。启动时加载一次，加载完成前读到的是默认值。
 */
@Singleton
class KeyRotationStateStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) : KeyRotationState {

    private companion object {
        val CURSORS_KEY = stringPreferencesKey("cursors")
        val COOLDOWNS_KEY = stringPreferencesKey("cooldowns")
        const val SEPARATOR = "\u0000"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cursors: Map<String, Int> = emptyMap()

    @Volatile
    private var cooldowns: Map<String, Long> = emptyMap()

    init {
        scope.launch {
            runCatching {
                val prefs = context.keyRotationDataStore.data.first()
                cursors = decodeIntMap(prefs[CURSORS_KEY])
                cooldowns = decodeLongMap(prefs[COOLDOWNS_KEY])
            }
        }
    }

    /** 当前游标（该 provider 下一个该用的 Key 下标）。 */
    override fun cursor(providerId: String): Int = cursors[providerId] ?: 0

    /** 冷却截止时间戳；0 表示未冷却。 */
    override fun cooldownUntil(providerId: String, key: String): Long =
        cooldowns[stateKey(providerId, key)] ?: 0L

    override fun setCursor(providerId: String, index: Int) {
        cursors = cursors + (providerId to index)
        persistCursors()
    }

    override fun setCooldown(providerId: String, key: String, until: Long) {
        cooldowns = cooldowns + (stateKey(providerId, key) to until)
        persistCooldowns()
    }

    /** 清掉该 provider 的全部冷却：一轮轮完、重新从第一个开始时调用。 */
    override fun clearCooldowns(providerId: String) {
        val prefix = "$providerId$SEPARATOR"
        val filtered = cooldowns.filterKeys { !it.startsWith(prefix) }
        if (filtered.size == cooldowns.size) return
        cooldowns = filtered
        persistCooldowns()
    }

    private fun persistCursors() {
        val snapshot = cursors
        scope.launch {
            runCatching {
                context.keyRotationDataStore.edit { prefs ->
                    prefs[CURSORS_KEY] = json.encodeToString(snapshot)
                }
            }
        }
    }

    private fun persistCooldowns() {
        val snapshot = cooldowns
        scope.launch {
            runCatching {
                context.keyRotationDataStore.edit { prefs ->
                    prefs[COOLDOWNS_KEY] = json.encodeToString(snapshot)
                }
            }
        }
    }

    private fun stateKey(providerId: String, key: String): String =
        "$providerId$SEPARATOR${key.hashCode()}"

    private fun decodeIntMap(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, Int>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun decodeLongMap(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, Long>>(raw)
        }.getOrDefault(emptyMap())
    }
}
