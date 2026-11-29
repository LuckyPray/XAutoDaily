package me.teble.xposed.autodaily.hook.function.base

import me.teble.xposed.autodaily.hook.notification.XANotification
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskRunControl
import java.util.concurrent.CancellationException

abstract class BaseFunction(
    val TAG: String
) {
    abstract fun init()

    private var reportedInitFailure = false
    private val initialization = lazy {
        try {
            TaskRunControl.ensureActive()
            init()
            TaskRunControl.ensureActive()
            reportedInitFailure = false
            LogUtil.i("function [$TAG] is initialize success.$this")
        } catch (e: Exception) {
            if (e is CancellationException || e is InterruptedException) throw e
            TaskRunControl.ensureActive()
            if (!reportedInitFailure) {
                reportedInitFailure = true
                ToastUtil.send("初始化功能${TAG}失败。")
                XANotification.notify("初始化功能${TAG}失败，请查看日志")
                LogUtil.e(e, "function [$TAG] is initialize fail. ${e.message}")
            }
            throw FunctionInitException("初始化功能${TAG}失败", e)
        }
    }

    /** 首次成功后复用初始化结果，初始化异常由调用方处理，下次调用可以重试。 */
    fun ensureInitialized() {
        initialization.value
    }
}
