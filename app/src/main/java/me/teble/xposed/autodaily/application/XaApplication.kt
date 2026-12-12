@file:SuppressLint("StaticFieldLeak")

package me.teble.xposed.autodaily.application

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.multidex.MultiDex
import androidx.multidex.MultiDexApplication
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.config.PACKAGE_NAME_TIM
import me.teble.xposed.autodaily.shizuku.DaemonConnectionManager
import me.teble.xposed.autodaily.shizuku.ShizukuApi
import rikka.shizuku.Shizuku

lateinit var xaApp: XaApplication

lateinit var context: Context

class XaApplication : MultiDexApplication() {

    companion object {
        var applicationScope = MainScope()
    }

    val qPackageState = mutableStateMapOf<String, Boolean>()

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    override fun onCreate() {
        super.onCreate()
        MultiDex.install(this)
        context = applicationContext
        xaApp = this
        applicationScope.launch { fetchAppList() }

        MMKV.initialize(this) {
            System.loadLibrary("xa_native")
        }
        Shizuku.pingBinder()
        ShizukuApi.init()
        DaemonConnectionManager.initialize()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        applicationScope.cancel("onLowMemory() called by system")
        applicationScope = MainScope()
    }
}

val qPackageSet = setOf(PACKAGE_NAME_QQ, PACKAGE_NAME_TIM)

suspend fun fetchAppList() {
    try {
        val hosts = withContext(IO) {
            qPackageSet.mapNotNull { pkg ->
                try {
                    xaApp.packageManager.getApplicationInfo(pkg, 0)
                    pkg to true
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }.toMap()
        }
        withContext(Main.immediate) {
            xaApp.qPackageState.clear()
            xaApp.qPackageState.putAll(hosts)
            Log.d("XALog", "宿主检测完成: ${hosts.keys}")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("XALog", "读取宿主应用列表失败", e)
    }
}
