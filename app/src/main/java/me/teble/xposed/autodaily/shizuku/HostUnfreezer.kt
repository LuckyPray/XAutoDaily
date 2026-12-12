package me.teble.xposed.autodaily.shizuku

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 管理任务期临时防冻结（am unfreeze --sticky）及租约回收。
 *
 * 主进程与 :MSF 分开跟踪：:MSF 重启时仅清理其自身条目，不会误撤主进程保护；
 * 系统明确不支持 unfreeze 或 --sticky 时自动降级，避免反复执行无效命令。
 */
internal class HostUnfreezer(
    private val directory: File,
    private val userId: Int,
) {
    data class CommandResult(
        val success: Boolean,
        val exitCode: Int,
        val timedOut: Boolean,
        val output: String,
        val error: String,
    )

    data class AcquireResult(
        val protected: Boolean,
        val unsupported: Boolean,
        val reason: String = "",
        val commandOutput: String = "",
    )

    private data class Lease(
        val main: HostProcess,
        val extras: MutableSet<HostProcess>,
        val deadlineElapsed: Long,
        var expiresElapsed: Long,
    ) {
        fun allProcesses(): Set<HostProcess> = buildSet {
            add(main)
            addAll(extras)
        }
    }

    private data class RestoreBackoff(val attempts: Int, val nextRetryElapsed: Long)

    private val journalFile = File(directory, "sticky-leases.json")
    private val bootId = runCatching {
        File("/proc/sys/kernel/random/boot_id").readText().trim()
    }.getOrDefault("")
    private val leases = mutableMapOf<String, Lease>()
    private val protectedProcesses = mutableSetOf<HostProcess>()
    private val restoreBackoffs = mutableMapOf<HostProcess, RestoreBackoff>()
    private var journalLoaded: Boolean = false

    @Volatile
    var isUnsupported: Boolean = false
        private set

    @Volatile
    var unsupportedDetail: String = ""
        private set

    init {
        tryLoadJournal()
    }

    @Synchronized
    fun acquire(
        id: String,
        main: HostProcess,
        extras: Set<HostProcess>,
        durationMs: Long,
        ttlMs: Long,
    ): AcquireResult {
        if (isUnsupported) {
            return AcquireResult(
                protected = false,
                unsupported = true,
                reason = "当前系统不支持任务防冻结",
                commandOutput = unsupportedDetail,
            )
        }
        if (bootId.isEmpty()) {
            return AcquireResult(
                protected = false,
                unsupported = false,
                reason = "无法读取开机标识，跳过防冻结",
            )
        }
        if (!tryLoadJournal(createParentIfMissing = true)) {
            return AcquireResult(
                protected = false,
                unsupported = false,
                reason = "无法读取防冻结记录，暂不开启防冻结",
            )
        }
        if (id in leases) {
            return AcquireResult(protected = false, unsupported = false, reason = "任务保护已存在")
        }
        if (!main.isAlive()) {
            return AcquireResult(protected = false, unsupported = false, reason = "宿主主进程已退出")
        }

        val now = SystemClock.elapsedRealtime()
        val lease = Lease(
            main = main,
            extras = mutableSetOf(),
            deadlineElapsed = now + durationMs,
            expiresElapsed = now + minOf(durationMs, ttlMs),
        )
        val mainResult = ensureProtected(main)
        if (!mainResult.success) {
            restoreUnused()
            val reason = if (isUnsupported) {
                "当前系统不支持任务防冻结"
            } else {
                mainResult.error.ifBlank { "防冻结开启失败 (exit=${mainResult.exitCode})" }
            }
            return AcquireResult(
                protected = false,
                unsupported = isUnsupported,
                reason = reason,
                commandOutput = mainResult.output,
            )
        }

        leases[id] = lease
        for (extra in extras) {
            if (extra == main || !extra.isAlive()) continue
            val extraResult = ensureProtected(extra)
            if (extraResult.success) {
                lease.extras.add(extra)
            }
        }
        return AcquireResult(protected = true, unsupported = false, commandOutput = mainResult.output)
    }

    @Synchronized
    fun renewAndAttach(id: String, ttlMs: Long, currentProcesses: Set<HostProcess>): Boolean {
        val lease = leases[id] ?: return false
        val now = SystemClock.elapsedRealtime()
        if (now >= lease.expiresElapsed || now >= lease.deadlineElapsed || !lease.main.isAlive()) {
            return false
        }
        lease.expiresElapsed = minOf(lease.deadlineElapsed, now + ttlMs)
        lease.extras.removeAll { !it.isAlive() }
        if (!isUnsupported) {
            for (proc in currentProcesses) {
                if (proc == lease.main || proc in lease.extras || !proc.isAlive()) continue
                if (ensureProtected(proc).success) {
                    lease.extras.add(proc)
                }
            }
        }
        restoreUnused()
        return true
    }

    @Synchronized
    fun release(id: String): Boolean {
        leases.remove(id)
        restoreUnused(ignoreBackoff = true)
        return !hasPendingRestore()
    }

    @Synchronized
    fun sweep(): List<String> {
        val now = SystemClock.elapsedRealtime()
        val expired = mutableListOf<String>()
        for ((id, lease) in leases) {
            if (now >= lease.expiresElapsed || now >= lease.deadlineElapsed || !lease.main.isAlive()) {
                expired.add(id)
            } else {
                lease.extras.removeAll { !it.isAlive() }
            }
        }
        expired.forEach { leases.remove(it) }
        restoreUnused(ignoreBackoff = false)
        return expired
    }

    @Synchronized
    fun close() {
        leases.clear()
        restoreUnused(ignoreBackoff = true)
    }

    @Synchronized
    fun hasPendingRestore(): Boolean {
        if (!tryLoadJournal()) return true
        val owned = ownedProcesses()
        return protectedProcesses.any { it !in owned }
    }

    private fun ownedProcesses(): Set<HostProcess> =
        leases.values.flatMapTo(mutableSetOf()) { it.allProcesses() }

    private fun ensureProtected(process: HostProcess): CommandResult {
        if (leases.values.any { process == it.main || process in it.extras }) {
            return CommandResult(true, 0, false, "", "")
        }
        if (!process.isAlive()) {
            return CommandResult(false, -1, false, "", "宿主进程已退出")
        }
        if (isUnsupported) {
            return CommandResult(false, -1, false, unsupportedDetail, "系统不支持")
        }
        if (!tryLoadJournal(createParentIfMissing = true)) {
            return CommandResult(false, -1, false, "", "无法读取防冻结恢复记录")
        }
        // 先落盘再执行命令；如果恢复记录写入失败，拒绝启用持续防冻结以免异常退出后丢失恢复依据。
        val added = protectedProcesses.add(process)
        if (added) {
            val persisted = runCatching { writeJournal(protectedProcesses) }
                .onFailure { Log.w(TAG, "写入防冻结记录失败，跳过本次防冻结", it) }
                .isSuccess
            if (!persisted) {
                protectedProcesses.remove(process)
                return CommandResult(false, -1, false, "", "无法写入防冻结恢复记录")
            }
        }
        val result = execAmUnfreeze(process, sticky = true)
        Log.i(TAG, "am unfreeze --sticky ${process.name}/${process.pid}: success=${result.success} exit=${result.exitCode} ${result.error}")
        if (result.success) {
            restoreBackoffs.remove(process)
            return result
        }
        if (!result.timedOut && result.exitCode != 0) {
            if (UNSUPPORTED_PATTERN.containsMatchIn(result.output)) {
                isUnsupported = true
                unsupportedDetail = result.output.take(1024)
            }
            // 命令明确失败未生效，直接移出待恢复集合。
            if (added) {
                protectedProcesses.remove(process)
                runCatching { writeJournal(protectedProcesses) }
                    .onFailure { Log.w(TAG, "更新防冻结记录失败", it) }
            }
        }
        return result
    }

    private fun restoreUnused(ignoreBackoff: Boolean = false) {
        tryLoadJournal()
        val owned = ownedProcesses()
        val candidates = protectedProcesses.filter { it !in owned }
        if (candidates.isEmpty()) return

        val now = SystemClock.elapsedRealtime()
        val removed = mutableSetOf<HostProcess>()
        for (process in candidates) {
            if (!process.isAlive() || isUnsupported) {
                removed.add(process)
                restoreBackoffs.remove(process)
                continue
            }
            if (!ignoreBackoff) {
                val backoff = restoreBackoffs[process]
                if (backoff != null && now < backoff.nextRetryElapsed) continue
            }
            val result = execAmUnfreeze(process, sticky = false)
            Log.i(TAG, "am unfreeze ${process.name}/${process.pid}: success=${result.success} exit=${result.exitCode} ${result.error}")
            if (result.success) {
                removed.add(process)
                restoreBackoffs.remove(process)
            } else if (!result.timedOut && UNSUPPORTED_PATTERN.containsMatchIn(result.output)) {
                isUnsupported = true
                unsupportedDetail = result.output.take(1024)
                removed.add(process)
                restoreBackoffs.remove(process)
            } else {
                // 存活进程的 sticky 状态可能仍生效，保留记录并按指数退避降低重试频率。
                val attempts = (restoreBackoffs[process]?.attempts ?: 0) + 1
                val shift = (attempts - 1).coerceAtMost(4)
                val delayMs = (RESTORE_BASE_BACKOFF_MS shl shift).coerceAtMost(RESTORE_MAX_BACKOFF_MS)
                restoreBackoffs[process] = RestoreBackoff(attempts, SystemClock.elapsedRealtime() + delayMs)
                Log.w(TAG, "解除防冻结失败第 $attempts 次，${delayMs / 1000}s 后重试 ${process.name}/${process.pid}")
            }
        }

        if (removed.isNotEmpty()) {
            protectedProcesses.removeAll(removed)
            if (journalLoaded) {
                runCatching { writeJournal(protectedProcesses) }
                    .onFailure { Log.w(TAG, "写入防冻结恢复记录失败", it) }
            }
        }
    }

    private fun execAmUnfreeze(process: HostProcess, sticky: Boolean): CommandResult {
        if (!HOST_PROCESS_PATTERN.matches(process.name)) {
            return CommandResult(false, -1, false, "", "Unsupported host process")
        }
        val cmd = buildList {
            add("/system/bin/am")
            add("unfreeze")
            if (sticky) add("--sticky")
            add(process.pid.toString())
        }
        return runCommandWithTimeout(cmd, COMMAND_TIMEOUT_MS)
    }

    private fun runCommandWithTimeout(command: List<String>, timeoutMs: Long): CommandResult {
        val output = StringBuffer()
        val readError = AtomicReference<String?>(null)
        var process: Process? = null
        var exitCode = -1
        var timedOut = false
        try {
            process = ProcessBuilder(command).redirectErrorStream(true).start()
            val running = process
            val reader = Thread({
                try {
                    InputStreamReader(running.inputStream, StandardCharsets.UTF_8).use { stream ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count == -1) break
                            val remaining = MAX_OUTPUT_CHARS - output.length
                            if (remaining > 0) output.append(buffer, 0, minOf(count, remaining))
                        }
                    }
                } catch (e: IOException) {
                    readError.set(e.toString())
                }
            }, "xa-am-output").apply {
                isDaemon = true
                start()
            }

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                try {
                    exitCode = running.exitValue()
                    break
                } catch (_: IllegalThreadStateException) {
                    if (System.nanoTime() - deadline >= 0) {
                        timedOut = true
                        running.destroy()
                        break
                    }
                    Thread.sleep(20)
                }
            }
            reader.join(250)
            val text = output.toString().trim()
            if (timedOut) return CommandResult(false, exitCode, true, text, "am timed out")
            if (exitCode != 0) return CommandResult(false, exitCode, false, text, "am failed")
            return CommandResult(true, exitCode, false, text, readError.get().orEmpty())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return CommandResult(false, exitCode, timedOut, output.toString().trim(), "Interrupted")
        } catch (e: Exception) {
            return CommandResult(false, exitCode, timedOut, output.toString().trim(), e.toString())
        } finally {
            process?.destroy()
        }
    }

    private fun tryLoadJournal(createParentIfMissing: Boolean = false): Boolean {
        if (journalLoaded) return true
        if (bootId.isEmpty()) return false
        return try {
            val text = readFileAtomically(journalFile, createParentIfMissing = createParentIfMissing)
            if (text != null) {
                val json = JSONObject(text)
                if (json.optString("bootId") == bootId) {
                    val entries = json.getJSONArray("processes")
                    for (i in 0 until entries.length()) {
                        val obj = entries.getJSONObject(i)
                        val p = HostProcess(
                            pid = obj.getInt("pid"),
                            uid = obj.getInt("uid"),
                            name = obj.getString("name"),
                            startTicks = obj.getLong("start"),
                        )
                        if (p.uid / 100000 == userId && p.isAlive()) {
                            protectedProcesses.add(p)
                        }
                    }
                }
            }
            journalLoaded = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "读取防冻结恢复记录失败，将在后续重试（暂不覆盖旧记录）", e)
            false
        }
    }

    private fun writeJournal(processes: Set<HostProcess>) {
        check(journalLoaded) { "尚未完成防冻结恢复记录读取，禁止覆盖写入" }
        val array = JSONArray()
        processes.forEach { p ->
            array.put(
                JSONObject()
                    .put("pid", p.pid)
                    .put("uid", p.uid)
                    .put("name", p.name)
                    .put("start", p.startTicks),
            )
        }
        val payload = JSONObject().put("bootId", bootId).put("processes", array).toString()
        writeFileAtomically(journalFile, payload.toByteArray(Charsets.UTF_8))
    }

    companion object {
        private const val TAG = "XALog"
        private const val MAX_OUTPUT_CHARS = 4096
        private const val COMMAND_TIMEOUT_MS = 5_000L
        private const val RESTORE_BASE_BACKOFF_MS = 15_000L
        private const val RESTORE_MAX_BACKOFF_MS = 5 * 60_000L
        private val HOST_PROCESS_PATTERN = Regex("com\\.tencent\\.(mobileqq|tim)(:MSF)?")
        private val UNSUPPORTED_PATTERN = Regex(
            "(?im)(unknown command.*unfreeze|(?:unknown|unrecognized|invalid) option.*--sticky|no shell command implementation)",
        )
    }
}
