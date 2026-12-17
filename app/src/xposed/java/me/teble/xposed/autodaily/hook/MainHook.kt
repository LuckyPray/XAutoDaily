package me.teble.xposed.autodaily.hook

import android.util.Log
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import me.teble.xposed.autodaily.config.PACKAGE_NAME_SELF
import me.teble.xposed.autodaily.hook.base.modulePath
import me.teble.xposed.autodaily.hook.core.HookEngineManager
import me.teble.xposed.autodaily.hook.core.InjectionGuard
import me.teble.xposed.autodaily.hook.enums.QQTypeEnum
import me.teble.xposed.autodaily.hook.loader.xposed.XposedHookEngine

class MainHook : IXposedHookLoadPackage, IXposedHookZygoteInit {

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        modulePath = startupParam.modulePath
    }

    override fun handleLoadPackage(loadPackageParam: LoadPackageParam) {
        val packageName = loadPackageParam.packageName
        if (packageName == PACKAGE_NAME_SELF) {
            if (!HookEngineManager.isInitialized) {
                HookEngineManager.engine = XposedHookEngine()
            }
            ModuleHook.hookSelf()
            return
        }

        if (QQTypeEnum.contain(packageName)) {
            if (!InjectionGuard.tryAcquire(InjectionGuard.MODE_XPOSED)) {
                Log.w(
                    "XALog",
                    "Xposed init skipped: ${InjectionGuard.activeMode()} already active",
                )
                return
            }
            if (!HookEngineManager.isInitialized) {
                HookEngineManager.engine = XposedHookEngine()
            }
            ModuleEntry.handleLoadHost(
                packageName = packageName,
                processName = loadPackageParam.processName,
                classLoader = loadPackageParam.classLoader,
                modPath = modulePath,
            )
        }
    }
}
