package me.teble.xposed.autodaily.hook.loader.xposed

import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import me.teble.xposed.autodaily.hook.core.HookCallState
import me.teble.xposed.autodaily.hook.core.HookChain
import me.teble.xposed.autodaily.hook.core.HookContract
import me.teble.xposed.autodaily.hook.core.HookParam
import me.teble.xposed.autodaily.hook.core.IHookEngine
import me.teble.xposed.autodaily.hook.core.HookFramework
import me.teble.xposed.autodaily.hook.core.Unhook
import java.lang.reflect.Member

class XposedHookEngine : IHookEngine {

    override val frameworkName: String = HookFramework.XPOSED

    override fun hookBefore(
        method: Member,
        priority: Int,
        callback: (HookParam) -> Unit,
    ): Unhook {
        val unhook = XposedBridge.hookMethod(
            method,
            object : XC_MethodHook(priority) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val state = HookParamAdapter(param)
                    callback(state)
                }
            },
        )
        return Unhook { unhook.unhook() }
    }

    override fun hookAfter(
        method: Member,
        priority: Int,
        callback: (HookParam) -> Unit,
    ): Unhook {
        val unhook = XposedBridge.hookMethod(
            method,
            object : XC_MethodHook(priority) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val state = HookParamAdapter(param)
                    callback(state)
                }
            },
        )
        return Unhook { unhook.unhook() }
    }

    override fun hookReplace(
        method: Member,
        priority: Int,
        callback: (HookChain) -> Any?,
    ): Unhook {
        val unhook = XposedBridge.hookMethod(
            method,
            object : XC_MethodHook(priority) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val adapter = HookParamAdapter(param)
                    val chain = object : HookChain, HookParam by adapter {
                        override fun proceed(args: Array<Any?>): Any? {
                            return invokeOriginal(method, param.thisObject, args)
                        }
                    }
                    try {
                        val value = callback(chain)
                        if (!adapter.isMutated) {
                            param.result = HookContract.result(method, value)
                        }
                    } catch (t: Throwable) {
                        param.throwable = t
                    }
                }
            },
        )
        return Unhook { unhook.unhook() }
    }

    override fun invokeOriginal(method: Member, thisObject: Any?, args: Array<Any?>): Any? {
        return HookContract.original {
            XposedBridge.invokeOriginalMethod(method, thisObject, args)
        }
    }

    override fun log(priority: Int, tag: String?, msg: String, t: Throwable?) {
        val label = tag ?: "XALog"
        val text = if (t == null) msg else "$msg\n${Log.getStackTraceString(t)}"
        XposedBridge.log("$label : $text")
    }

    private class HookParamAdapter(
        private val raw: XC_MethodHook.MethodHookParam,
    ) : HookParam {
        var isMutated: Boolean = false
            private set

        override val method: Member
            get() = raw.method

        override val thisObject: Any?
            get() = raw.thisObject

        override var args: Array<Any?>
            get() = raw.args
            set(value) {
                raw.args = value
            }

        override var result: Any?
            get() = raw.result
            set(value) {
                raw.result = HookContract.result(raw.method, value)
                isMutated = true
            }

        override var throwable: Throwable?
            get() = raw.throwable
            set(value) {
                raw.throwable = value
                isMutated = true
            }
    }
}
