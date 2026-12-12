package me.teble.xposed.autodaily.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.collections.immutable.persistentHashMapOf
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.IHostSession
import me.teble.xposed.autodaily.IUserService
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.utils.parse
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 以 Shizuku 授予的特权身份管理宿主预唤醒与任务期临时防冻结。
 *
 * 约束：stateLock 仅保护内存状态，严禁在持锁期间执行 /proc 扫描、子进程命令或 Binder IPC。
 */
class UserService(private val context: Context) : IUserService.Stub() {
    private val stateLock = Any()
    private val configLock = Any()
    private val moduleUid = context.applicationInfo.uid
    private val userId = moduleUid / 100000
    private val directory = File("/storage/emulated/$userId/Android/data/${BuildConfig.APPLICATION_ID}/files/conf")
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val ioExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "xa-daemon-io").apply { isDaemon = true }
    }
    private val maintenance = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "xa-daemon-maint").apply { isDaemon = true }
    }

    private val wakeHelper = HostWakeHelper(userId)
    private val unfreezer = HostUnfreezer(directory, userId)
    private lateinit var alarmScheduler: DaemonAlarmScheduler

    private val loadedApkPath: String = context.applicationInfo.sourceDir
    private val loadedUpdatedAt: Long = runCatching {
        context.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0).lastUpdateTime
    }.getOrDefault(0L)

    private var conf = ShizukuConf(false, persistentHashMapOf())
    private val sessions = mutableMapOf<String, Session>()
    private val latestOffers = mutableMapOf<String, Session>()
    private val pendingWakes = mutableMapOf<String, PendingWake>()
    private val wakeLocks = mutableMapOf<String, PowerManager.WakeLock>()
    private val lastOfferAt = mutableMapOf<String, Long>()
    private val protocolMismatch = mutableMapOf<String, Int>()
    private val wakeWaiters = mutableMapOf<String, MutableList<CountDownLatch>>()

    @Volatile
    private var initialized = false

    @Volatile
    private var stopping = false

    @Volatile
    private var configReadPending = false

    private data class PendingWake(
        val id: String,
        val scheduledAt: Long,
        val deadlineElapsed: Long,
    )

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
        ioExecutor.execute {
            runCatching {
                check(Process.myUid() in setOf(0, 2000)) { "守护进程必须以 root 或 shell 身份运行" }
                unfreezer.sweep()
                synchronized(configLock) {
                    val loaded = tryReadConfig()
                    if (loaded != null) {
                        synchronized(stateLock) { conf = loaded }
                        configReadPending = false
                    } else {
                        configReadPending = true
                    }
                }
                alarmScheduler = DaemonAlarmScheduler(
                    context = context,
                    directory = directory,
                    executor = ioExecutor,
                    isEnabled = ::isHostEnabled,
                    onHostDue = { pkg, checkAt -> prepareHost(pkg, checkAt) },
                )
                initialized = true
                alarmScheduler.reconcile()
                Log.i(
                    TAG,
                    "任务守护进程已就绪 protocol=${WakeProtocol.VERSION} uid=${Process.myUid()} " +
                        "pid=${Process.myPid()} alarm=${alarmScheduler.backendName}",
                )
                offerDisconnectedHosts(force = true)
            }.onFailure {
                Log.e(TAG, "守护进程初始化失败", it)
            }
        }
        maintenance.scheduleWithFixedDelay(
            {
                if (stopping || !initialized) return@scheduleWithFixedDelay
                runCatching { runMaintenance() }.onFailure { Log.w(TAG, "守护定期维护异常", it) }
            },
            15,
            15,
            TimeUnit.SECONDS,
        )
    }

    private fun requireAdmin() {
        check(Binder.getCallingUid() == moduleUid) { "仅模块应用可管理守护进程" }
    }

    private fun isHostEnabled(pkg: String): Boolean = synchronized(stateLock) {
        !stopping && conf.enableKeepAlive && conf.alivePackages[pkg] == true
    }

    private fun requireValidId(id: String) {
        require(id.matches(ID_PATTERN)) { "非法任务标识" }
    }

    private fun tryReadConfig(): ShizukuConf? = try {
        val text = readFileAtomically(File(directory, "conf.json"))
        if (text == null) {
            // conf/ 可访问但 conf.json 缺失可能是存储隔离或外部瞬态异常，保留当前内存配置并在维护任务重试。
            Log.w(TAG, "守护配置文件不存在，保留当前内存配置并在维护任务重试")
            null
        } else {
            text.parse<ShizukuConf>()
        }
    } catch (e: Exception) {
        Log.w(TAG, "读取守护配置失败，保留当前内存配置并在维护任务重试", e)
        null
    }

    override fun isRunning(): Boolean = initialized && !stopping

    override fun getDaemonInfo(): Bundle {
        requireAdmin()
        return Bundle().apply {
            putInt("versionCode", BuildConfig.VERSION_CODE)
            putString("versionName", BuildConfig.VERSION_NAME)
            putString("apkPath", loadedApkPath)
            putLong("updatedAt", loadedUpdatedAt)
            putInt("protocol", WakeProtocol.VERSION)
            putInt("daemonUid", Process.myUid())
            putInt("daemonPid", Process.myPid())
            putString("alarmBackend", if (::alarmScheduler.isInitialized) alarmScheduler.backendName else "init")
        }
    }

    override fun reloadConfig() {
        requireAdmin()
        reloadConfigInternal(forceRearm = true)
    }

    private fun reloadConfigInternal(forceRearm: Boolean) {
        val toClose = mutableListOf<Session>()
        val toCancelWakes = mutableListOf<PendingWake>()
        var reloaded = false
        // 串行读取与应用配置，防止并发开关造成旧值覆盖新值；读取失败时保留上次有效配置并在维护任务中重试。
        synchronized(configLock) {
            val updated = tryReadConfig()
            if (updated == null) {
                configReadPending = true
                if (forceRearm && ::alarmScheduler.isInitialized) {
                    alarmScheduler.reconcile(forceRearm = true)
                }
                return
            }
            configReadPending = false
            reloaded = true
            synchronized(stateLock) {
                conf = updated
                lastOfferAt.clear()
                for (pkg in WakeProtocol.hosts) {
                    if (!conf.enableKeepAlive || conf.alivePackages[pkg] != true) {
                        latestOffers.remove(pkg)
                        sessions.remove(pkg)?.let(toClose::add)
                        pendingWakes.remove(pkg)?.let(toCancelWakes::add)
                    }
                }
            }
            if (::alarmScheduler.isInitialized) {
                alarmScheduler.reconcile(forceRearm = forceRearm)
            }
        }
        if (reloaded) {
            toClose.forEach { runCatching { it.close("宿主任务守护已关闭") } }
            toCancelWakes.forEach { releaseWakeProtection(it.id) }
            ioExecutor.execute { offerDisconnectedHosts(force = true) }
        }
    }

    override fun getStatus(pkg: String): Bundle {
        requireAdmin()
        require(pkg in WakeProtocol.hosts)
        val session = synchronized(stateLock) {
            sessions[pkg]?.takeIf { it.isActive() }
        }
        val mismatch = synchronized(stateLock) { protocolMismatch[pkg] }
        val plan = if (::alarmScheduler.isInitialized) alarmScheduler.getPlan(pkg) else null
        return Bundle().apply {
            putInt("daemonUid", Process.myUid())
            putInt("daemonPid", Process.myPid())
            putInt("protocol", WakeProtocol.VERSION)
            putString("alarmBackend", if (::alarmScheduler.isInitialized) alarmScheduler.backendName else "init")
            putLong("lastAlarmAt", if (::alarmScheduler.isInitialized) alarmScheduler.lastAlarmAt else 0L)
            putBoolean("connected", session != null)
            putBoolean("hostReady", session?.ready == true)
            putInt("hostPid", session?.identity?.pid ?: -1)
            putBoolean("unfreezeUnsupported", unfreezer.isUnsupported)
            putBoolean("pendingRestore", unfreezer.hasPendingRestore())
            if (mismatch != null) putInt("protocolMismatch", mismatch)
            if (plan != null) {
                putLong("target", plan.target)
                putLong("checkAt", plan.checkAt)
                putInt("attempts", plan.attempts)
            }
        }
    }

    override fun testWake(pkg: String): Bundle {
        requireAdmin()
        require(pkg in WakeProtocol.hosts)
        val hostName = if (pkg == PACKAGE_NAME_QQ) "QQ" else "TIM"
        val details = StringBuilder()
        details.appendLine("守护身份: ${if (Process.myUid() == 0) "root" else "ADB"} (uid=${Process.myUid()}, pid=${Process.myPid()})")
        details.appendLine("闹钟后端: ${if (::alarmScheduler.isInitialized) alarmScheduler.backendName else "未初始化"}")
        details.appendLine("目标应用: $hostName ($pkg)")

        if (!initialized || !isHostEnabled(pkg)) {
            return buildWakeResult(
                success = false,
                partial = false,
                summary = "尚未开启 $hostName 的任务守护",
                providerState = "skipped",
                connected = false,
                hostReady = false,
                protectionState = "skipped",
                restoreState = "not_needed",
                details = details.toString(),
            )
        }

        // 1. 唤醒目标应用
        var uid = -1
        var processes: Set<HostProcess> = emptySet()
        try {
            uid = checkNotNull(wakeHelper.packageInfo(pkg).applicationInfo).uid
            wakeHelper.wake(pkg)
            processes = HostProcess.find(pkg, uid)
            check(processes.any { it.name == pkg }) { "未能拉起 $hostName，请检查是否被停用或限制自启" }
            details.appendLine("唤醒 $hostName: 成功 (uid=$uid, 进程=${processes.joinToString { "${it.name}/${it.pid}" }})")
        } catch (e: Exception) {
            val msg = e.cause?.message ?: e.message ?: e.javaClass.simpleName
            details.appendLine("唤醒 $hostName: 失败 ($msg)")
            return buildWakeResult(
                success = false,
                partial = false,
                summary = "唤醒 $hostName 失败: $msg",
                providerState = "failed",
                connected = false,
                hostReady = false,
                protectionState = "skipped",
                restoreState = "not_needed",
                details = details.toString(),
            )
        }

        val main = processes.first { it.name == pkg }
        val extras = processes.filterTo(mutableSetOf()) { it != main }

        // 2. 检查/等待模块回连就绪
        var session = synchronized(stateLock) { sessions[pkg]?.takeIf { it.isActive() } }
        if (session == null || !session.ready) {
            val waiter = CountDownLatch(1)
            synchronized(stateLock) {
                wakeWaiters.getOrPut(pkg) { mutableListOf() }.add(waiter)
            }
            try {
                if (session == null) {
                    sendSessionOffer(main, force = true)
                }
                waiter.await(10, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                synchronized(stateLock) { wakeWaiters[pkg]?.remove(waiter) }
            }
            session = synchronized(stateLock) { sessions[pkg]?.takeIf { it.isActive() } }
        }

        val connected = session != null
        val hostReady = session?.ready == true
        val mismatch = synchronized(stateLock) { protocolMismatch[pkg] }
        details.appendLine("模块回连: ${if (connected) "已连接 (pid=${session?.identity?.pid})" else "未连接"}")
        details.appendLine("账号状态: ${if (hostReady) "已就绪" else "未就绪"}")
        if (mismatch != null) {
            details.appendLine("版本不匹配: $hostName 模块协议=$mismatch, 守护=${WakeProtocol.VERSION}（请彻底重启 $hostName）")
        }

        // 3. 测试临时防冻结与恢复
        val testId = "test-${UUID.randomUUID()}"
        val acquire = unfreezer.acquire(testId, main, extras, 15_000L, 15_000L)
        val restored = if (acquire.protected) unfreezer.release(testId) else !unfreezer.hasPendingRestore()
        val protectionState = when {
            acquire.protected -> "passed"
            acquire.unsupported -> "unsupported"
            else -> "failed"
        }
        val restoreState = when {
            !acquire.protected && restored -> "not_needed"
            restored -> "passed"
            else -> "failed"
        }
        details.appendLine("防冻结保护: $protectionState ${acquire.reason}")
        if (acquire.commandOutput.isNotBlank()) {
            details.appendLine("命令输出: ${acquire.commandOutput.take(512)}")
        }
        details.appendLine("恢复系统冻结: $restoreState")

        val summary = when {
            mismatch != null -> "$hostName 中的模块仍是旧版本，请彻底重启 $hostName"
            !connected -> "已拉起 $hostName，但模块未响应（请确认框架已勾选并重启）"
            !hostReady -> "已连接 $hostName，但账号或模块尚未初始化完成"
            !restored -> "防冻结状态尚未恢复，守护稍后会自动重试"
            acquire.unsupported -> "$hostName 已正常唤醒（当前系统不支持防冻结，不影响正常签到）"
            !acquire.protected -> "$hostName 已正常唤醒（防冻结未开启，不影响正常签到）"
            else -> "$hostName 唤醒与防冻结测试均通过"
        }
        val success = connected && hostReady && restored
        val partial = success && !acquire.protected
        return buildWakeResult(
            success = success,
            partial = partial,
            summary = summary,
            providerState = "passed",
            connected = connected,
            hostReady = hostReady,
            protectionState = protectionState,
            restoreState = restoreState,
            details = details.toString().trimEnd(),
        )
    }

    private fun buildWakeResult(
        success: Boolean,
        partial: Boolean,
        summary: String,
        providerState: String,
        connected: Boolean,
        hostReady: Boolean,
        protectionState: String,
        restoreState: String,
        details: String,
    ): Bundle = Bundle().apply {
        putBoolean("success", success)
        putBoolean("partial", partial)
        putString("summary", summary)
        putString("provider", providerState)
        putBoolean("connected", connected)
        putBoolean("hostReady", hostReady)
        putString("protection", protectionState)
        putString("restore", restoreState)
        putString("details", details)
    }

    private fun runMaintenance() {
        if (isApkReplaced()) {
            Log.i(TAG, "检测到模块 APK 已更新或卸载，旧守护进程退出 pid=${Process.myPid()}")
            destroy()
            return
        }

        // 1. 清理死亡会话
        val deadSessions = synchronized(stateLock) {
            sessions.values.filter { !it.isActive() }
        }
        deadSessions.forEach { runCatching { it.close("宿主进程或连接已退出") } }

        // 2. 清理过期防冻结租约（在锁外执行 am 命令）
        val expiredLeaseIds = unfreezer.sweep()
        if (expiredLeaseIds.isNotEmpty()) {
            synchronized(stateLock) {
                for (id in expiredLeaseIds) {
                    sessions.values.firstOrNull { it.activeRun == id }?.activeRun = null
                    releaseCpuLocked(id)
                }
            }
        }

        // 3. 清理超时预唤醒
        val now = SystemClock.elapsedRealtime()
        val expiredWakes = synchronized(stateLock) {
            val keys = pendingWakes.filterValues { now >= it.deadlineElapsed }.keys.toList()
            keys.mapNotNull { pendingWakes.remove(it) }
        }
        expiredWakes.forEach { wake ->
            Log.i(TAG, "预唤醒等待超时，释放保护 wake=${wake.id}")
            releaseWakeProtection(wake.id)
        }

        // 4. 若此前配置文件读取失败，尝试重新读取并恢复最新配置
        if (configReadPending) {
            reloadConfigInternal(forceRearm = false)
        }

        // 5. 校准预唤醒闹钟（落盘失败或后端异常时自动补偿）
        if (::alarmScheduler.isInitialized) {
            alarmScheduler.reconcile()
        }

        // 6. 低频补充交接（每 30 秒最多扫描一次未连接且已启用的宿主）
        offerDisconnectedHosts(force = false)
    }

    private fun isApkReplaced(): Boolean {
        val installed = try {
            context.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return true
        }
        val currentPath = installed.applicationInfo?.sourceDir
        return currentPath != loadedApkPath || installed.lastUpdateTime != loadedUpdatedAt || !File(loadedApkPath).isFile
    }

    private fun offerDisconnectedHosts(force: Boolean) {
        if (stopping || !initialized) return
        val now = SystemClock.elapsedRealtime()
        val candidates = synchronized(stateLock) {
            WakeProtocol.hosts.filter { pkg ->
                conf.enableKeepAlive &&
                    conf.alivePackages[pkg] == true &&
                    sessions[pkg]?.isActive() != true &&
                    (force || now - (lastOfferAt[pkg] ?: 0L) >= OFFER_INTERVAL_MS)
            }
        }
        for (pkg in candidates) {
            runCatching {
                val uid = wakeHelper.packageInfo(pkg).applicationInfo?.uid ?: return@runCatching
                val main = HostProcess.find(pkg, uid).firstOrNull { it.name == pkg }
                if (main != null) {
                    sendSessionOffer(main, force = force)
                } else {
                    synchronized(stateLock) { lastOfferAt[pkg] = SystemClock.elapsedRealtime() }
                }
            }.onFailure {
                Log.w(TAG, "检测或交接宿主 $pkg 失败: ${it.message}")
            }
        }
    }

    private fun sendSessionOffer(identity: HostProcess, force: Boolean) {
        val pkg = identity.name
        val now = SystemClock.elapsedRealtime()
        val session = synchronized(stateLock) {
            if (sessions[pkg]?.let { it.isActive() && it.identity == identity } == true) return
            if (!force && now - (lastOfferAt[pkg] ?: 0L) < OFFER_MIN_INTERVAL_MS) return
            lastOfferAt[pkg] = now
            Session(pkg, identity, now).also { latestOffers[pkg] = it }
        }
        val intent = Intent(WakeProtocol.ACTION_SESSION)
            .setPackage(pkg)
            .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("pid", identity.pid)
            .putExtra("version", WakeProtocol.VERSION)
            .putExtras(Bundle().apply { putBinder("session", session) })
        runCatching {
            val result = wakeHelper.offerSession(intent)
            Log.i(TAG, "已发送宿主会话交接 $pkg pid=${identity.pid} result=$result")
        }.onFailure {
            Log.w(TAG, "发送宿主会话交接失败 $pkg", it)
        }
    }

    private fun isPendingWake(pkg: String, wakeId: String): Boolean = synchronized(stateLock) {
        !stopping && pendingWakes[pkg]?.id == wakeId
    }

    private fun prepareHost(pkg: String, scheduledAt: Long) {
        val duration = (scheduledAt - System.currentTimeMillis() + WakeProtocol.CRON_GRACE_MS)
            .coerceIn(WakeProtocol.CRON_GRACE_MS, WakeProtocol.MAX_PREPARE_MS)
        val wakeId = UUID.randomUUID().toString()
        val registered = synchronized(stateLock) {
            if (!initialized || !isHostEnabled(pkg)) return
            if (pkg in pendingWakes || sessions[pkg]?.activeRun != null) return
            pendingWakes[pkg] = PendingWake(wakeId, scheduledAt, SystemClock.elapsedRealtime() + duration)
            acquireCpuLocked("wake:$wakeId", duration)
            true
        }
        if (!registered) return

        runCatching {
            val uid = checkNotNull(wakeHelper.packageInfo(pkg).applicationInfo).uid
            val existing = HostProcess.find(pkg, uid)
            val existingMain = existing.firstOrNull { it.name == pkg }
            if (existingMain != null) {
                unfreezer.acquire("wake:$wakeId", existingMain, existing - existingMain, duration, duration)
                if (!isPendingWake(pkg, wakeId)) {
                    releaseWakeProtection(wakeId)
                    return
                }
            }
            wakeHelper.wake(pkg)
            val processes = HostProcess.find(pkg, uid)
            val main = processes.firstOrNull { it.name == pkg }
                ?: error("Provider 调用后仍未找到宿主主进程")
            if (!isPendingWake(pkg, wakeId)) {
                releaseWakeProtection(wakeId)
                return
            }
            val attached = existingMain != null && existingMain == main &&
                unfreezer.renewAndAttach("wake:$wakeId", duration, processes)
            if (!attached) {
                if (existingMain != null) runCatching { unfreezer.release("wake:$wakeId") }
                unfreezer.acquire("wake:$wakeId", main, processes - main, duration, duration)
            }
            // 申请或续期防冻结期间若预唤醒已失效或被正式任务接管，立即回收孤儿租约。
            if (!isPendingWake(pkg, wakeId)) {
                releaseWakeProtection(wakeId)
                return
            }
            val needOffer = synchronized(stateLock) { sessions[pkg]?.isActive() != true }
            if (needOffer) {
                sendSessionOffer(main, force = true)
            }
            Log.i(TAG, "预唤醒完成 $pkg pid=${main.pid} target=$scheduledAt")
        }.onFailure { e ->
            Log.w(TAG, "预唤醒宿主失败 $pkg: ${e.message}")
            synchronized(stateLock) {
                if (pendingWakes[pkg]?.id == wakeId) pendingWakes.remove(pkg)
            }
            releaseWakeProtection(wakeId)
        }
    }

    private fun consumePendingWake(pkg: String) {
        val wake = synchronized(stateLock) { pendingWakes.remove(pkg) } ?: return
        releaseWakeProtection(wake.id)
    }

    private fun releaseWakeProtection(wakeId: String) {
        val leaseKey = "wake:$wakeId"
        runCatching { unfreezer.release(leaseKey) }
        synchronized(stateLock) { releaseCpuLocked(leaseKey) }
    }

    private fun acquireCpuLocked(id: String, timeoutMs: Long) {
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XAutoDaily:task:$id").apply {
            setReferenceCounted(false)
            acquire(timeoutMs + 30_000)
        }
        wakeLocks.put(id, lock)?.let { if (it.isHeld) runCatching { it.release() } }
    }

    private fun releaseCpuLocked(id: String) {
        wakeLocks.remove(id)?.let { if (it.isHeld) runCatching { it.release() } }
    }

    private fun notifyWaiters(pkg: String) {
        val waiters = synchronized(stateLock) { wakeWaiters[pkg]?.toList().orEmpty() }
        waiters.forEach { it.countDown() }
    }

    private inner class Session(
        val pkg: String,
        val identity: HostProcess,
        private val offeredAtElapsed: Long,
    ) : IHostSession.Stub() {
        @Volatile
        var attached = false

        @Volatile
        var ready = false

        @Volatile
        var closed = false

        @Volatile
        var activeRun: String? = null

        private var clientToken: IBinder? = null
        private val deathRecipient = IBinder.DeathRecipient {
            ioExecutor.execute {
                close("宿主连接断开")
                if (!stopping) {
                    runCatching {
                        maintenance.schedule({ offerDisconnectedHosts(force = true) }, 3, TimeUnit.SECONDS)
                    }
                }
            }
        }

        fun isActive(): Boolean = attached && !closed && identity.isAlive() && clientToken?.isBinderAlive == true

        private fun authenticate() {
            check(
                attached && !closed &&
                    Binder.getCallingUid() == identity.uid &&
                    Binder.getCallingPid() == identity.pid &&
                    identity.isAlive(),
            ) { "宿主会话已失效" }
        }

        override fun attach(clientToken: IBinder, protocolVersion: Int): Boolean {
            if (Binder.getCallingUid() != identity.uid || Binder.getCallingPid() != identity.pid) {
                return false
            }
            if (!identity.isAlive() || !isHostEnabled(pkg)) return false
            if (SystemClock.elapsedRealtime() - offeredAtElapsed > 30_000L) return false
            if (protocolVersion != WakeProtocol.VERSION) {
                synchronized(stateLock) { protocolMismatch[pkg] = protocolVersion }
                Log.w(TAG, "宿主 $pkg 协议不兼容: host=$protocolVersion daemon=${WakeProtocol.VERSION}")
                notifyWaiters(pkg)
                return false
            }

            val previous: Session?
            synchronized(stateLock) {
                if (closed || stopping || !initialized) return false
                // 仅接受最近一次有效交接，且已有同进程活动会话时不重复替换，防止冲掉正在执行的任务保护。
                if (latestOffers[pkg] !== this) return false
                val existing = sessions[pkg]
                if (existing != null && existing.isActive() && existing.identity == identity) return false
                runCatching { clientToken.linkToDeath(deathRecipient, 0) }
                    .onFailure { return false }
                this.clientToken = clientToken
                attached = true
                previous = sessions.put(pkg, this)
                protocolMismatch.remove(pkg)
            }
            if (previous != null && previous !== this) {
                runCatching { previous.close("宿主连接已替换") }
            }
            Log.i(TAG, "宿主会话已建立 $pkg pid=${identity.pid}")
            return true
        }

        override fun ready() {
            authenticate()
            val newlyReady = synchronized(stateLock) {
                if (ready) false else {
                    ready = true
                    true
                }
            }
            if (newlyReady) {
                Log.i(TAG, "宿主已就绪 $pkg pid=${identity.pid}")
                notifyWaiters(pkg)
            }
        }

        override fun beginRun(runId: String): Bundle {
            authenticate()
            requireValidId(runId)
            if (!isHostEnabled(pkg)) {
                return Bundle().apply {
                    putBoolean("disabled", true)
                }
            }
            val alreadyRunning = synchronized(stateLock) { activeRun != null }
            if (alreadyRunning) {
                return Bundle().apply {
                    putBoolean("disabled", true)
                    putString("protectionError", "上一批任务保护尚未结束")
                }
            }

            // 在锁外执行 /proc 查找和 am unfreeze
            val processes = HostProcess.find(pkg, identity.uid)
            val main = processes.firstOrNull { it == identity } ?: identity
            val outcome = unfreezer.acquire(
                id = runId,
                main = main,
                extras = processes - main,
                durationMs = WakeProtocol.MAX_RUN_MS,
                ttlMs = WakeProtocol.LEASE_TTL_MS,
            )

            if (!outcome.protected) {
                consumePendingWake(pkg)
                return Bundle().apply {
                    putBoolean("disabled", true)
                    putBoolean("unfreezeUnsupported", outcome.unsupported)
                    putString("protectionError", outcome.reason.ifBlank { "任务防冻结未能开启" })
                }
            }

            // 先持有正式任务 WakeLock，再释放预唤醒锁，避免交接空窗。
            val committed = synchronized(stateLock) {
                if (closed || stopping || activeRun != null) {
                    false
                } else {
                    activeRun = runId
                    acquireCpuLocked(runId, WakeProtocol.MAX_RUN_MS)
                    true
                }
            }
            if (!committed) {
                unfreezer.release(runId)
                consumePendingWake(pkg)
                return Bundle().apply {
                    putBoolean("disabled", true)
                    putString("protectionError", "会话已关闭")
                }
            }
            consumePendingWake(pkg)
            return Bundle().apply { putBoolean("disabled", false) }
        }

        override fun heartbeat(runId: String): Boolean {
            authenticate()
            val valid = synchronized(stateLock) { activeRun == runId && !closed } && isHostEnabled(pkg)
            if (!valid) return false
            val processes = HostProcess.find(pkg, identity.uid)
            return unfreezer.renewAndAttach(runId, WakeProtocol.LEASE_TTL_MS, processes)
        }

        override fun finishRun(runId: String) {
            authenticate()
            val owned = synchronized(stateLock) {
                if (activeRun == runId) {
                    activeRun = null
                    releaseCpuLocked(runId)
                    true
                } else {
                    false
                }
            }
            if (owned) {
                runCatching { unfreezer.release(runId) }
            }
        }

        override fun publishSchedule(nextAt: Long) {
            authenticate()
            if (::alarmScheduler.isInitialized) {
                alarmScheduler.saveSchedule(pkg, nextAt)
            }
        }

        override fun disconnect() {
            if (Binder.getCallingUid() != identity.uid || Binder.getCallingPid() != identity.pid) return
            ioExecutor.execute { close("宿主主动断开") }
        }

        fun close(reason: String) {
            val previousRun: String?
            val token: IBinder?
            synchronized(stateLock) {
                if (closed) return
                closed = true
                previousRun = activeRun
                activeRun = null
                previousRun?.let(::releaseCpuLocked)
                token = clientToken
                clientToken = null
                if (sessions[pkg] === this) sessions.remove(pkg)
            }
            runCatching { token?.unlinkToDeath(deathRecipient, 0) }
            if (previousRun != null) {
                runCatching { unfreezer.release(previousRun) }
                    .onFailure { Log.w(TAG, "关闭会话时释放防冻结失败 run=$previousRun", it) }
            }
            Log.i(TAG, "宿主会话已关闭 $pkg pid=${identity.pid}: $reason")
        }
    }

    override fun setGlobalSetting(key: String, value: String): Boolean {
        requireAdmin()
        return setGlobalSettingDirect(key, value)
    }

    override fun getGlobalSetting(key: String): String? {
        requireAdmin()
        return getGlobalSettingDirect(key)
    }

    override fun exit() {
        requireAdmin()
        destroy()
    }

    override fun destroy() {
        check(Binder.getCallingUid() in setOf(moduleUid, 0, 2000))
        val activeSessions: List<Session>
        synchronized(stateLock) {
            if (stopping) return
            stopping = true
            initialized = false
            activeSessions = sessions.values.toList()
            sessions.clear()
            pendingWakes.clear()
            wakeLocks.keys.toList().forEach(::releaseCpuLocked)
        }
        maintenance.shutdownNow()
        if (::alarmScheduler.isInitialized) {
            runCatching { alarmScheduler.close() }
        }
        activeSessions.forEach { runCatching { it.close("守护进程停止") } }
        runCatching { unfreezer.close() }
            .onFailure { Log.e(TAG, "退出时恢复防冻结失败，已保留记录", it) }
        ioExecutor.shutdownNow()
        exitProcess(0)
    }

    companion object {
        private const val TAG = "XALog"
        private const val OFFER_INTERVAL_MS = 30_000L
        private const val OFFER_MIN_INTERVAL_MS = 10_000L
        private val ID_PATTERN = Regex("[a-zA-Z0-9_-]{1,80}")
    }
}
