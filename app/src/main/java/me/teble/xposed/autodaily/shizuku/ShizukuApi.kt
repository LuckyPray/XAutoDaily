package me.teble.xposed.autodaily.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.IShellService
import me.teble.xposed.autodaily.IUserService
import me.teble.xposed.autodaily.application.xaApp
import rikka.shizuku.Shizuku
import kotlin.system.exitProcess

object ShizukuApi {

    private const val UNTRUSTED_TOUCH_KEY = "block_untrusted_touches"

    data class UntrustedTouchResult(
        val succeeded: Boolean,
        val actualDisabled: Boolean?,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val shellMutex = Mutex()

    var binderAvailable by mutableStateOf(false)
    private var serviceBinderAvailable by mutableStateOf(false)
    var isPermissionGranted by mutableStateOf(false)

    @Volatile
    private var service: IUserService? = null

    private val shellServiceArgs: Shizuku.UserServiceArgs by lazy {
        val userId = xaApp.applicationInfo.uid / 100000
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShizukuShellService::class.java.name))
            .daemon(false)
            .processNameSuffix(if (userId == 0) "shell" else "shell_u$userId")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .apply {
                if (userId != 0) tag("shell_u$userId")
            }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun initBinder(binder: IBinder) {
        if (service?.asBinder() == binder && serviceBinderAvailable) return
        val remote = IUserService.Stub.asInterface(binder)
        service = remote
        onMain { serviceBinderAvailable = true }
        try {
            binder.linkToDeath({
                if (service?.asBinder() == binder) {
                    service = null
                    onMain { serviceBinderAvailable = false }
                    Log.w("XALog", "UserService binderDied")
                }
            }, 0)
        } catch (e: RemoteException) {
            service = null
            onMain { serviceBinderAvailable = false }
            throw e
        }
    }

    fun clearUserServiceBinder() {
        service = null
        onMain { serviceBinderAvailable = false }
    }

    fun init() {
        Shizuku.addBinderReceivedListenerSticky {
            val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            onMain {
                binderAvailable = true
                isPermissionGranted = granted
            }
            if (granted) DaemonConnectionManager.recover()
        }
        Shizuku.addBinderDeadListener {
            service = null
            onMain {
                binderAvailable = false
                isPermissionGranted = false
                serviceBinderAvailable = false
            }
            DaemonConnectionManager.onShizukuDead()
        }
        Shizuku.addRequestPermissionResultListener { _, result ->
            val granted = result == PackageManager.PERMISSION_GRANTED
            onMain { isPermissionGranted = granted }
            if (granted) DaemonConnectionManager.configChanged()
        }
    }

    fun checkSelfPermission() {
        val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        onMain { isPermissionGranted = granted }
    }

    private fun readLocalUntrustedTouchMode(): String? = runCatching {
        Settings.Global.getString(xaApp.contentResolver, UNTRUSTED_TOUCH_KEY)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" }
    }.getOrNull()

    private fun parseUntrustedTouchMode(mode: String?): Boolean? = when (mode) {
        "0", "1" -> true
        "2" -> false
        else -> null
    }

    /**
     * 读取当前系统实际的悬浮窗穿透设置值（0/1 表示允许穿透，2 表示拦截，空值或查询异常返回 null）。
     */
    fun readActualUntrustedTouchDisabled(): Boolean? = parseUntrustedTouchMode(readLocalUntrustedTouchMode())

