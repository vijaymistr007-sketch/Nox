package com.aiwx.feature.settings.data.repository

/**
 * Key 轮换状态的读写契约。
 *
 * 抽成接口是为了让 [ProviderKeyRotator] 能在无 Android Context 的单元测试里跑：
 * 生产用 [KeyRotationStateStore]（DataStore 持久化），测试用 [InMemoryKeyRotationState]。
 */
interface KeyRotationState {
    /** 当前游标（该 provider 下一个该用的 Key 下标）。 */
    fun cursor(providerId: String): Int

    /** 冷却截止时间戳；0 表示未冷却。 */
    fun cooldownUntil(providerId: String, key: String): Long

    fun setCursor(providerId: String, index: Int)

    fun setCooldown(providerId: String, key: String, until: Long)

    /** 清掉该 provider 的全部冷却。 */
    fun clearCooldowns(providerId: String)
}

/** 纯内存实现：单元测试与无持久化需求的场景使用。 */
class InMemoryKeyRotationState : KeyRotationState {
    private val cursors = mutableMapOf<String, Int>()
    private val cooldowns = mutableMapOf<String, Long>()

    override fun cursor(providerId: String): Int = cursors[providerId] ?: 0

    override fun cooldownUntil(providerId: String, key: String): Long =
        cooldowns[stateKey(providerId, key)] ?: 0L

    override fun setCursor(providerId: String, index: Int) {
        cursors[providerId] = index
    }

    override fun setCooldown(providerId: String, key: String, until: Long) {
        cooldowns[stateKey(providerId, key)] = until
    }

    override fun clearCooldowns(providerId: String) {
        val prefix = "$providerId\u0000"
        cooldowns.keys.removeAll { it.startsWith(prefix) }
    }

    private fun stateKey(providerId: String, key: String): String =
        "$providerId\u0000${key.hashCode()}"
}
