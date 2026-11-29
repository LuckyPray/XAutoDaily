package me.teble.xposed.autodaily.shizuku

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.activity.common.MainActivity
import me.teble.xposed.autodaily.hook.base.hostAppName
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.utils.LogUtil
import java.lang.ref.WeakReference

/**
 * 在宿主前台提示持续的协议不兼容。成功接入兼容的守护后清除提示记录。
 */
internal object DaemonVersionNotice : Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    private var reportedProtocol: Int? = null
    private var pendingProtocol: Int? = null
    private var dialog: AlertDialog? = null
    private val confirmProtocol = Runnable {
        val version = pendingProtocol
        pendingProtocol = null
        if (version != null && !HostDaemonClient.isConnected) update(version)
    }

    /** 从第一条不兼容的交接消息起等待一个握手周期，期间仍可接入当前版本的守护。 */
    fun protocolMismatch(version: Int) {
        main.post {
            if (pendingProtocol == null) {
                if (reportedProtocol == version) return@post
                main.postDelayed(confirmProtocol, WakeProtocol.BOOTSTRAP_MS)
            }
            pendingProtocol = version
        }
    }

    fun connected() {
        main.post {
            main.removeCallbacks(confirmProtocol)
            pendingProtocol = null
            update(null)
        }
    }

    private fun protocolDetails(version: Int) = "宿主协议 ${WakeProtocol.VERSION}，守护协议 $version"

    private fun update(version: Int?) {
        if (version == null && ConfUnit.acknowledgedDaemonMismatch != null) {
            ConfUnit.acknowledgedDaemonMismatch = null
        }
        if (reportedProtocol == version) return
        reportedProtocol = version
        dialog?.dismiss()
        dialog = null
        if (version != null) {
            LogUtil.w("任务守护版本不匹配，${protocolDetails(version)}")
            showIfNeeded()
        }
    }

    private fun showIfNeeded() {
        val version = reportedProtocol ?: return
        val activity = foreground.get() ?: return
        if (dialog != null || activity.isFinishing || activity.isDestroyed) return
        val details = protocolDetails(version)
        if (ConfUnit.acknowledgedDaemonMismatch == details) return
        fun acknowledge() {
            if (reportedProtocol == version) ConfUnit.acknowledgedDaemonMismatch = details
        }
        val message = if (version > WakeProtocol.VERSION) {
            "请重启 ${hostAppName} 以加载新版模块。你也可以打开 XAutoDaily 查看任务守护状态。"
        } else {
            "请打开 XAutoDaily，让任务守护加载新版本。"
        }
        val theme = ConfUnit.theme
        val isDark = theme.isDark(activity.resources.configuration)
        val dialogTheme = if (isDark) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
        val notice = AlertDialog.Builder(activity, dialogTheme)
            .setTitle("XAutoDaily 任务守护版本不兼容")
            .setMessage(message)
            .setPositiveButton("打开 XAutoDaily") { _, _ ->
                val intent = Intent(Intent.ACTION_MAIN)
                    .setClassName(BuildConfig.APPLICATION_ID, MainActivity::class.java.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { activity.startActivity(intent) }
                    .onSuccess { acknowledge() }
                    .onFailure { ToastUtil.send(activity, "请从系统应用列表打开 XAutoDaily") }
            }
            .setNegativeButton("知道了") { _, _ -> acknowledge() }
            .setOnCancelListener { acknowledge() }
            .create()
        notice.setOwnerActivity(activity)
        val configurationListener = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                if (dialog !== notice || theme.isDark(newConfig) == isDark) return
                dialog = null
                notice.dismiss()
                main.post { showIfNeeded() }
            }

            override fun onLowMemory() = Unit
        }
        notice.setOnDismissListener {
            activity.unregisterComponentCallbacks(configurationListener)
            if (dialog === notice) dialog = null
        }
        try {
            notice.show()
            dialog = notice
            activity.registerComponentCallbacks(configurationListener)
        } catch (_: WindowManager.BadTokenException) {
            // 当前页面已退出，保留提示供下一个前台页面展示。
        }
    }

    override fun onActivityResumed(activity: Activity) {
        foreground = WeakReference(activity)
        activity.window.decorView.post { if (foreground.get() === activity) showIfNeeded() }
    }

    override fun onActivityPaused(activity: Activity) {
        if (foreground.get() === activity) foreground.clear()
        if (dialog?.ownerActivity === activity) {
            dialog?.dismiss()
            dialog = null
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
