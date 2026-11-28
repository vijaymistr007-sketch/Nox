package com.aiwx.feature.settings.presentation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiwx.R
import com.aiwx.feature.settings.presentation.RootAccessViewModel
import com.aiwx.core.theme.Spacing
import com.aiwx.core.ui.AppSwitch
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.CheckCircle
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.HelpCircle
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.ThumbsUp

/**
 * Root 权限设置页：设备状态、总开关、权限范围、风险提示。
 *
 * 总开关直接读写 [com.aiwx.feature.agent.domain.root.RootConsentStore]；
 * 范围开关走 [com.aiwx.feature.settings.data.repository.RootSettingsRepository]，
 * Gateway 在每次 root 调用前实时读取。
 */
@Composable
internal fun RootSection() {
    val viewModel: RootAccessViewModel = androidx.hilt.navigation.compose.hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg)
    ) {
        // ── 设备状态 ──
        SettingsGroup {
            SettingsRow(
                icon = when {
                    state.checking -> FeatherIcons.HelpCircle
                    state.available -> FeatherIcons.CheckCircle
                    else -> FeatherIcons.AlertCircle
                },
                iconTint = when {
                    state.checking -> MaterialTheme.colorScheme.onSurfaceVariant
                    state.available -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.error
                },
                title = stringResource(R.string.root_status_title),
                subtitle = when {
                    state.checking -> stringResource(R.string.root_status_checking)
                    state.available -> stringResource(R.string.root_status_ok)
                    else -> stringResource(R.string.root_status_missing)
                },
                onClick = { viewModel.refresh() },
                trailing = {
                    Text(
                        text = stringResource(R.string.root_recheck),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            )
            if (!state.checking && !state.available && state.diagnosis.isNotBlank()) {
                SettingsDivider()
                Text(
                    text = state.diagnosis,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                )
            }
        }

        // ── 基本 ──
        SettingsGroupHeader(text = stringResource(R.string.root_section_basic))
        SettingsGroup {
            SettingsRow(
                icon = FeatherIcons.Terminal,
                title = stringResource(R.string.root_enable_title),
                subtitle = stringResource(R.string.root_enable_desc),
                trailing = {
                    AppSwitch(
                        checked = state.consent == com.aiwx.feature.agent.domain.root.RootConsent.GRANTED,
                        onCheckedChange = { enabled ->
                            if (enabled) viewModel.grantConsent() else viewModel.revokeConsent()
                        }
                    )
                }
            )
        }

        // ── 权限范围 ──
        SettingsGroupHeader(text = stringResource(R.string.root_section_scope))
        SettingsGroup {
            SettingsRow(
                icon = FeatherIcons.Cpu,
                title = stringResource(R.string.root_other_apps_title),
                subtitle = stringResource(R.string.root_other_apps_desc),
                enabled = state.consent == com.aiwx.feature.agent.domain.root.RootConsent.GRANTED,
                trailing = {
                    AppSwitch(
                        checked = state.allowOtherAppsData,
                        onCheckedChange = { viewModel.setAllowOtherAppsData(it) }
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.ThumbsUp,
                title = stringResource(R.string.root_skip_confirm_title),
                subtitle = stringResource(R.string.root_skip_confirm_desc),
                enabled = state.consent == com.aiwx.feature.agent.domain.root.RootConsent.GRANTED,
                trailing = {
                    AppSwitch(
                        checked = state.skipConfirmation,
                        onCheckedChange = { viewModel.setSkipConfirmation(it) }
                    )
                }
            )
        }

        // ── 风险提示 ──
        Spacer(Modifier.height(Spacing.md))
        Text(
            text = stringResource(R.string.root_risk_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.error
        )
        Text(
            text = stringResource(R.string.root_risk_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = Spacing.xl)
        )
    }
}
