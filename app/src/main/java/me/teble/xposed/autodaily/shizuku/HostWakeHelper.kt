package me.teble.xposed.autodaily.shizuku

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 宿主进程身份快照，通过 PID 启动时间戳防止 PID 复用误判。
 */
internal data class HostProcess(
    val pid: Int,
    val uid: Int,
    val name: String,
    val startTicks: Long,
) {
    fun isAlive(): Boolean = read(pid) == this

    companion object {
        fun read(pid: Int): HostProcess? = runCatching {
            require(pid > 0)
            val dir = File("/proc/$pid")
            val name = File(dir, "cmdline").readText().substringBefore('\u0000')
            require(name in WakeProtocol.hosts || WakeProtocol.hosts.any { name == "$it:MSF" })
            val uid = File(dir, "status").useLines { lines ->
                lines.first { it.startsWith("Uid:") }.split(Regex("\\s+"))[1].toInt()
            }
            val stat = File(dir, "stat").readText().substringAfterLast(") ").split(' ')
            HostProcess(pid, uid, name, stat[19].toLong())
        }.getOrNull()

        fun find(packageName: String, uid: Int): Set<HostProcess> = File("/proc").listFiles().orEmpty()
            .asSequence()
            .mapNotNull { it.name.toIntOrNull()?.let(::read) }
            .filter { it.uid == uid && (it.name == packageName || it.name == "$packageName:MSF") }
            .toSet()
    }
}

/**
 * 在特权守护进程中通过系统服务唤醒宿主主进程并发送会话交接广播。
 */
internal class HostWakeHelper(private val userId: Int) {
    private val pm by lazy { Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null) }
    private val pmClass by lazy { Class.forName("android.content.pm.IPackageManager") }

    fun packageInfo(packageName: String): PackageInfo {
        val method = pmClass.methods.first { it.name == "getPackageInfo" && it.parameterTypes.size == 3 }
        val flags: Any = if (method.parameterTypes[1] == Long::class.javaPrimitiveType) {
            PackageManager.GET_PROVIDERS.toLong()
        } else {
            PackageManager.GET_PROVIDERS
        }
        return checkNotNull(method.invoke(pm, packageName, flags, userId) as? PackageInfo) {
            "$packageName 未安装或不可见"
        }
    }

    fun wake(packageName: String) {
        require(packageName in WakeProtocol.hosts)
        val info = packageInfo(packageName)
        val candidates = listOf(
            "com.tencent.mqq.shared_file_accessor.ContentProviderImpl",
            "androidx.lifecycle.ProcessLifecycleOwnerInitializer",
            "androidx.startup.InitializationProvider",
        )
        val provider = candidates.firstNotNullOfOrNull { name ->
            info.providers?.firstOrNull {
                it.name == name && it.enabled && it.applicationInfo.enabled &&
                    it.packageName == packageName && it.processName == packageName &&
                    !it.authority.isNullOrBlank()
            }
        } ?: error("未找到可用的唤醒入口（$packageName）")
        val uri = Uri.Builder()
            .scheme("content")
            .authority(provider.authority.split(';').first())
            .path(WakeProtocol.WAKE_PATH)
            .build()
        invokeGetMimeType(uri)
    }

    fun offerSession(intent: Intent): Int {
        val iam = Class.forName("android.app.IActivityManager")
        val method = iam.methods.first { it.name == "broadcastIntent" && it.parameterTypes.size == 13 }
        return method.invoke(
            activityManager(),
            null,
            intent,
            null,
            null,
            0,
            null,
            null,
            null,
            -1,
            null,
            false,
            false,
            userId,
        ) as Int
    }

    private fun activityManager(): Any =
        runCatching { ActivityManager::class.java.getDeclaredMethod("getService").invoke(null) }
            .getOrElse { Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null) }

    private fun invokeGetMimeType(uri: Uri) {
        val am = activityManager()
        val iam = Class.forName("android.app.IActivityManager")
        val asyncMethod = listOf("getMimeTypeFilterAsync", "getProviderMimeTypeAsync").firstNotNullOfOrNull { name ->
            iam.methods.firstOrNull { it.name == name && it.parameterTypes.size == 3 }
        }
        if (asyncMethod == null) {
            iam.getMethod("getProviderMimeType", Uri::class.java, Int::class.javaPrimitiveType)
                .invoke(am, uri, userId)
            return
        }
        val callbackClass = Class.forName("android.os.RemoteCallback")
        val listenerClass = Class.forName("android.os.RemoteCallback\$OnResultListener")
        val complete = CountDownLatch(1)
        val listener = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { proxy, method, args ->
            when (method.name) {
                "onResult" -> {
                    complete.countDown()
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "XAutoDailyMimeCallback"
                else -> null
            }
        }
        val callback = callbackClass.getConstructor(listenerClass).newInstance(listener)
        asyncMethod.invoke(am, uri, userId, callback)
        check(complete.await(15, TimeUnit.SECONDS)) { "唤醒超时，目标应用未响应" }
    }
}
