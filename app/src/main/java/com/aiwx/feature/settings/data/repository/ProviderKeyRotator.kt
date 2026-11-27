package com.aiwx.feature.settings.data.repository

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.settings.domain.model.AIProviderConfig
import com.aiwx.feature.settings.domain.model.KeyRotationStrategy
import com.aiwx.feature.settings.domain.model.ProviderKey
import javax.inject.Inject
import javax.inject.Singleton

/** 一次 Key 切换的结果：新 Key、它在配置里的序号（1 起）、总数。 */
data class KeySwitchResult(
    val newKey: String,
    val newIndex: Int,
    val total: Int
)

/**
 * 多 Key 调度：顺序轮换 / 加权轮询 + 失败冷却 + 会话粘性。
 *
 * 顺序策略（[KeyRotationStrategy.SEQUENTIAL]）的语义是**游标推进**：
 * 当前 Key 失败后游标 +1 用下一个；走到最后一个再失败就绕回第一个并清空全部冷却，
 * 开始新一轮。游标与冷却都持久化在 [KeyRotationStateStore]，App 重启后接着上次的位置，
 * 不会退回第一个 Key。
 *
 * 轮询策略（[KeyRotationStrategy.ROUND_ROBIN]）用平滑加权轮询分配新会话的起始 Key，
 * 同一会话内仍粘住同一个 Key 以保住服务端 prompt 缓存。
 */
