package me.teble.xposed.autodaily.hook

import com.github.kyuubiran.ezxhelper.utils.findAllMethods
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.annotation.MethodHook
import me.teble.xposed.autodaily.hook.base.BaseHook
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.utils.PendingResponses
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import mqq.app.MainService
import java.util.UUID

class FromServiceMsgHook : BaseHook() {

    override val isCompatible: Boolean
        get() = ProcUtil.isMain

    override val enabled: Boolean
        get() = true

    companion object {
        private val replies = PendingResponses()
        private val requestKey = "xautodaily.request.${UUID.randomUUID()}"

        /** 标记由模块发起的本地请求，保留宿主原有的业务序号。 */
        internal fun awaitReply(request: ToServiceMsg): FromServiceMsg? =
            replies.await(QApplicationUtil.requireAccount(), request, 10_000L) { sequence ->
                request.extraData.putInt(requestKey, sequence)
                QApplicationUtil.send(request)
            }

        internal fun acceptReply(request: ToServiceMsg, response: FromServiceMsg) {
            val extras = request.extraData ?: return
            if (!extras.containsKey(requestKey) || response.serviceCmd != request.serviceCmd) return
            replies.complete(extras.getInt(requestKey), request, response)
        }
    }

    @MethodHook("服务消息拦截")
    private fun fromServiceMsgHook() {
        findAllMethods(MainService::class.java) { name == "receiveMessageFromMSF" }.hookAfter { param ->
            val request = param.args[0] as? ToServiceMsg ?: return@hookAfter
            val response = param.args[1] as? FromServiceMsg ?: return@hookAfter
            acceptReply(request, response)
        }
    }
}
