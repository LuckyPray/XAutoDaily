package me.teble.xposed.autodaily.hook.proxy

import android.app.Instrumentation
import android.os.Handler
import android.util.Log
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.base.moduleClassLoader
import me.teble.xposed.autodaily.hook.core.HookEngineManager
import me.teble.xposed.autodaily.hook.proxy.activity.IActivityManagerHandler
import me.teble.xposed.autodaily.hook.proxy.activity.MyHandler
import me.teble.xposed.autodaily.hook.proxy.activity.MyInstrumentation
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.utils.*
import java.lang.reflect.Proxy

object ProxyManager {

    const val STUB_DEFAULT_QQ_ACTIVITY = "com.tencent.mobileqq.activity.photo.CameraPreviewActivity"
    const val STUB_DEFAULT_QQ_SERVICE = "com.tencent.mobileqq.emosm.web.MessengerService"
    const val ACTIVITY_PROXY_INTENT = "xautodaily_proxy_intent"

    val init by lazy {
        try {
            LogUtil.d("start init proxy manager")
            val currentActivityThread = load("android.app.ActivityThread")!!
                .fieldValue("sCurrentActivityThread")!!
            replaceInstrumentation(currentActivityThread)
            replaceHandler(currentActivityThread)
            replaceIActivityManager()
            try {
                replaceIActivityTaskManager()
            } catch (e: Exception) {}
        } catch (e: Exception) {
            ToastUtil.send("代理初始化失败")
            LogUtil.e(e)
            if (HookEngineManager.isInitialized) {
                HookEngineManager.engine.log(Log.ERROR, "XALog", "ProxyManager init fail", e)
            }
        }
    }

    private fun replaceInstrumentation(activityThread: Any) {
        val fInstrumentation = activityThread.field("mInstrumentation")!!
        val mInstrumentation = fInstrumentation.get(activityThread) as Instrumentation
        fInstrumentation.set(activityThread, MyInstrumentation(mInstrumentation))
        LogUtil.d("replace Instrumentation success")
    }

    private fun replaceHandler(activityThread: Any) {
        val handler: Handler = activityThread.fieldValueAs("mH")!!
        val fCallback = handler.field("mCallback")!!
        val callback = fCallback.get(handler) as Handler.Callback?
        fCallback.set(handler, MyHandler(callback))
        LogUtil.d("replace Handler success")
    }

    private fun replaceIActivityManager() {
        val cSingleton = load("android.util.Singleton")!!
        val mInstance = load("android.app.ActivityManagerNative")?.fieldValue(cSingleton)
            ?: load("android.app.ActivityManager")?.fieldValue(cSingleton)
        val fmInstance = mInstance?.field("mInstance")
        val activityManager = mInstance?.invoke("get")!!
        fmInstance?.set(
            mInstance, Proxy.newProxyInstance(
                moduleClassLoader,
                arrayOf(load("android.app.IActivityManager")),
                IActivityManagerHandler(activityManager)
            )
        )
        LogUtil.d("replace IActivityManager success")
    }

    private fun replaceIActivityTaskManager() {
        val cSingleton = load("android.util.Singleton")!!
        val mInstance = load("android.app.ActivityTaskManager")?.fieldValue(cSingleton)
        val fmInstance = mInstance?.field("mInstance")
        val activityTaskManager = mInstance?.invoke("get")!!
        fmInstance?.set(
            mInstance, Proxy.newProxyInstance(
                moduleClassLoader,
                arrayOf(load("android.app.IActivityTaskManager")),
                IActivityManagerHandler(activityTaskManager)
            )
        )
        LogUtil.d("replace IActivityTaskManager success")
    }
}