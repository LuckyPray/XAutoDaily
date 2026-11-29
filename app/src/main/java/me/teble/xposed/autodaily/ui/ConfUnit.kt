@file:SuppressLint("UnsafeOptInUsageError")
package me.teble.xposed.autodaily.ui

import android.annotation.SuppressLint
import com.tencent.mmkv.MMKV
import kotlinx.serialization.Serializable
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.hook.config.ConfProxy
import me.teble.xposed.autodaily.hook.config.Config.accountConfig
import me.teble.xposed.autodaily.task.model.MetaInfo
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.util.Const
import me.teble.xposed.autodaily.task.util.Const.BLACK_THEME
import me.teble.xposed.autodaily.task.util.Const.BLOCK_UPDATE_ONE_DAY
import me.teble.xposed.autodaily.task.util.Const.BLOCK_UPDATE_VERSION
import me.teble.xposed.autodaily.task.util.Const.CN_TIME_DIFF
import me.teble.xposed.autodaily.task.util.Const.DISABLE_DAMAGE_ENV
import me.teble.xposed.autodaily.task.util.Const.ENABLE
import me.teble.xposed.autodaily.task.util.Const.ENABLE_DEBUG_LOG
import me.teble.xposed.autodaily.task.util.Const.ENABLE_TASK_EXCEPTION_NOTIFICATION
import me.teble.xposed.autodaily.task.util.Const.ENABLE_TASK_NOTIFICATION
import me.teble.xposed.autodaily.task.util.Const.ENV_VARIABLE
import me.teble.xposed.autodaily.task.util.Const.GLOBAL_ENABLE
import me.teble.xposed.autodaily.task.util.Const.LAST_EXEC_MSG
import me.teble.xposed.autodaily.task.util.Const.LAST_EXEC_TIME
import me.teble.xposed.autodaily.task.util.Const.LAST_FETCH_TIME
import me.teble.xposed.autodaily.task.util.Const.LOG_TO_XPOSED
import me.teble.xposed.autodaily.task.util.Const.LastModuleVersion
import me.teble.xposed.autodaily.task.util.Const.META_INFO_CACHE
import me.teble.xposed.autodaily.task.util.Const.NEED_SHOW_LOG
import me.teble.xposed.autodaily.task.util.Const.NEXT_SHOULD_EXEC_TIME
import me.teble.xposed.autodaily.task.util.Const.RETRY_COUNT
import me.teble.xposed.autodaily.task.util.Const.SHOW_TASK_TOAST
import me.teble.xposed.autodaily.task.util.Const.TASK_EXCEPTION_COUNT
import me.teble.xposed.autodaily.task.util.Const.TASK_EXEC_STATUS
import me.teble.xposed.autodaily.task.util.Const.THEME
import me.teble.xposed.autodaily.task.util.Const.USED_THREAD_POOL
import me.teble.xposed.autodaily.task.util.Const.XA_CONFIG
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme
import me.teble.xposed.autodaily.utils.TaskScheduleEvents
import me.teble.xposed.autodaily.utils.parse
import me.teble.xposed.autodaily.utils.toCode
import me.teble.xposed.autodaily.utils.toJsonString
import me.teble.xposed.autodaily.utils.toTheme

object ConfUnit {
    private val xaConfig by lazy {
        ConfProxy(MMKV.mmkvWithID("XAConfig", MMKV.MULTI_PROCESS_MODE))
    }

    internal fun clearGlobalConfig() {
        xaConfig.clearAll()
    }

    val needUpdate: Boolean
        get() {
            metaInfoCache?.let {
                if (BuildConfig.VERSION_CODE < it.app.versionCode) {
                    return true
                }
            }
            return false
        }

