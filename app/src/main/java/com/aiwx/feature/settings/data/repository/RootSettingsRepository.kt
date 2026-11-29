package com.aiwx.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.aiwx.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.rootSettingsDataStore by preferencesDataStore(
    name = "root_settings_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/** Root 权限范围快照（UI 与 Gateway 共用）。总开关在 [com.aiwx.feature.agent.domain.root.RootConsentStore]。 */
data class RootSettings(
    /** 允许访问其他应用数据：开启后 /data/data 等目录的写类操作不再逐条询问。 */
    val allowOtherAppsData: Boolean = false,
    /** 跳过逐次确认：开启后命中策略询问的命令直接执行（设备风险自担）。 */
    val skipConfirmation: Boolean = false
)

/**
 * Root 权限设置。
 *
 * 三个开关各自独立持久化；[RootSettings] 是合并快照，供
 * [com.aiwx.feature.agent.domain.root.RootCommandGateway] 与设置页消费。
 */
@Singleton
class RootSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val OTHER_APPS_KEY = booleanPreferencesKey("root_allow_other_apps_data")
        val SKIP_CONFIRM_KEY = booleanPreferencesKey("root_skip_confirmation")
    }

    private val otherAppsFlow = context.rootSettingsDataStore.data.map { it[OTHER_APPS_KEY] ?: false }
    private val skipConfirmFlow = context.rootSettingsDataStore.data.map { it[SKIP_CONFIRM_KEY] ?: false }

    /** 合并快照；Gateway 每次执行前读一次，避免缓存漂移。 */
    val settingsFlow: Flow<RootSettings> = combine(otherAppsFlow, skipConfirmFlow) { o, s ->
        RootSettings(allowOtherAppsData = o, skipConfirmation = s)
    }

    /**
     * 读一次当前设置。必须用 [first] 而不是 `collect`——DataStore 的 flow 永不完成，
     * `collect` 会一直挂起，调用方（RootCommandGateway）每次执行 root 命令都会卡死在这里。
     */
    suspend fun snapshot(): RootSettings = settingsFlow.first()

    suspend fun setAllowOtherAppsData(value: Boolean) =
        context.rootSettingsDataStore.edit { it[OTHER_APPS_KEY] = value }

    suspend fun setSkipConfirmation(value: Boolean) =
        context.rootSettingsDataStore.edit { it[SKIP_CONFIRM_KEY] = value }
}
