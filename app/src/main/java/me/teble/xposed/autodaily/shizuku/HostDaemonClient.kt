package me.teble.xposed.autodaily.shizuku

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import me.teble.xposed.autodaily.IHostSession
import me.teble.xposed.autodaily.hook.base.hostApp
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskSchedulePublisher

/**
 * 运行于已注入模块的宿主主进程，接收守护交接的 IHostSession 并协调防冻结与唤醒计划同步。
 */
object HostDaemonClient {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private val protectionMutex = Mutex()
    private val clientToken = Binder()

    @Volatile
    private var session: IHostSession? = null

    @Volatile
    private var started = false

    @Volatile
    private var runtimeReady = false

    val isConnected: Boolean
        get() = currentSession() != null

    private fun currentSession(): IHostSession? = session?.takeIf { it.asBinder().isBinderAlive }

    fun start() {
        if (started) return
        started = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                acceptOffer(intent)
            }
        }
        val filter = IntentFilter(WakeProtocol.ACTION_SESSION)
        // 仅接受拥有 DUMP 权限的特权守护发送的交接广播。
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                hostApp.registerReceiver(receiver, filter, "android.permission.DUMP", null, Context.RECEIVER_EXPORTED)
            } else {
                hostApp.registerReceiver(receiver, filter, "android.permission.DUMP", null)
            }
        }.onFailure {
            LogUtil.w("注册任务守护接收器失败，普通签到不受影响: ${it.message}")
        }
        TaskSchedulePublisher.install()
    }

    fun markReady() {
        runtimeReady = true
        if (!started || !isConnected) return
        scope.launch {
            val active = sessionMutex.withLock {
                val current = currentSession() ?: return@withLock null
                runCatching {
                    if (QApplicationUtil.currentUin > 10000) current.ready()
                    current
                }.onFailure {
                    if (session === current) session = null
                    LogUtil.w("通知守护宿主就绪失败: ${it.message}")
                }.getOrNull()
            }
            if (active != null) TaskSchedulePublisher.changed()
        }
    }

    private fun acceptOffer(intent: Intent) {
        if (intent.getIntExtra("pid", -1) != Process.myPid()) return
        val protocol = intent.getIntExtra("version", -1)
        if (protocol != WakeProtocol.VERSION) {
            LogUtil.w("守护协议不兼容 (host=${WakeProtocol.VERSION}, daemon=$protocol)，请重启宿主或重启任务守护")
            return
        }
        val binder = intent.extras?.getBinder("session") ?: return
        val candidate = IHostSession.Stub.asInterface(binder) ?: return

        scope.launch {
            var adopted = false
            var previous: IHostSession? = null
            try {
                sessionMutex.withLock {
                    if (!candidate.attach(clientToken, WakeProtocol.VERSION)) {
                        LogUtil.w("守护拒绝了本次会话接入")
                        return@withLock
                    }
                    val death = IBinder.DeathRecipient {
                        scope.launch {
                            sessionMutex.withLock {
                                if (session?.asBinder() == candidate.asBinder()) {
                                    session = null
                                    LogUtil.w("任务守护连接已断开，普通签到不受影响")
                                }
                            }
                        }
                    }
                    candidate.asBinder().linkToDeath(death, 0)
                    previous = session
                    session = candidate
                    adopted = true
                    if (runtimeReady && QApplicationUtil.currentUin > 10000) {
                        runCatching { candidate.ready() }
                    }
                    TaskSchedulePublisher.connectionChanged()
                    LogUtil.i("任务守护已连接 pid=${Process.myPid()}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.w("接入任务守护会话失败: ${e.message}")
            }
            if (adopted) {
                previous?.takeIf { it.asBinder() != candidate.asBinder() }?.let { old ->
                    runCatching { old.disconnect() }
                }
                TaskSchedulePublisher.changed()
            }
        }
    }

    private const val PROTECTION_HANDOFF_WAIT_MS = 8_000L

    /**
     * 独立申请和续期任务防冻结保护，失败或不在线时不阻塞签到执行。
     * 切号交接时允许有限等待上一批释放保护，避免新账号整批失去防冻结保护。
     */
    fun protect(runId: String): Job = scope.launch {
        var locked = false
        try {
            withTimeoutOrNull(PROTECTION_HANDOFF_WAIT_MS) {
                protectionMutex.lock()
                locked = true
            }
            if (!locked) {
                LogUtil.w("上一次任务保护释放超时，本次签到按普通模式执行 run=$runId")
                return@launch
            }
            var active: IHostSession? = null
            try {
                val current = currentSession() ?: return@launch
                coroutineContext.ensureActive()
                if (!runtimeReady || QApplicationUtil.currentUin <= 10000) return@launch
                runCatching { current.ready() }
                active = current
                val result = current.beginRun(runId)
                coroutineContext.ensureActive()
                if (result.getBoolean("disabled")) {
                    result.getString("protectionError")?.let {
                        LogUtil.w("未启用任务保护，签到按普通模式执行: $it")
                    }
                    return@launch
                }
                while (isActive) {
                    delay(WakeProtocol.HEARTBEAT_MS)
                    if (!current.heartbeat(runId)) {
                        LogUtil.w("任务保护续期失败，签到继续按普通模式执行 run=$runId")
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.w("任务保护不可用，签到继续按普通模式执行 run=$runId: ${e.message}")
            } finally {
                active?.let {
                    runCatching { it.finishRun(runId) }
                        .onFailure { err -> LogUtil.w("释放任务保护失败: ${err.message}") }
                }
            }
        } finally {
            if (locked) protectionMutex.unlock()
        }
    }

    fun publish(nextAt: Long): Boolean {
        val current = currentSession() ?: return false
        current.publishSchedule(nextAt)
        return true
    }
}
