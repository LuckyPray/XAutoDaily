package me.teble.xposed.autodaily.hook.function.proxy

import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.utils.TaskRunControl
import net.bytebuddy.implementation.bind.annotation.RuntimeType
import net.bytebuddy.implementation.bind.annotation.SuperCall
import net.bytebuddy.implementation.bind.annotation.This
import java.util.concurrent.Callable

class FunctionProxy {

    @RuntimeType
    fun intercept(@This function: BaseFunction, @SuperCall call: Callable<*>): Any? {
        val account = QApplicationUtil.requireAccount()
        return QApplicationUtil.withAccount(account) {
            function.ensureInitialized()
            TaskRunControl.ensureActive()
            account.checkCurrent()
            call.call()
        }
    }
}
