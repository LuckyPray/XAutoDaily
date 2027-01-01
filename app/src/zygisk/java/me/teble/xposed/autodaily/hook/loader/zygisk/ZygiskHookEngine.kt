package me.teble.xposed.autodaily.hook.loader.zygisk

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.core.HookChain
import me.teble.xposed.autodaily.hook.core.HookFramework
import me.teble.xposed.autodaily.hook.core.HookParam
import me.teble.xposed.autodaily.hook.core.IHookEngine
import me.teble.xposed.autodaily.hook.core.Unhook
import me.teble.xposed.autodaily.hook.core.hookBefore
import java.lang.reflect.Member

@Keep
class ZygiskHookEngine : IHookEngine {

    override val frameworkName: String = HookFramework.ZYGISK

    private val mainDispatcher by lazy {
        Handler(Looper.getMainLooper()).asCoroutineDispatcher("xa-main")
    }

    override fun onApplicationCreate() {
        if (!ProcUtil.isMain && !ProcUtil.isTool) return
        runCatching {
            Dispatchers::class.java.getDeclaredMethod("getMain").hookBefore { param ->
                param.result = mainDispatcher
            }
        }.onFailure {
            log(Log.ERROR, "XALog", "hook Dispatchers.getMain failed", it)
        }
    }

    override fun hookBefore(method: Member, priority: Int, callback: (HookParam) -> Unit): Unhook =
        ZygiskHookBridge.hookBefore(method, priority, callback)

    override fun hookAfter(method: Member, priority: Int, callback: (HookParam) -> Unit): Unhook =
        ZygiskHookBridge.hookAfter(method, priority, callback)

    override fun hookReplace(method: Member, priority: Int, callback: (HookChain) -> Any?): Unhook =
        ZygiskHookBridge.hookReplace(method, priority, callback)

    override fun invokeOriginal(method: Member, thisObject: Any?, args: Array<Any?>): Any? =
        ZygiskHookBridge.invokeOriginal(method, thisObject, args)

    override fun log(priority: Int, tag: String?, msg: String, t: Throwable?) {
        ZygiskEntry.log(priority, tag ?: "XALog", msg, t)
    }
}
