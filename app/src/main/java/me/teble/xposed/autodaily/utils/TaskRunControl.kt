package me.teble.xposed.autodaily.utils

import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 在请求前后检查取消状态，兼容不能可靠响应线程中断的请求实现。
 */
class TaskRunControl(val id: String, durationMs: Long) {
    private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs)
    @PublishedApi
    internal val stopSignal = Job()
    @Volatile
    private var account: HostAccountSession? = null
    internal var workers: ExecutorService? = null
        private set
    @Volatile
    var cancelled: String? = null
        private set

    fun cancel(reason: String) {
        synchronized(this) {
            if (cancelled != null) return
            cancelled = reason
        }
        stopSignal.cancel()
    }

    /** 检测到账号或运行环境变化时，立即中断本批工作。 */
    internal fun cancelIfAccountChanged(): Boolean {
        if (account?.isCurrent() != false) return false
        cancel(ACCOUNT_CHANGED)
        return true
    }

    fun check() {
        if (System.nanoTime() - deadline >= 0) cancel("任务执行超时")
        if (Thread.currentThread().isInterrupted) cancel("任务已中断")
        if (cancelled == null) cancelIfAccountChanged()
        cancelled?.let { throw CancellationException(it) }
    }

    /** 线程池归本批任务所有，取消会中断正在等待的线程，并移除排队的任务组。 */
    internal fun startWorkers(count: Int): ExecutorService {
        val pool = Executors.newFixedThreadPool(count)
        workers = pool
        stopSignal.invokeOnCompletion { pool.shutdownNow() }
        return pool
    }

    /** 让选取任务的协程和执行任务的工作线程使用同一个登录会话。 */
    internal suspend fun withAccount(owner: HostAccountSession, block: suspend () -> Unit) {
        account = owner
        val listener = owner.onInvalidated { cancel(ACCOUNT_CHANGED) }
        try {
            withContext(current.asContextElement(this)) {
                check()
                block()
            }
        } finally {
            listener.dispose()
        }
    }

    fun <T> within(block: () -> T): T {
        current.set(this)
        try { check(); return block() } finally { current.remove() }
    }
    companion object {
        internal const val ACCOUNT_CHANGED = "账号已切换，当前签到已停止"
        @PublishedApi
        internal val current = ThreadLocal<TaskRunControl>()
        fun ensureActive() { current.get()?.check() }

        /** 在阻塞操作及其结果读取期间保留取消回调，操作结束后立即解除关联。 */
        internal inline fun <T> withCancelHandler(noinline onCancel: () -> Unit, block: () -> T): T {
            val control = current.get() ?: return block()
            val handler = control.stopSignal.invokeOnCompletion { onCancel() }
            val result = try {
                control.check()
                block()
            } finally {
                handler.dispose()
            }
            control.check()
            return result
        }

        internal fun boundAccount(): HostAccountSession? {
            val control = current.get() ?: return null
            control.check()
            return control.account
        }
    }
}
