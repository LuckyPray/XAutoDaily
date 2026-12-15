package me.teble.xposed.autodaily.hook

import android.content.Context
import android.util.Log
import dalvik.system.BaseDexClassLoader
import me.teble.xposed.autodaily.hook.core.Unhook
import me.teble.xposed.autodaily.hook.core.hookAfter
import me.teble.xposed.autodaily.hook.core.hookAllConstructorsAfter
import me.teble.xposed.autodaily.hook.core.hookBefore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object TinkerStartupHook {

    // 宿主桥接尚未安装，此阶段只能使用系统日志，不能触发 LogUtil 的业务依赖初始化。
    private const val TAG = "XALog"
    private val QFIX_APPLICATION_CLASSES = listOf(
        "com.tencent.common.app.QFixApplicationImplProxy",
        "com.tencent.common.app.QFixApplicationImpl",
    )

    private val installed = AtomicBoolean(false)

    fun initializeBeforeAppCreate(
        initialClassLoader: ClassLoader,
        hostPackageName: String,
        onRuntimeClassLoaderReady: (ClassLoader) -> Unit,
    ) {
        if (!installed.compareAndSet(false, true)) {
            return
        }

        val completed = AtomicBoolean(false)
        val callingThread = AtomicReference<Thread?>()
        val capturedClassLoader = AtomicReference<ClassLoader?>()
        val attachHooks = AtomicReference<List<Unhook>?>()
        val constructorHooks = AtomicReference<List<Unhook>?>()

        fun cleanup() {
            attachHooks.getAndSet(null)?.forEach { it.unhook() }
            constructorHooks.getAndSet(null)?.forEach { it.unhook() }
        }

        fun complete(runtimeClassLoader: ClassLoader) {
            if (!completed.compareAndSet(false, true)) {
                return
            }
            callingThread.set(null)
            cleanup()
            Log.i(TAG, "Using host runtime class loader: $runtimeClassLoader")
            try {
                onRuntimeClassLoaderReady(runtimeClassLoader)
            } catch (e: Throwable) {
                if (runtimeClassLoader === initialClassLoader) {
                    throw e
                }
                Log.e(TAG, "Runtime class loader initialization failed, trying initial loader", e)
                onRuntimeClassLoaderReady(initialClassLoader)
            }
        }

        try {
            val attachBaseContext = QFIX_APPLICATION_CLASSES.firstNotNullOfOrNull { className ->
                runCatching {
                    initialClassLoader.loadClass(className)
                        .getDeclaredMethod("attachBaseContext", Context::class.java)
                }.getOrNull()
            }
            if (attachBaseContext == null) {
                complete(initialClassLoader)
                return
            }

            val beforeHook = attachBaseContext.hookBefore {
                callingThread.set(Thread.currentThread())
            }
            val afterHook = attachBaseContext.hookAfter { param ->
                val fallbackLoader =
                    (param.args.getOrNull(0) as? Context)?.classLoader ?: initialClassLoader
                complete(capturedClassLoader.get() ?: fallbackLoader)
            }
            attachHooks.set(listOf(beforeHook, afterHook))
            if (beforeHook === Unhook.NOOP || afterHook === Unhook.NOOP) {
                Log.w(TAG, "Tinker attachBaseContext hook unavailable, using initial class loader")
                complete(initialClassLoader)
                return
            }

            constructorHooks.set(
                BaseDexClassLoader::class.java.hookAllConstructorsAfter { param ->
                    if (callingThread.get() !== Thread.currentThread()) {
                        return@hookAllConstructorsAfter
                    }

                    val classLoader = param.thisObject as ClassLoader
                    if (!isTinkerClassLoader(classLoader, hostPackageName)) {
                        return@hookAllConstructorsAfter
                    }

                    if (capturedClassLoader.compareAndSet(null, classLoader)) {
                        Log.i(TAG, "Captured Tinker class loader: $classLoader")
                    }
                },
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to install Tinker startup hook, using initial class loader", e)
            complete(initialClassLoader)
        }
    }

    private fun isTinkerClassLoader(classLoader: ClassLoader, hostPackageName: String): Boolean {
        val description = classLoader.toString()
        if (description.contains("me.teble.xposed.autodaily")) {
            return false
        }
        val className = classLoader.javaClass.name
        return className.contains("TinkerClassLoader") ||
            description.contains("/tinker/") ||
            className == "dalvik.system.DelegateLastClassLoader" &&
            description.contains(hostPackageName)
    }
}
