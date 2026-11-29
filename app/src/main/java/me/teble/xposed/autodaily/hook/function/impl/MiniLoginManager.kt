package me.teble.xposed.autodaily.hook.function.impl

import android.content.Intent
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.config.GetLoginCodeRequest
import me.teble.xposed.autodaily.config.MiniAppGetLoginCodeServlet
import me.teble.xposed.autodaily.config.MsfService
import me.teble.xposed.autodaily.hook.FromServiceMsgHook
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil.currentUin
import me.teble.xposed.autodaily.hook.utils.ServiceMsgParseUtil
import me.teble.xposed.autodaily.hook.utils.WupUtil
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.invokeAs
import me.teble.xposed.autodaily.utils.new
import mqq.app.Packet

open class MiniLoginManager : BaseFunction(
    TAG = "MiniLoginManager"
) {
    private lateinit var cMiniAppGetLoginCodeServlet: Class<*>
    private lateinit var cGetLoginCodeRequest: Class<*>

    override fun init() {
        cMiniAppGetLoginCodeServlet = load(MiniAppGetLoginCodeServlet)
            ?: throw RuntimeException("类加载失败 -> $MiniAppGetLoginCodeServlet")
        cGetLoginCodeRequest = load(GetLoginCodeRequest)
            ?: throw RuntimeException("类加载失败 -> $GetLoginCodeRequest")
    }

    open fun syncGetLoginCode(miniAppId: String): String {
        val response = FromServiceMsgHook.awaitReply(loginRequest(miniAppId))
            ?: throw TaskTimeoutException("尝试小程序登录，获取js_code超时")
        return checkNotNull(ServiceMsgParseUtil.parseLoginCode(response)) { "小程序登录响应缺少结果" }
    }

    private fun loginRequest(miniAppId: String): ToServiceMsg {
        val packet = Packet::class.java.new("$currentUin")
        val miniAppGetLoginCodeServlet = cMiniAppGetLoginCodeServlet.new()
        val request = cGetLoginCodeRequest.new(miniAppId)
        val traceId: String? = miniAppGetLoginCodeServlet.invokeAs("getTraceId")
        val sendData: ByteArray? = request?.invokeAs("encode", Intent(), -1, traceId)
        packet.let {
            it.setSSOCommand("LightAppSvc.mini_program_auth.GetCode")
            it.putSendData(WupUtil.encode(sendData!!))
            it.setTimeout(9999L)
        }
        return packet.toMsg().also {
            it.appId = 537064392
            it.appSeq = miniAppId.toInt()
            it.serviceName = MsfService
        }
    }
}
