package com.aiwx.feature.agent.domain.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 单次 su 执行器。
 *
 * 每次调用起一个独立进程，执行完即退出，不常驻、不保持会话。
 * 串行化是为了避免多次 su 在部分设备的授权弹窗上互相踩踏。
 *
 * 兼容性：不同 root 方案的 su 位置与语法不一样——
 * - Magisk / KernelSU / KernelSU Next：`/system/bin/su`（overlay 挂载），支持 `su -c "cmd"`；
 * - 老式 Magisk：`/sbin/su`，支持 `su 0 cmd args`；
 * - KernelSU 的模块目录：`/data/adb/ksu/bin/su`。
 * 因此探测与执行都按「多路径 + 多语法」逐个试，并把每次尝试的结果记进 [lastDiagnosis]，
 * 失败时设置页和工具错误里能直接看到是哪一步被拒（找不到 su / Permission denied / 超时）。
 */
@Singleton
class SuRunner @Inject constructor() {

    private companion object {
        const val MAX_OUTPUT_CHARS = 256 * 1024

        /** 首次探测可能触发 root 管理器的授权弹窗，给足用户点击时间。 */
        const val PROBE_TIMEOUT_MS = 15_000L

        /** 常见 su 路径，按优先级排列；都不存在时回退 PATH 里的 `su`。 */
        val SU_PATHS = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su"
        )
    }

    private val mutex = Mutex()

    /** 最近一次探测的诊断明细（设置页展示，失败时尤其有用）。 */
    @Volatile
    var lastDiagnosis: String = ""
        private set

    /** 探测可用的 su 可执行文件；找不到时回退 `su`（交给 PATH 解析）。 */
    private fun resolveSu(): String =
        SU_PATHS.firstOrNull { runCatching { File(it).canExecute() }.getOrDefault(false) } ?: "su"

    /** `su` 是否可用：能拿到 uid=0 才算就绪。 */
    suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        runCatching { probe() }.getOrDefault(false)
    }

    /**
     * 探测 root：多路径 + 多语法，任一拿到 uid=0 即通过。
     * 失败时把每次尝试的 exitCode 与输出摘要写进 [lastDiagnosis]。
     */
    private suspend fun probe(): Boolean {
        val su = resolveSu()
        val attempts = listOf(
            // 标准语法（Magisk / KernelSU / KernelSU Next 都支持）
            listOf(su, "-c", "id"),
            // 老式语法：su <uid> <command...>，部分 Magisk 版本只认这个
            listOf(su, "0", "id")
        )
        val notes = mutableListOf<String>()
        for (argv in attempts) {
            val r = runRaw(argv, PROBE_TIMEOUT_MS)
            val ok = r.exitCode == 0 && r.output.contains("uid=0")
            notes += "${argv.joinToString(" ")} -> exit=${r.exitCode}" +
                (if (r.timedOut) " timeout" else "") +
                " out=${r.output.take(160).replace('\n', ' ')}"
            if (ok) {
                lastDiagnosis = "su=$su\n" + notes.joinToString("\n")
                return true
            }
        }
        lastDiagnosis = "su=$su\n" + notes.joinToString("\n")
        return false
    }

    suspend fun run(argv: List<String>, timeoutMs: Long): RootExecResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (argv.isEmpty()) return@withContext RootExecResult("命令为空", -1)
            val su = resolveSu()
            val command = argv.joinToString(" ") { RootTokenizer.quote(it) }

            val first = runRaw(listOf(su, "-c", command), timeoutMs)
            if (first.exitCode == 0 || first.timedOut) return@withContext first

            // 标准语法失败：换老式 `su 0 cmd args`（argv 已 token 化，直接展开，不经 shell）。
            val second = runRaw(listOf(su, "0") + argv, timeoutMs)
            if (second.exitCode == 0) return@withContext second

            // 两种都失败：返回信息量更大的那个（通常带 Permission denied / not found）。
            if (second.output.length > first.output.length) second else first
        }
    }

    private fun runRaw(invocation: List<String>, timeoutMs: Long): RootExecResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder(invocation).redirectErrorStream(true).start()
            val builder = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (builder.length < MAX_OUTPUT_CHARS) {
                                builder.append(line).append('\n')
                            }
                        }
                    }
                }
            }
            reader.start()
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            reader.join(2_000)
            RootExecResult(
                output = builder.toString().trimEnd(),
                exitCode = if (finished) process.exitValue() else -1,
                timedOut = !finished
            )
        } catch (e: Exception) {
            RootExecResult(e.message ?: "执行失败", -1)
        } finally {
            process?.destroy()
        }
    }
}