    // -------------------------------------------------- //
    var metaInfoCache: MetaInfo?
        get() {
            val str = xaConfig.getString(META_INFO_CACHE, "")
            return runCatching {
                if (str.isNotEmpty()) {
                    return str.parse()
                }
                return null
            }.getOrNull()
        }
        set(value) {
            xaConfig.putString(META_INFO_CACHE, value.toJsonString())
        }
    var encConfStr: String?
        get() = xaConfig.getString(XA_CONFIG)
        set(value) = xaConfig.putString(XA_CONFIG, value)
    var lastModuleVersion: Int
        get() = xaConfig.getInt(LastModuleVersion, 0)
        set(value) = xaConfig.putInt(LastModuleVersion, value)
    var lastFetchTime: Long
        get() = xaConfig.getLong(LAST_FETCH_TIME, 0)
        set(value) = xaConfig.putLong(LAST_FETCH_TIME, value)
    var blockUpdateOneDay: String?
        get() = xaConfig.getString(BLOCK_UPDATE_ONE_DAY)
        set(value) = xaConfig.putString(BLOCK_UPDATE_ONE_DAY, value)
    var skipUpdateVersion: String?
        get() = xaConfig.getString(BLOCK_UPDATE_VERSION)
        set(value) = xaConfig.putString(BLOCK_UPDATE_VERSION, value)
    internal var acknowledgedDaemonMismatch: String?
        get() = xaConfig.getString(Const.ACKNOWLEDGED_DAEMON_MISMATCH)?.substringAfterLast('/')
        set(value) = xaConfig.putString(Const.ACKNOWLEDGED_DAEMON_MISMATCH, value)
    var needShowUpdateLog: Boolean
        get() = xaConfig.getBoolean(NEED_SHOW_LOG, false)
        set(value) = xaConfig.putBoolean(NEED_SHOW_LOG, value)
    var usedThreadPool: Boolean
        get() = xaConfig.getBoolean(USED_THREAD_POOL, true)
        set(value) = xaConfig.putBoolean(USED_THREAD_POOL, value)
    var showTaskToast: Boolean
        get() = xaConfig.getBoolean(SHOW_TASK_TOAST, true)
        set(value) = xaConfig.putBoolean(SHOW_TASK_TOAST, value)
    var enableTaskNotification: Boolean
        get() = xaConfig.getBoolean(ENABLE_TASK_NOTIFICATION, false)
        set(value) = xaConfig.putBoolean(ENABLE_TASK_NOTIFICATION, value)
    var enableTaskExceptionNotification: Boolean
        get() = xaConfig.getBoolean(ENABLE_TASK_EXCEPTION_NOTIFICATION, true)
        set(value) = xaConfig.putBoolean(ENABLE_TASK_EXCEPTION_NOTIFICATION, value)
    var logToXposed: Boolean
        get() = xaConfig.getBoolean(LOG_TO_XPOSED, false)
        set(value) = xaConfig.putBoolean(LOG_TO_XPOSED, value)
    var enableDebugLog: Boolean
        get() = xaConfig.getBoolean(ENABLE_DEBUG_LOG, false)
        set(value) = xaConfig.putBoolean(ENABLE_DEBUG_LOG, value)
    var cnTimeDiff: Long
        get() = xaConfig.getLong(CN_TIME_DIFF, 0)
        set(value) = xaConfig.putLong(CN_TIME_DIFF, value)
    var disableDamageEnv: Boolean
        get() = xaConfig.getBoolean(DISABLE_DAMAGE_ENV, false)
        set(value) = xaConfig.putBoolean(DISABLE_DAMAGE_ENV, value)

    // -------------------------------------------------- //


    var keepAlive: Boolean
        get() = xaConfig.getBoolean(Const.KEEP_ALIVE, false)
        set(value) = xaConfig.putBoolean(Const.KEEP_ALIVE, value)
    var qKeepAlive: Boolean
        get() = xaConfig.getBoolean(Const.Q_KEEP_ALIVE, false)
        set(value) = xaConfig.putBoolean(Const.Q_KEEP_ALIVE, value)
    var timKeepAlive: Boolean
        get() = xaConfig.getBoolean(Const.TIM_KEEP_ALIVE, false)
        set(value) = xaConfig.putBoolean(Const.TIM_KEEP_ALIVE, value)
    var untrustedTouchEvents: Boolean
        get() = xaConfig.getBoolean(Const.UNTRUSTED_TOUCH_EVENTS, false)
        set(value) = xaConfig.putBoolean(Const.UNTRUSTED_TOUCH_EVENTS, value)
    var hiddenAppIcon: Boolean
        get() = xaConfig.getBoolean(Const.HIDDEN_APP_ICON, false)
        set(value) = xaConfig.putBoolean(Const.HIDDEN_APP_ICON, value)

    // -------------------------------------------------- //
    var globalEnable: Boolean
        get() = accountConfig.getBoolean(GLOBAL_ENABLE, false)
        set(value) {
            if (globalEnable == value) return
            accountConfig.putBoolean(GLOBAL_ENABLE, value)
            TaskScheduleEvents.changed()
        }

    var theme: XAutodailyTheme.Theme
        get() = xaConfig.getInt(THEME, XAutodailyTheme.Theme.System.toCode()).toTheme()
        set(value) = xaConfig.putInt(THEME, value.toCode())


    var blackTheme: Boolean
        get() = xaConfig.getBoolean(BLACK_THEME, false)
        set(value) = xaConfig.putBoolean(BLACK_THEME, value)
}

