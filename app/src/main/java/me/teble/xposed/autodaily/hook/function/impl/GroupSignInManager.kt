package me.teble.xposed.autodaily.hook.function.impl

import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.base.hostVersionName
import me.teble.xposed.autodaily.hook.bridge.MobileQQServiceBridge
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.inject.servlets.TroopClockInServlet
import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0xeb7
import me.teble.xposed.autodaily.hook.utils.OidbUtil
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil.currentUin
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.LogUtil

open class GroupSignInManager : BaseFunction(
    TAG = "GroupSignInManager"
) {

    override fun init() = Unit

    private fun signInRequest(groupUin: String): ToServiceMsg {
        return OidbUtil.makeOIDBPkg(
            "OidbSvc.0xeb7", 0xeb7, 1,
            oidb_0xeb7.ReqBody().apply {
                signInWriteReq.set(oidb_0xeb7.StSignInWriteReq().apply {
                    groupId.set(groupUin)
                    uid.set("$currentUin")
                    clientVersion.set(hostVersionName)
                })
            }.toByteArray()
        ).apply {
            extraData.putString("troopUin", groupUin)
            extraData.putString("memberUin", "$currentUin")
            extraData.putInt("signInScene", 0)
            extraData.putBoolean("isWrite", true)
        }
    }

    open fun syncSignIn(groupUin: String): Boolean {
        LogUtil.i("group signIn -> $groupUin")
        val request = signInRequest(groupUin)
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, TroopClockInServlet::class.java)
            ?: throw TaskTimeoutException("群签到 $groupUin 超时")
        val respBody = oidb_0xeb7.RspBody()
        val parseResult = OidbUtil.parseOIDBPkg(response, response.wupBuffer, respBody)
        val retCode = respBody.signInWriteRsp.ret.code.get()
        if (parseResult != 0 || retCode != 0) {
            val retMsg = respBody.signInWriteRsp.ret.msg.get()
            LogUtil.w("group signIn failed -> group=$groupUin, oidb=$parseResult, retCode=$retCode, retMsg=$retMsg")
            return false
        }
        return true
    }
}
