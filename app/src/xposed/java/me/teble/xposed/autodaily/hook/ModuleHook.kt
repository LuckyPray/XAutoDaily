package me.teble.xposed.autodaily.hook

import me.teble.xposed.autodaily.activity.common.MainActivity
import me.teble.xposed.autodaily.hook.core.findMethod
import me.teble.xposed.autodaily.hook.core.hookAfter

object ModuleHook {

    fun hookSelf() {
        findMethod(MainActivity::class.java) { name == "isEnabled" }.hookAfter {
            it.result = true
        }
    }
}
