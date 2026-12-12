package me.teble.xposed.autodaily.hook.utils

import com.tencent.common.app.AppInterface
import com.tencent.common.app.BaseApplicationImpl
import com.tencent.mobileqq.app.QQAppInterface
import com.tencent.qphone.base.remote.ToServiceMsg
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.teble.xposed.autodaily.config.MsfServiceSdk
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.base.hostApp
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.utils.TaskRunControl
import me.teble.xposed.autodaily.utils.invoke
import mqq.app.AppRuntime
import java.util.concurrent.CancellationException

/** 一次登录的运行环境和账号，切号或重建运行环境后旧会话即失效。 */
internal class HostAccountSession(val runtime: AppRuntime, val uin: Long) {
    private val lifetime = Job()

    fun isCurrent(): Boolean = QApplicationUtil.refreshAccount() === this

    fun checkCurrent() {
        if (!isCurrent()) throw CancellationException("账号已切换，请重试")
    }

    fun onInvalidated(action: () -> Unit) = lifetime.invokeOnCompletion { action() }

    fun invalidate() = lifetime.cancel()
}

object QApplicationUtil {

    val application = hostApp as BaseApplicationImpl
    private val observed = MutableStateFlow<HostAccountSession?>(null)
    private val initialized = MutableStateFlow(false)
    internal val sessions = observed.asStateFlow()
    internal val sessionsInitialized = initialized.asStateFlow()
    private val operation = ThreadLocal<HostAccountSession>()

    private fun boundAccount() = TaskRunControl.boundAccount() ?: operation.get()

    val appRuntime: AppRuntime get() = boundAccount()?.runtime ?: application.waitAppRuntime(null)

    val appInterface: AppInterface
        get() {
            check(ProcUtil.isMain) { "appInterface is not available in ${ProcUtil.procName}" }
            return appRuntime as QQAppInterface
        }

    val currentUin: Long
        get() = boundAccount()?.uin ?: (refreshAccount()?.uin ?: 0L)

    /** 按宿主实际的运行环境与账号更新会话。已经观察到退出或切换的旧会话永久失效。 */
    internal fun refreshAccount(): HostAccountSession? {
        while (true) {
            val previous = observed.value
            val runtime = application.waitAppRuntime(null)
            val uin = runtime?.longAccountUin ?: 0L
            val account = when {
                runtime == null || uin <= 10000 -> null
                previous?.runtime === runtime && previous.uin == uin -> previous
                else -> HostAccountSession(runtime, uin)
            }
            if (observed.compareAndSet(previous, account)) {
                initialized.value = true
                if (previous !== account) previous?.invalidate()
                return account
            }
        }
    }

    internal fun currentAccount(): HostAccountSession? =
        boundAccount()?.also { it.checkCurrent() } ?: refreshAccount()

    internal fun requireAccount(): HostAccountSession =
        currentAccount() ?: throw CancellationException("账号尚未登录或仍在初始化")

    /** 为一次同步操作固定账号，包含嵌套调用及配置读写，丢弃换号后返回的结果。 */
    internal fun <T> withAccount(owner: HostAccountSession, block: () -> T): T {
        val bound = boundAccount()
        if (bound != null && bound !== owner) throw CancellationException("账号已切换，请重试")
        owner.checkCurrent()
        val previous = operation.get()
        operation.set(owner)
        try {
            val result = block()
            TaskRunControl.ensureActive()
            owner.checkCurrent()
            return result
        } finally {
            if (previous == null) operation.remove() else operation.set(previous)
        }
    }

    private val msf: Any get() = load(MsfServiceSdk)!!.invoke("get")!!

    fun send(toServiceMsg: ToServiceMsg) {
        msf.invoke("sendMsg", toServiceMsg)
    }

    fun isNtQQ(): Boolean {
        return load("com.tencent.qqnt.base.BaseActivity") != null
    }
}
