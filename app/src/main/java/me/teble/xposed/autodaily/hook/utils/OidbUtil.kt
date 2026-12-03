package me.teble.xposed.autodaily.hook.utils

import com.tencent.mobileqq.pb.ByteStringMicro
import com.tencent.mobileqq.pb.MessageMicro
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.base.hostVersionName
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil.currentUin
import tencent.im.oidb.oidb_sso

object OidbUtil {
    fun createToServiceMsg(serviceCmd: String?): ToServiceMsg {
        return ToServiceMsg("mobileqq.service", "$currentUin", serviceCmd)
    }

    fun makePkg(cmdString: String, reqBody: ByteArray, timeout: Long = 30_000L): ToServiceMsg {
        return createToServiceMsg(cmdString).apply {
            putWupBuffer(reqBody)
            this.timeout = timeout
        }
    }

    fun makeOIDBPkg(cmdString: String, cmdFlag: Int, serviceType: Int, reqBody: ByteArray, timeout: Long = 30_000L): ToServiceMsg {
        val oidbPkg = oidb_sso.OIDBSSOPkg().apply {
            uint32_command.set(cmdFlag)
            uint32_service_type.set(serviceType)
            uint32_result.set(0)
            str_client_version.set("android $hostVersionName")
            bytes_bodybuffer.set(ByteStringMicro.copyFrom(reqBody))
        }
        return makePkg(cmdString, oidbPkg.toByteArray(), timeout)
    }

    fun parsePkg(response: FromServiceMsg, respBody: MessageMicro<*>?): Int {
        val resultCode = response.resultCode
        if (resultCode == 1000 && respBody != null) {
            try {
                respBody.mergeFrom(response.wupBuffer)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        return resultCode
    }

    fun parseOIDBPkg(response: FromServiceMsg, data: Any?, respBody: MessageMicro<*>?): Int {
        return parseOIDBPkg(response, data, oidb_sso.OIDBSSOPkg(), respBody)
    }

    fun parseOIDBPkg(response: FromServiceMsg, data: Any?, oidbPkg: oidb_sso.OIDBSSOPkg?, respBody: MessageMicro<*>?): Int {
        var resultCode = response.resultCode
        if (resultCode == 1000) {
            if (oidbPkg != null && data != null) {
                try {
                    oidbPkg.mergeFrom(data as ByteArray?)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            if (oidbPkg != null) {
                if (oidbPkg.uint32_result.get().also { resultCode = it } != 0) {
                    response.extraData.putString("str_error_msg", oidbPkg.str_error_msg.get())
                }
                if (respBody != null && oidbPkg.bytes_bodybuffer.has() && oidbPkg.bytes_bodybuffer.get() != null) {
                    try {
                        respBody.mergeFrom(oidbPkg.bytes_bodybuffer.get().toByteArray())
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }
        return resultCode
    }
}
