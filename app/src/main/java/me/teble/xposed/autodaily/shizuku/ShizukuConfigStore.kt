package me.teble.xposed.autodaily.shizuku

import kotlinx.collections.immutable.persistentMapOf
import me.teble.xposed.autodaily.application.xaApp
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.config.PACKAGE_NAME_TIM
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.utils.toJsonString
import java.io.File

/**
 * 保存完整的用户守护配置，不依赖 Shizuku 的临时连接状态。
 */
object ShizukuConfigStore {
    @Synchronized
    fun saveCurrent() {
        val conf = ShizukuConf(
            enableKeepAlive = ConfUnit.keepAlive && !DaemonConnectionManager.paused,
            alivePackages = persistentMapOf(
                PACKAGE_NAME_QQ to ConfUnit.qKeepAlive,
                PACKAGE_NAME_TIM to ConfUnit.timKeepAlive,
            ),
        )
        val externalDir = checkNotNull(xaApp.getExternalFilesDir(null)) {
            "无法访问配置目录，请检查存储权限"
        }
        val dir = File(externalDir, "conf")
        writeFileAtomically(File(dir, "conf.json"), conf.toJsonString().toByteArray(Charsets.UTF_8))
    }
}
