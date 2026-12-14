package me.teble.xposed.autodaily.hook

import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.annotation.MethodHook
import me.teble.xposed.autodaily.hook.base.BaseHook
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.core.HookEngineManager
import me.teble.xposed.autodaily.hook.core.findMethod
import me.teble.xposed.autodaily.hook.core.hookReplace

class ToServiceMsgHook : BaseHook() {

    override val isCompatible: Boolean
        get() = ProcUtil.isMain

    override val enabled: Boolean
        get() = true

    @MethodHook("客户端消息拦截")
    private fun toServiceMsgHook() {
        findMethod(ToServiceMsg::class.java) { name == "setTimeout" && parameterTypes[0] == Long::class.java }.hookReplace { param ->
            if ((param.thisObject as ToServiceMsg).timeout != 9999L) {
                HookEngineManager.engine.invokeOriginal(
                    param.method,
                    param.thisObject,
                    param.args
                )
            }
        }
    }
}