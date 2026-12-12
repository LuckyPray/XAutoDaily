package me.teble.xposed.autodaily.shizuku

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.config.PACKAGE_NAME_TIM
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object WakeProtocol {
    /** 宿主与守护通信不兼容时递增。 */
    const val VERSION = 7
    const val WAKE_PATH = "/xautodaily/wake"
    const val ACTION_SESSION = BuildConfig.APPLICATION_ID + ".HOST_SESSION"
    const val MAX_RUN_MS = 20 * 60_000L
    const val LEASE_TTL_MS = 90_000L
    const val HEARTBEAT_MS = 20_000L
    const val BOOTSTRAP_MS = 60_000L
    const val PRE_WAKE_MS = 60_000L
    const val CRON_GRACE_MS = 90_000L
    const val MAX_PREPARE_MS = 3 * 60_000L
    const val CRON_CHECK_MS = 10 * 60_000L
    const val RETRY_MS = 10 * 60_000L

    val hosts = setOf(PACKAGE_NAME_QQ, PACKAGE_NAME_TIM)

    fun nextCronCheck(dueAt: Long, now: Long): Long {
        val earliest = maxOf(dueAt, now + 1_000)
        return ((earliest + CRON_CHECK_MS - 1) / CRON_CHECK_MS) * CRON_CHECK_MS
    }
}

private fun existsOrThrow(file: File): Boolean = try {
    Os.stat(file.path)
    true
} catch (e: ErrnoException) {
    if (e.errno == OsConstants.ENOENT) false else throw IOException("无法访问 ${file.path}", e)
}

/**
 * 写入临时文件、fsync 并通过 POSIX rename 原子替换正式文件，随后校验内容确已落盘。
 * 避免 Android AtomicFile.finishWrite() 静默吞掉同步或重命名失败。
 */
internal fun writeFileAtomically(target: File, bytes: ByteArray) {
    val parent = checkNotNull(target.parentFile) { "缺少父目录: $target" }
    check(parent.isDirectory || parent.mkdirs()) { "无法创建目录: $parent" }
    val tmp = File(parent, "${target.name}.tmp")
    var renamed = false
    try {
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        Os.rename(tmp.path, target.path)
        renamed = true
    } finally {
        if (!renamed) {
            runCatching { tmp.delete() }
        }
    }
    check(target.isFile && target.readBytes().contentEquals(bytes)) {
        "原子写入校验失败: ${target.path}"
    }
    val legacyBak = File("${target.path}.bak")
    if (existsOrThrow(legacyBak)) {
        try {
            Os.remove(legacyBak.path)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ENOENT) {
                throw IOException("清理旧备份文件失败: ${legacyBak.path}", e)
            }
        }
        if (existsOrThrow(legacyBak)) {
            throw IOException("旧备份文件清理后仍然存在: ${legacyBak.path}")
        }
    }
}

/**
 * 读取原子文件，严格区分「文件确实不存在（返回 null）」与「目录缺失/不可读（抛出异常）」。
 * 直接父目录缺失时不向上猜测祖先目录，避免 FUSE / 存储隔离返回 ENOENT 时误判为空配置；
 * 仅在首次真正写入前允许于可见的上级目录内创建直接父目录，并重新检查正式文件与旧版 .bak 备份。
 */