    /**
     * 按需通过已连接守护或一次性非守护服务直接调用 cmd settings 修改系统设置；
     * 若命令超时或结果不确定，保留原始模式值回读核验，仅在实际模式等于目标值时才判定成功。
     */
    suspend fun setUntrustedTouchEvents(disabled: Boolean): UntrustedTouchResult {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            onMain { Toast.makeText(xaApp, "Shizuku 未运行或未授权", Toast.LENGTH_SHORT).show() }
            return UntrustedTouchResult(succeeded = false, actualDisabled = readActualUntrustedTouchDisabled())
        }
        val target = if (disabled) "0" else "2"
        val result = shellMutex.withLock {
            val remote = service?.takeIf { it.asBinder().isBinderAlive }
            val applied = if (remote != null) {
                val viaDaemon = withTimeoutOrNull(8_000) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            remote.setGlobalSetting(UNTRUSTED_TOUCH_KEY, target)
                        }.getOrNull()
                    }
                }
                when {
                    viaDaemon == true -> true
                    !remote.asBinder().isBinderAlive -> withOneShotShell { shell ->
                        shell.setGlobalSetting(UNTRUSTED_TOUCH_KEY, target)
                    } == true
                    else -> false
                }
            } else {
                withOneShotShell { shell ->
                    shell.setGlobalSetting(UNTRUSTED_TOUCH_KEY, target)
                } == true
            }
            if (applied) {
                UntrustedTouchResult(succeeded = true, actualDisabled = disabled)
            } else {
                // 本地查询返回 null 可能是异常吞错，必须走特权回读并按精确目标值核对，避免把查询失败误判为关闭成功。
                val rawMode = readLocalUntrustedTouchMode() ?: run {
                    val live = service?.takeIf { it.asBinder().isBinderAlive }
                    val raw = if (live != null) {
                        withTimeoutOrNull(5_000) {
                            withContext(Dispatchers.IO) {
                                runCatching { live.getGlobalSetting(UNTRUSTED_TOUCH_KEY) }.getOrNull()
                            }
                        }
                    } else {
                        withOneShotShell { shell -> shell.getGlobalSetting(UNTRUSTED_TOUCH_KEY) }
                    }
                    raw?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                }
                UntrustedTouchResult(
                    succeeded = rawMode == target,
                    actualDisabled = parseUntrustedTouchMode(rawMode),
                )
            }
        }
        if (!result.succeeded) {
            onMain { Toast.makeText(xaApp, "设置失败，请检查 Shizuku 状态", Toast.LENGTH_SHORT).show() }
        }
        return result
    }

    private suspend fun <T> withOneShotShell(action: (IShellService) -> T): T? {
        var bound = false
        var remoteBinder: IBinder? = null
        val deferred = CompletableDeferred<Pair<IShellService, IBinder>>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    remoteBinder = binder
                    deferred.complete(IShellService.Stub.asInterface(binder) to binder)
                } else {
                    deferred.completeExceptionally(IllegalStateException("Shell 服务 Binder 无效"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                deferred.completeExceptionally(IllegalStateException("Shell 服务连接已断开"))
            }
        }
        return try {
            withContext(Dispatchers.Main) {
                // 在实际发起绑定的主线程代码块内先标记 bound，防止切回 IO 前取消或绑定中途异常导致漏解绑。
                bound = true
                Shizuku.bindUserService(shellServiceArgs, conn)
            }
            val (shell, binder) = withTimeout(8_000) { deferred.await() }
            remoteBinder = binder
            withTimeout(8_000) {
                withContext(Dispatchers.IO) { action(shell) }
            }
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            Log.w("XALog", "执行一次性 Shizuku 设置操作超时")
            null
        } catch (e: Exception) {
            Log.w("XALog", "执行一次性 Shizuku 设置操作失败", e)
            null
        } finally {
            if (bound) {
                withContext(NonCancellable) {
                    val binder = remoteBinder
                    val died = CompletableDeferred<Unit>()
                    val recipient = IBinder.DeathRecipient { died.complete(Unit) }
                    val watching = binder != null && binder.isBinderAlive && runCatching {
                        binder.linkToDeath(recipient, 0)
                        true
                    }.getOrDefault(false)
                    try {
                        runCatching {
                            withContext(Dispatchers.Main) {
                                Shizuku.unbindUserService(shellServiceArgs, conn, false)
                            }
                        }
                        runCatching {
                            withContext(Dispatchers.Main) {
                                Shizuku.unbindUserService(shellServiceArgs, null, true)
                            }
                        }
                        if (watching) {
                            withTimeoutOrNull(1_500) { died.await() }
                        }
                    } finally {
                        if (watching) {
                            runCatching { binder.unlinkToDeath(recipient, 0) }
                        }
                    }
                }
            }
        }
    }
}

class ShizukuShellService(private val context: Context) : IShellService.Stub() {
    private val moduleUid = context.applicationInfo.uid

    override fun setGlobalSetting(key: String, value: String): Boolean {
        check(Binder.getCallingUid() == moduleUid) { "仅模块应用可调用" }
        return setGlobalSettingDirect(key, value)
    }

    override fun getGlobalSetting(key: String): String? {
        check(Binder.getCallingUid() == moduleUid) { "仅模块应用可调用" }
        return getGlobalSettingDirect(key)
    }

    override fun destroy() {
        check(Binder.getCallingUid() in setOf(moduleUid, 0, 2000))
        exitProcess(0)
    }
}
