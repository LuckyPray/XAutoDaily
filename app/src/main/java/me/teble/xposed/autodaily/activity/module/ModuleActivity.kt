package me.teble.xposed.autodaily.activity.module

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.Window
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.agoines.system.common.navigationBarLightMode
import com.agoines.system.common.setNavigationBarTranslation
import com.agoines.system.common.setStatusBarTranslation
import com.agoines.system.common.statusBarLightMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.teble.xposed.autodaily.activity.common.ThemeViewModel
import me.teble.xposed.autodaily.hook.proxy.activity.BaseActivity
import me.teble.xposed.autodaily.hook.proxy.activity.injectRes
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.ui.LocalHostAccount
import me.teble.xposed.autodaily.ui.LocalHostAccountReady
import me.teble.xposed.autodaily.ui.XAutoDailyApp
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme
import me.teble.xposed.autodaily.utils.LogUtil
import java.lang.ref.WeakReference

class ModuleActivity : BaseActivity() {
    companion object {
        var composeViewContext = WeakReference<Context>(null)
    }

    private val viewModel: ThemeViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        setStatusBarTranslation()
        setNavigationBarTranslation()
        enableEdgeToEdge()
        setSystemBarMode(!XAutodailyTheme.getCurrentTheme().isDark(resources.configuration))

        super.onCreate(savedInstanceState)
        // 状态栏和导航栏沉浸
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        refreshAccount()

        setContent {

            composeViewContext = WeakReference(LocalContext.current)
            val lightSystemBars = !viewModel.currentTheme.isDark(LocalConfiguration.current)
            SideEffect { setSystemBarMode(lightSystemBars) }

            XAutodailyTheme(
                isBlack = viewModel.blackTheme,
                colorTheme = viewModel.currentTheme
            ) {
                val account by QApplicationUtil.sessions.collectAsState()
                val accountReady by QApplicationUtil.sessionsInitialized.collectAsState()
                CompositionLocalProvider(
                    LocalHostAccount provides account,
                    LocalHostAccountReady provides accountReady,
                ) {
                    XAutoDailyApp(viewModel)
                }
            }

        }
    }

    private fun setSystemBarMode(enable: Boolean) {
        window.statusBarLightMode(enable)
        window.navigationBarLightMode(enable)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        injectActivityResources()
        super.onConfigurationChanged(newConfig)
    }

    override fun onResume() {
        injectActivityResources()
        super.onResume()
        refreshAccount()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshAccount()
    }

    private fun refreshAccount() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                QApplicationUtil.refreshAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(e, "刷新宿主登录会话失败")
            }
        }
    }

    private fun injectActivityResources() {
        val activityResources = resources
        injectRes(activityResources)
        composeViewContext.get()?.resources?.let { composeResources ->
            if (composeResources !== activityResources) injectRes(composeResources)
        }
    }
}
