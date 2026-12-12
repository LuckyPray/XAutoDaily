package me.teble.xposed.autodaily.activity.common

import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.agoines.system.common.navigationBarLightMode
import com.agoines.system.common.navigationBarLightOldMode
import com.agoines.system.common.setNavigationBarTranslation
import com.agoines.system.common.setStatusBarTranslation
import com.agoines.system.common.statusBarLightMode
import com.agoines.system.common.statusBarLightOldMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.teble.xposed.autodaily.application.fetchAppList
import me.teble.xposed.autodaily.shizuku.DaemonConnectionManager
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ThemeViewModel by viewModels()
    private var hostRefreshJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setStatusBarTranslation()
        setNavigationBarTranslation()
        enableEdgeToEdge()
        setSystemBarOldMode(!XAutodailyTheme.getAppTheme().isDark(resources.configuration))
        super.onCreate(savedInstanceState)
        // 状态栏和导航栏沉浸
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            val lightSystemBars = !viewModel.currentTheme.isDark(LocalConfiguration.current)
            SideEffect { setSystemBarMode(lightSystemBars) }

            XAutodailyTheme(
                isBlack = viewModel.blackTheme,
                colorTheme = viewModel.currentTheme
            ) {
                ModuleApp(viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!DaemonConnectionManager.running && !DaemonConnectionManager.starting) {
            DaemonConnectionManager.recover()
        }
        hostRefreshJob?.cancel()
        hostRefreshJob = lifecycleScope.launch { fetchAppList() }
    }

    override fun onStop() {
        hostRefreshJob?.cancel()
        super.onStop()
    }

    private fun setSystemBarOldMode(enable: Boolean) {
        window.statusBarLightOldMode(enable)
        window.navigationBarLightOldMode(enable)
    }

    private fun setSystemBarMode(enable: Boolean) {
        window.statusBarLightMode(enable)
        window.navigationBarLightMode(enable)
    }
}
