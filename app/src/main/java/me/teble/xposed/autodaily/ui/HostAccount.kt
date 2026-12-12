package me.teble.xposed.autodaily.ui

import androidx.compose.runtime.compositionLocalOf
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import java.util.concurrent.CancellationException

internal val LocalHostAccount = compositionLocalOf<HostAccountSession?> { null }
internal val LocalHostAccountReady = compositionLocalOf { false }

/** 点击发生时再次核对页面所属账号，配置写入始终使用打开页面时的会话。 */
internal fun HostAccountSession?.runForDisplayedAccount(action: () -> Unit) {
    if (this == null) {
        ToastUtil.send("请先登录账号")
        return
    }
    try {
        QApplicationUtil.withAccount(this, action)
    } catch (_: CancellationException) {
        ToastUtil.send("账号已切换，请重新操作")
    }
}