// -------------------------------------------------- //
var Task.enable: Boolean
    get() = accountConfig.getBoolean("${this.id}#${ENABLE}", false)
    set(value) {
        if (enable == value) return
        accountConfig.putBoolean("${this.id}#${ENABLE}", value)
        TaskScheduleEvents.changed()
    }

var Task.lastExecTime: String?
    get() = accountConfig.getString("${this.id}#${LAST_EXEC_TIME}")
    set(value) = accountConfig.putString("${this.id}#${LAST_EXEC_TIME}", value)

var Task.nextShouldExecTime: String?
    get() = accountConfig.getString("${this.id}#${NEXT_SHOULD_EXEC_TIME}")
    set(value) {
        if (nextShouldExecTime == value) return
        accountConfig.putString("${this.id}#${NEXT_SHOULD_EXEC_TIME}", value)
        TaskScheduleEvents.changed()
    }

var Task.lastExecMsg: String?
    get() = accountConfig.getString("${this.id}#${LAST_EXEC_MSG}")
    set(value) = accountConfig.putString("${this.id}#${LAST_EXEC_MSG}", value)

var Task.errInfo: TaskErrorInfo
    get() {
        val str = accountConfig.getString("${this.id}#${TASK_EXCEPTION_COUNT}") ?: ""
        return TaskErrorInfo.valueOf(str)
    }
    set(value) = accountConfig.putString("${this.id}#${TASK_EXCEPTION_COUNT}", value.toString())

var Task.taskExecStatus: TaskStatus
    get() {
        val str = accountConfig.getString("${this.id}#${TASK_EXEC_STATUS}") ?: ""
        return TaskStatus.valueOf(str)
    }
    set(value) = accountConfig.putString("${this.id}#${TASK_EXEC_STATUS}", value.toString())

var Task.retryCount: Int
    get() = accountConfig.getInt("${this.id}#${RETRY_COUNT}", 0)
    set(value) = accountConfig.putInt("${this.id}#${RETRY_COUNT}", value)

/**
 * 按异常发生时的签到日期累计次数，跨天后的第一次异常重新从一次计起。
 */
@Synchronized
internal fun Task.recordError(day: String): TaskErrorInfo {
    val previous = errInfo
    val count = if (previous.dateStr == day) previous.count + 1 else {
        retryCount = 0
        1
    }
    return TaskErrorInfo(day, count).also { errInfo = it }
}

/**
 * 当天达到异常上限后，按前台重试额度重新开放一次执行机会。
 */
@Synchronized
internal fun Task.retryAfterErrors(day: String, limit: Int): Boolean {
    if (!errInfo.isBlockedOn(day) || retryCount >= limit) return false
    retryCount++
    errInfo = TaskErrorInfo(day, 0)
    return true
}

fun Task.reset() {
    this.lastExecTime = null
    this.lastExecMsg = null
    this.nextShouldExecTime = null
    this.errInfo = TaskErrorInfo()
    this.retryCount = 0
    this.taskExecStatus = TaskStatus()
}

fun Task.getVariable(
    name: String, default: String
): String = accountConfig.getString("${this.id}#${ENV_VARIABLE}#${name}", default)

fun Task.setVariable(
    name: String, value: String?
) = accountConfig.putString("${this.id}#${ENV_VARIABLE}#${name}", value)

@Serializable
data class TaskStatus(
    var successCount: Int,
    var reqCount: Int,
    var lastExecDate: String,
) {
    constructor() : this(0, 0, "")

    override fun toString(): String {
        return "${successCount}|${reqCount}|${lastExecDate}"
    }

    companion object {
        fun valueOf(str: String): TaskStatus {
            runCatching {
                val arr = str.split("|")
                return TaskStatus(arr[0].toInt(), arr[1].toInt(), arr[2])
            }.getOrElse { return TaskStatus(0, 0, "") }
        }
    }
}

@Serializable
data class TaskErrorInfo(
    var dateStr: String = "",
    var count: Int = 0
) {

    /**
     * 三次异常只暂停记录当日的任务，旧版本保存的历史计数也按此规则读取。
     */
    fun isBlockedOn(day: String): Boolean = dateStr == day && count >= 3

    override fun toString(): String {
        return "${dateStr}|${count}"
    }

    companion object {
        fun valueOf(str: String): TaskErrorInfo {
            runCatching {
                val split = str.split("|")
                return TaskErrorInfo(split[0], split[1].toInt())
            }.getOrElse { return TaskErrorInfo() }
        }
    }
}