internal fun readFileAtomically(target: File, createParentIfMissing: Boolean = false): String? {
    val parent = checkNotNull(target.parentFile) { "缺少父目录: $target" }
    if (!existsOrThrow(parent)) {
        if (!createParentIfMissing) {
            throw IOException("配置目录不存在或暂不可见: ${parent.path}")
        }
        val grandParent = parent.parentFile
            ?: throw IOException("配置目录缺少上级目录: ${parent.path}")
        if (!existsOrThrow(grandParent)) {
            throw IOException("上级配置目录不存在或暂不可见: ${grandParent.path}")
        }
        val grandWritable = try {
            Os.access(grandParent.path, OsConstants.R_OK or OsConstants.W_OK or OsConstants.X_OK)
        } catch (e: ErrnoException) {
            throw IOException("上级配置目录不可写: ${grandParent.path}", e)
        }
        if (!grandWritable) {
            throw IOException("上级配置目录不可写: ${grandParent.path}")
        }
        if (!parent.mkdir() && !existsOrThrow(parent)) {
            throw IOException("无法创建配置目录: ${parent.path}")
        }
    }
    val readable = try {
        Os.access(parent.path, OsConstants.R_OK or OsConstants.X_OK)
    } catch (e: ErrnoException) {
        throw IOException("配置目录不可访问: ${parent.path}", e)
    }
    if (!readable) {
        throw IOException("配置目录不可读: ${parent.path}")
    }
    val legacyBak = File("${target.path}.bak")
    if (existsOrThrow(legacyBak)) {
        return legacyBak.readText(Charsets.UTF_8)
    }
    if (existsOrThrow(target)) {
        return target.readText(Charsets.UTF_8)
    }
    return null
}

internal data class ShellCommandResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
)

/**
 * 直接执行目标可执行文件（不经外层 sh 包装），超时时强杀进程本身，避免外层 sh 被杀后子命令继续滞后修改系统状态。
 */
internal fun execCommand(
    command: List<String>,
    timeoutMs: Long = 5_000L,
    maxOutputChars: Int = 8192,
): ShellCommandResult {
    val output = StringBuffer()
    var process: Process? = null
    var exitCode = -1
    var timedOut = false
    return try {
        process = ProcessBuilder(command).redirectErrorStream(true).start()
        val running = process
        val reader = Thread({
            runCatching {
                InputStreamReader(running.inputStream, StandardCharsets.UTF_8).use { stream ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count == -1) break
                        val remaining = maxOutputChars - output.length
                        if (remaining > 0) output.append(buffer, 0, minOf(count, remaining))
                    }
                }
            }
        }, "xa-cmd-output").apply {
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
                    terminateProcess(running)
                    break
                }
                Thread.sleep(20)
            }
        }
        reader.join(250)
        ShellCommandResult(
            exitCode = if (timedOut) -1 else exitCode,
            output = output.toString(),
            timedOut = timedOut,
        )
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        ShellCommandResult(exitCode = -1, output = output.toString(), timedOut = timedOut)
    } catch (_: Exception) {
        ShellCommandResult(exitCode = -1, output = output.toString(), timedOut = timedOut)
    } finally {
        process?.let(::terminateProcess)
    }
}

private fun terminateProcess(process: Process) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching { process.destroyForcibly() }
    } else {
        runCatching { process.destroy() }
    }
}

private val SETTING_KEY_PATTERN = Regex("[a-zA-Z0-9_]{1,64}")
private val SETTING_VALUE_PATTERN = Regex("[a-zA-Z0-9_.-]{1,64}")

internal fun setGlobalSettingDirect(key: String, value: String): Boolean {
    require(key.matches(SETTING_KEY_PATTERN) && value.matches(SETTING_VALUE_PATTERN)) { "非法系统设置参数" }
    val put = execCommand(listOf("/system/bin/cmd", "settings", "put", "global", key, value), timeoutMs = 5_000L)
    if (put.timedOut || put.exitCode != 0) return false
    return getGlobalSettingDirect(key) == value
}

internal fun getGlobalSettingDirect(key: String): String? {
    require(key.matches(SETTING_KEY_PATTERN)) { "非法系统设置键" }
    val get = execCommand(listOf("/system/bin/cmd", "settings", "get", "global", key), timeoutMs = 5_000L)
    if (get.timedOut || get.exitCode != 0) return null
    val trimmed = get.output.trim()
    return if (trimmed.isEmpty() || trimmed == "null") null else trimmed
}
