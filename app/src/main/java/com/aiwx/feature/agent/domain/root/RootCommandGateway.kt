package com.aiwx.feature.agent.domain.root

import com.aiwx.core.util.FileLogger
import com.aiwx.feature.settings.data.repository.RootSettingsRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * root 执行的唯一入口。
 *
 * 顺序固定：分词 → 解析路径 → 策略判定（DENY 优先）→ 授权表 → 必要时弹窗 → su 执行 → 审计。
 * 任何一步失败都不会退回普通权限执行。
 */
@Singleton
class RootCommandGateway @Inject constructor(
    private val suRunner: SuRunner,
    private val pathResolver: RootPathResolver,
    private val policyEngine: RootPolicyEngine,
    private val grantStore: RootGrantStore,
    private val approvalManager: RootApprovalManager,
    private val consentStore: RootConsentStore,
    private val settingsRepository: RootSettingsRepository
) {
    private companion object {
        const val TAG = "RootGateway"
    }

    suspend fun execute(
        command: String,
        sessionId: String,
        timeoutMs: Long
    ): Result<RootExecResult> {
        val tokenized = RootTokenizer.tokenize(command)
        if (tokenized is RootTokenizer.Result.Rejected) {
            audit(command, emptyList(), "REJECTED", tokenized.reason, null)
            return Result.failure(IllegalArgumentException(tokenized.reason))
        }
        val argv = (tokenized as RootTokenizer.Result.Ok).argv

        val settings = settingsRepository.snapshot()
        // 总开关只在设置页控制：GRANTED 之外（含从未设置过的 UNKNOWN）一律拒绝，
        // 避免「没开过开关却静默拿到 root」。
        if (consentStore.current() != RootConsent.GRANTED) {
            audit(command, argv, "DISABLED", "Root 权限开关未开启", null)
            return Result.failure(SecurityException("root 权限未开启；请到「设置 → Root 权限」开启后重试"))
        }

        if (!suRunner.isAvailable()) {
            val diag = suRunner.lastDiagnosis
            audit(command, argv, "NO_ROOT", "设备未提供可用的 su", null)
            return Result.failure(
                IllegalStateException(
                    "未获得 root：设备上找不到可用的 su，或尚未授权" +
                        if (diag.isNotBlank()) "\n诊断：$diag" else ""
                )
            )
        }

        val verdict = policyEngine.evaluate(argv, settings.allowOtherAppsData) { pathResolver.resolve(it) }
        when (verdict) {
            is RootVerdict.Deny -> {
                audit(command, argv, "DENY", verdict.reason, null)
                return Result.failure(SecurityException("已拦截：${verdict.reason}"))
            }
            is RootVerdict.Allow -> {
                audit(command, argv, "ALLOW", verdict.reason, "builtin")
                return runArgv(argv, timeoutMs)
            }
            is RootVerdict.Ask -> {
                // 跳过逐次确认（设置页开关）：接受过风险告知后，命中询问的命令直接执行。
                if (settings.skipConfirmation) {
                    audit(command, argv, "ALLOW", verdict.reason, "skip_confirm")
                    return runArgv(argv, timeoutMs)
                }

                // 逐次确认：先查授权表（本次会话 / 始终允许），命中直接执行。
                val pendingTargets = verdict.targets.filter { target ->
                    !grantStore.isGranted(sessionId, target.realPath, target.op)
                }
                if (pendingTargets.isEmpty()) {
                    audit(command, argv, "ALLOW", verdict.reason, "grants")
                    return runArgv(argv, timeoutMs)
                }

                val request = PendingRootApproval(
                    id = UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    argv = argv,
                    targets = verdict.targets,
                    reason = verdict.reason
                )
                when (val choice = approvalManager.awaitApproval(request)) {
                    RootApprovalChoice.DENY -> {
                        audit(command, argv, "USER_DENY", "用户拒绝了本次 root 操作", null)
                        return Result.failure(SecurityException("用户拒绝了本次 root 操作"))
                    }
                    RootApprovalChoice.ONCE -> Unit
                    RootApprovalChoice.SESSION, RootApprovalChoice.ALWAYS -> {
                        pendingTargets.forEach { target ->
                            grantStore.grant(sessionId, target.realPath, target.op, choice)
                        }
                    }
                }
                audit(command, argv, "ALLOW", verdict.reason, "user")
                return runArgv(argv, timeoutMs)
            }
        }
    }

    private suspend fun runArgv(argv: List<String>, timeoutMs: Long): Result<RootExecResult> =
        runCatching { suRunner.run(argv, timeoutMs) }
            .mapCatching { result ->
                if (result.timedOut) throw IllegalStateException("root 命令超时")
                result
            }

    private fun audit(
        rawCommand: String,
        argv: List<String>,
        verdict: String,
        reason: String,
        grantSource: String?
    ) {
        FileLogger.i(
            TAG,
            "audit verdict=$verdict reason=$reason grant=${grantSource ?: "-"} " +
                "argv=[${argv.joinToString(" ")}] raw=${rawCommand.take(300)}"
        )
    }
}
