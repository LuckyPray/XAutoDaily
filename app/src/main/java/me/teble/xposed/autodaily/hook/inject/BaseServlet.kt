package me.teble.xposed.autodaily.hook.inject

import android.content.Intent
import android.os.Build
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.utils.PendingResponses
import me.teble.xposed.autodaily.utils.LogUtil
import mqq.app.MSFServlet
import mqq.app.Packet

abstract class BaseServlet: MSFServlet() {
    internal val replies = PendingResponses()

    @Suppress("DEPRECATION")
    override fun onReceive(intent: Intent, fromServiceMsg: FromServiceMsg) {
        val toServiceMsg: ToServiceMsg =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    ToServiceMsg::class.java.simpleName,
                    ToServiceMsg::class.java
                )
            } else {
                intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)
            } ?: return
        if (replies.complete(toServiceMsg.appSeq, toServiceMsg, fromServiceMsg)) {
            LogUtil.d("${javaClass.simpleName} 已收到回包，序号 ${toServiceMsg.appSeq}")
        }
    }

    @Suppress("DEPRECATION")
    override fun onSend(intent: Intent, packet: Packet) {
        val toServiceMsg: ToServiceMsg? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    ToServiceMsg::class.java.simpleName,
                    ToServiceMsg::class.java
                )
            } else {
                intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)
            }
        toServiceMsg?.let {
            packet.setSSOCommand(toServiceMsg.serviceCmd)
            packet.putSendData(toServiceMsg.wupBuffer)
            packet.setTimeout(toServiceMsg.timeout)
            @Suppress("UNCHECKED_CAST")
            packet.attributes = toServiceMsg.attributes as HashMap<String, Any>?
            if (!toServiceMsg.isNeedCallback) {
                packet.setNoResponse()
            }
        }
    }
}