@Singleton
class ProviderKeyRotator @Inject constructor(
    private val stateStore: KeyRotationState
) {

    /** 由最近一次 [activeKey] 记录的 provider Key 配置，供失败上报时读取候选与冷却时长。 */
    private data class KeySetup(
        val keys: List<ProviderKey>,
        val strategy: KeyRotationStrategy,
        val cooldownMillis: Long
    )

    private val lock = Any()

    private val setups = mutableMapOf<String, KeySetup>()

    /** providerId → Key 值 → 平滑加权轮询的当前权重（运行时内存态）。 */
    private val weightedState = mutableMapOf<String, MutableMap<String, Long>>()

    /** providerId → 最近一次选中的 Key，供余额查询等旁路请求取「当前活动 Key」。 */
    private val lastSelected = mutableMapOf<String, String>()

    /**
     * providerId + sessionId → 该会话粘住的 Key。会话数量无上界，用访问序 LRU 兜住内存，
     * 被淘汰的老会话下次请求重新分配 Key 即可，没有正确性问题。
     */
    private val sessionKeys = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_TRACKED_SESSIONS
    }

    /**
     * 取 [config] 在 [sessionId] 上当前该用的 Key；没有任何可用 Key 时返回 null。
     * 同时把该 provider 的 Key 配置快照下来，供后续 [reportFailure] 使用。
     */
    fun activeKey(config: AIProviderConfig, sessionId: String?): String? {
        val keys = config.effectiveApiKeys
        if (keys.isEmpty()) return null
        synchronized(lock) {
            setups[config.id] = KeySetup(
                keys = keys,
                strategy = config.keyRotationStrategy,
                cooldownMillis = config.keyCooldownMinutes.coerceAtLeast(0) * 60_000L
            )

            val bindKey = sessionId?.let { sessionBinding(config.id, it) }
            val bound = bindKey?.let { sessionKeys[it] }
            if (bound != null && keys.any { it.value == bound } && !isCoolingDown(config.id, bound)) return bound

            val chosen = pick(config.id, keys, config.keyRotationStrategy, exclude = emptySet()) ?: return null
            if (bindKey != null) sessionKeys[bindKey] = chosen
            lastSelected[config.id] = chosen
            return chosen
        }
    }

    /**
     * 只读地取该 provider 当前活动的 Key：不建会话绑定、不推进轮询游标。
     * 供余额查询这类旁路请求使用——它们要反映「聊天正在用哪个 Key」，而不该干扰轮换节奏。
     */
    fun currentKey(config: AIProviderConfig): String? {
        val keys = config.effectiveApiKeys
        if (keys.isEmpty()) return null
        synchronized(lock) {
            val last = lastSelected[config.id]
            if (last != null && keys.any { it.value == last } && !isCoolingDown(config.id, last)) return last
            val cursor = stateStore.cursor(config.id).coerceIn(0, keys.lastIndex)
            val ordered = keys.drop(cursor) + keys.take(cursor)
            return ordered.firstOrNull { !isCoolingDown(config.id, it.value) }?.value ?: keys.first().value
        }
    }

    /**
     * 上报一次可归因于 [key] 的失败：游标推进到下一个 Key、把 [key] 打入冷却并重绑会话。
     *
     * 走到最后一个 Key 再失败时绕回第一个并清空全部冷却——这是「一轮用完了，重新开始」的语义，
     * 否则最后一个 Key 会一直卡在那里，前面的 Key 冷却结束后也轮不到。
     *
     * [triedKeys] 为本次请求已试过的 Key（含 [key] 自身）。整轮都试过时返回 null 让本次请求失败，
     * 但状态已重置，下一次请求从第一个 Key 重新开始。
     */
    fun reportFailure(
        providerId: String,
        sessionId: String?,
        key: String,
        triedKeys: Set<String> = emptySet()
    ): KeySwitchResult? {
        synchronized(lock) {
            val setup = setups[providerId] ?: return null
            val keys = setup.keys
            if (keys.none { it.value == key }) return null
            if (keys.size <= 1) return null

            // 本轮全部试过：不再切换，重置状态让下次从第一个开始。
            if (triedKeys.size >= keys.size) {
                stateStore.clearCooldowns(providerId)
                stateStore.setCursor(providerId, 0)
                FileLogger.i(TAG, "Key 轮换：本轮已全部试过，重置游标 provider=$providerId")
                return null
            }

            val currentIndex = keys.indexOfFirst { it.value == key }.coerceAtLeast(0)
            val nextIndex = (currentIndex + 1) % keys.size

            if (setup.cooldownMillis > 0) {
                stateStore.setCooldown(providerId, key, System.currentTimeMillis() + setup.cooldownMillis)
            }

            // 绕回起点：一圈轮完，清空冷却重新开始。
            if (nextIndex == 0) {
                stateStore.clearCooldowns(providerId)
                FileLogger.i(TAG, "Key 轮换：已到最后一个，绕回第一个并清空冷却 provider=$providerId")
            }

            val next = keys[nextIndex]
            stateStore.setCursor(providerId, nextIndex)
            sessionId?.let { sessionKeys[sessionBinding(providerId, it)] = next.value }
            lastSelected[providerId] = next.value
            FileLogger.i(
                TAG,
                "Key 切换 provider=$providerId ${key.masked()} → ${next.value.masked()} (第 ${nextIndex + 1}/${keys.size} 个)"
            )
            return KeySwitchResult(newKey = next.value, newIndex = nextIndex + 1, total = keys.size)
        }
    }

    /**
     * 按策略挑一个可选 Key：排除 [exclude]（本次已试过）与处于冷却中的 Key，权重 ≤ 0 的也不参与。
     *
     * 顺序策略从持久化游标位置开始按原顺序找第一个可用的；全部在冷却时清空冷却再从头找，
     * 对应「一轮用完，重新开始」。
     */
    private fun pick(
        providerId: String,
        keys: List<ProviderKey>,
        strategy: KeyRotationStrategy,
        exclude: Set<String>
    ): String? {
        val participants = keys.filter {
            it.weight > 0 && it.value !in exclude && !isCoolingDown(providerId, it.value)
        }
        return when (strategy) {
            KeyRotationStrategy.SEQUENTIAL -> {
                val cursor = stateStore.cursor(providerId).coerceIn(0, keys.lastIndex)
                val ordered = keys.drop(cursor) + keys.take(cursor)
                val found = ordered.firstOrNull {
                    it.weight > 0 && it.value !in exclude && !isCoolingDown(providerId, it.value)
                }
                if (found != null) {
                    found.value
                } else {
                    // 全部冷却：清空冷却，从游标位置重新开始。
                    stateStore.clearCooldowns(providerId)
                    ordered.firstOrNull { it.weight > 0 && it.value !in exclude }?.value
                }
            }

            KeyRotationStrategy.ROUND_ROBIN ->
                if (participants.isEmpty()) null else weightedRoundRobin(providerId, participants)
        }
    }

    /**
     * 平滑加权轮询（SWRR）：每轮给各候选加上自身权重、取当前权重最大者，再给选中者减去候选总权重。
     * 无需按权重展开成虚拟列表，权重可到百万级；分布均匀且不会一直落在同一个 Key 上。
     */
    private fun weightedRoundRobin(providerId: String, participants: List<ProviderKey>): String {
        val current = weightedState.getOrPut(providerId) { mutableMapOf() }
        var total = 0L
        var best = participants.first()
        var bestWeight = Long.MIN_VALUE
        for (candidate in participants) {
            val next = (current[candidate.value] ?: 0L) + candidate.weight
            current[candidate.value] = next
            total += candidate.weight
            if (next > bestWeight) {
                bestWeight = next
                best = candidate
            }
        }
        current[best.value] = (current[best.value] ?: 0L) - total
        return best.value
    }

    private fun isCoolingDown(providerId: String, key: String): Boolean {
        val until = stateStore.cooldownUntil(providerId, key)
        return until > 0L && System.currentTimeMillis() < until
    }

    private fun sessionBinding(providerId: String, sessionId: String) = "$providerId\u0000$sessionId"

    /** 日志脱敏：只留末 4 位，避免把完整 Key 写进日志文件。 */
    private fun String.masked(): String = if (length <= 4) "****" else "****${takeLast(4)}"

    private companion object {
        const val TAG = "ProviderKeyRotator"
        const val MAX_TRACKED_SESSIONS = 200
    }
}
