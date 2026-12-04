package me.teble.xposed.autodaily.hook.function.impl

import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.bridge.MobileQQServiceBridge
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.inject.servlets.IntimateSpaceServlet
import me.teble.xposed.autodaily.hook.oidb.protocol.IntimateSpaceProtocol.SigninReq
import me.teble.xposed.autodaily.hook.oidb.protocol.IntimateSpaceProtocol.SigninRsp
import me.teble.xposed.autodaily.hook.oidb.protocol.IntimateSpaceProtocol.SpaceListReq
import me.teble.xposed.autodaily.hook.oidb.protocol.IntimateSpaceProtocol.SpaceListRsp
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol.Entry
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol.QWebReq
import me.teble.xposed.autodaily.hook.oidb.protocol.QWebProtocol.QWebRsp
import me.teble.xposed.autodaily.hook.utils.OidbUtil
import me.teble.xposed.autodaily.hook.utils.ServletUtil
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.task.model.IntimateSpaceInfo

open class IntimateSpaceManager : BaseFunction(
    TAG = "IntimateSpaceManager"
) {
    override fun init() = Unit

    private fun infoListRequest(): ToServiceMsg {
        return OidbUtil.makePkg(
            "IntimateSpace.trpc.qzone.intimate_space_profileaccess.SpaceprofileAccess.GetISpaceManegePage",
            QWebReq().apply {
                mergeFrom(ServletUtil.encodeReq(-1L, SpaceListReq().apply {
                    user.uid.set("")
                    user.setHasFlag(true)
                    need_space_id_only.set(false)
                    skip_relation_verification.set(false)
                }.toByteArray()))
                Extinfo.add(Entry().apply {
                    key.set("fc-appid")
                    value.set("98")
                })
                Extinfo.add(Entry().apply {
                    key.set("environment_id")
                    value.set("")
                })
            }.toByteArray()
        ).apply {
            attributes["attr_key_nt_kernel_flag"] = 32
        }
    }

    open fun getInfoList(): List<IntimateSpaceInfo>? {
        val request = infoListRequest()
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, IntimateSpaceServlet::class.java)
            ?: throw TaskTimeoutException("亲密空间列表 超时")
        val respBody = QWebRsp()
        return if (OidbUtil.parsePkg(response, respBody) == 1000 && respBody.retCode.get() == 0L) {
            val listRsp = SpaceListRsp().apply { mergeFrom(respBody.busiBuff.get().toByteArray()) }
            listRsp.spaces.get().map { space ->
                IntimateSpaceInfo(
                    spaceId = space.space_id.get(),
                    name = space.user.get().joinToString(", ") { member -> member.nick.get() },
                )
            }
        } else null
    }

    private fun signInRequest(cmdString: String, target: String, subBusId: String, source: String): ToServiceMsg {
        return OidbUtil.makeOIDBPkg(
            cmdString, 0x9144, 1,
            SigninReq().apply {
                this.bus_id.set("partner")
                this.target.set(target)
                this.sub_bus_id.set(subBusId)
                this.source.set(source)
            }.toByteArray()
        )
    }

    // 亲密空间
    open fun syncIntimateSignIn(spaceId: String): Boolean {
        val request = signInRequest("OidbSvcTrpcTcp.0x9144", spaceId, "2", "intimate")
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, IntimateSpaceServlet::class.java)
            ?: throw TaskTimeoutException("亲密空间签到 超时")
        val respBody = SigninRsp()
        return OidbUtil.parseOIDBPkg(response, response.wupBuffer, respBody) == 0 && respBody.bus_detail.has()
    }

    // 聊天侧栏
    open fun syncSidebarSignIn(friendUin: String, markId: Long): Boolean {
        val request = signInRequest("OidbSvcTrpcTcp.0x9144_1", friendUin, markId.toString(), "sidebar")
        val response = MobileQQServiceBridge.resolve()
            .syncRequest(request, IntimateSpaceServlet::class.java)
            ?: throw TaskTimeoutException("聊天侧栏签到 超时")
        val respBody = SigninRsp()
        return OidbUtil.parseOIDBPkg(response, response.wupBuffer, respBody) == 0 && respBody.bus_detail.has()
    }
}
