package me.teble.xposed.autodaily.hook

import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import com.github.kyuubiran.ezxhelper.utils.hookReplace
import com.tencent.qphone.base.remote.ToServiceMsg
import de.robv.android.xposed.XposedBridge
import me.teble.xposed.autodaily.hook.annotation.MethodHook
import me.teble.xposed.autodaily.hook.base.BaseHook
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.utils.LogUtil

class ToServiceMsgHook : BaseHook() {

    override val isCompatible: Boolean
        get() = ProcUtil.isMain

    override val enabled: Boolean
        get() = true

    @MethodHook("客户端消息拦截")
    private fun toServiceMsgHook() {
        findMethod(ToServiceMsg::class.java) { name == "setTimeout" && parameterTypes[0] == Long::class.java }.hookReplace { param ->
            if ((param.thisObject as ToServiceMsg).timeout != 9999L) {
                XposedBridge.invokeOriginalMethod(
                    param.method,
                    param.thisObject,
                    param.args
                )
            }
        }
    }

    /**
     * 嗅探外发 OIDB 包：把包含 9e9a 的命令与完整 hex 打到日志，
     * 便于手动在 QQ 内点击一次签到后，从日志拿到官方真实报文。
     */
    @MethodHook("发送包嗅探")
    private fun putWupBufferHook() {
        findMethod(ToServiceMsg::class.java) {
            name == "putWupBuffer" && parameterTypes.size == 1 && parameterTypes[0] == ByteArray::class.java
        }.hookAfter { param ->
            val msg = param.thisObject as ToServiceMsg
            val cmd = msg.serviceCmd ?: return@hookAfter
            if (!cmd.contains("9e9a", true)) return@hookAfter
            val buf = param.args[0] as? ByteArray ?: return@hookAfter
            if (buf.size > 1024) return@hookAfter
            LogUtil.i("sniff OIDB $cmd len=${buf.size} hex=${buf.joinToString("") { "%02x".format(it) }}")
        }
    }
}