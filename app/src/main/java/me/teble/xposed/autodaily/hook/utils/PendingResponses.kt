package me.teble.xposed.autodaily.hook.utils

import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.utils.TaskRunControl
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** 仅将回包交给发起请求的登录会话。序号跨接收器分配，超时、取消及发送失败均移除等待者。 */
internal class PendingResponses {
    @PublishedApi
    internal class Pending(val uin: String, val command: String, val reply: CompletableFuture<FromServiceMsg>)

    companion object {
        @PublishedApi
        internal val nextSequence = AtomicInteger()
    }

    @PublishedApi
    internal val waiting = ConcurrentHashMap<Int, Pending>()

    inline fun await(
        account: HostAccountSession, request: ToServiceMsg, timeoutMs: Long, send: (Int) -> Unit,
    ): FromServiceMsg? {
        if (request.uin != account.uin.toString()) throw CancellationException("账号已切换，请重试")
        val sequence = nextSequence.incrementAndGet()
        val pending = Pending(request.uin, request.serviceCmd, CompletableFuture())
        waiting[sequence] = pending
        val listener = account.onInvalidated { pending.reply.cancel(false) }
        try {
            val response = TaskRunControl.withCancelHandler({ pending.reply.cancel(false) }) {
                account.checkCurrent()
                send(sequence)
                try {
                    pending.reply.get(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    null
                }
            }
            account.checkCurrent()
            return response
        } finally {
            listener.dispose()
            waiting.remove(sequence, pending)
        }
    }

    fun complete(sequence: Int, request: ToServiceMsg, response: FromServiceMsg): Boolean {
        val pending = waiting[sequence] ?: return false
        if (request.uin != pending.uin || request.serviceCmd != pending.command) return false
        val responseUin = response.uin?.toLongOrNull()
        if (responseUin != null && responseUin > 0 && responseUin.toString() != pending.uin) return false
        return pending.reply.complete(response)
    }
}
