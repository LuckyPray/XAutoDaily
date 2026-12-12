package me.teble.xposed.autodaily.activity.common

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.application.xaApp
import me.teble.xposed.autodaily.shizuku.DaemonConnectionManager
import me.teble.xposed.autodaily.shizuku.ShizukuApi
import me.teble.xposed.autodaily.ui.ConfUnit

@Stable
class SettingViewModel : ViewModel() {

    val shizukuState by derivedStateOf {
        ShizukuApi.isPermissionGranted && ShizukuApi.binderAvailable
    }


    var keepAlive by mutableStateOf(ConfUnit.keepAlive)


    var qqKeepAlive by mutableStateOf(ConfUnit.qKeepAlive)

    var timKeepAlive by mutableStateOf(ConfUnit.timKeepAlive)

    var showThemeDialog by mutableStateOf(false)

    var untrustedTouchEvents by mutableStateOf(
        ShizukuApi.readActualUntrustedTouchDisabled() ?: ConfUnit.untrustedTouchEvents
    )

    var hiddenAppIcon by mutableStateOf(ConfUnit.hiddenAppIcon)

    private val touchMutex = Mutex()
    @Volatile
    private var updatingUntrustedTouch = false

    fun updateKeepAliveChecked(bool: Boolean) {
        ConfUnit.keepAlive = bool
        keepAlive = bool
        saveKeepAliveConfig()
    }

    fun updateQQKeepAlive(bool: Boolean) {
        ConfUnit.qKeepAlive = bool
        qqKeepAlive = bool
        saveKeepAliveConfig()
    }


    fun updateTimKeepAlive(bool: Boolean) {
        ConfUnit.timKeepAlive = bool
        timKeepAlive = bool
        saveKeepAliveConfig()
    }

    private fun saveKeepAliveConfig() {
        DaemonConnectionManager.configChanged()
    }


    fun updateUntrustedTouchEvents(bool: Boolean) {
        if (updatingUntrustedTouch) return
        viewModelScope.launch(Dispatchers.IO) {
            touchMutex.withLock {
                updatingUntrustedTouch = true
                try {
                    val result = ShizukuApi.setUntrustedTouchEvents(bool)
                    val synced = result.actualDisabled ?: if (result.succeeded) bool else null
                    if (synced != null) {
                        ConfUnit.untrustedTouchEvents = synced
                        withContext(Dispatchers.Main) {
                            untrustedTouchEvents = synced
                        }
                    }
                } finally {
                    updatingUntrustedTouch = false
                }
            }
        }
    }


    fun updateHiddenAppIcon(bool: Boolean) {
        ConfUnit.hiddenAppIcon = bool
        hiddenAppIcon = bool
        xaApp.packageManager.setComponentEnabledSetting(
            ComponentName(xaApp, MainActivity::class.java.name + "Alias"),
            if (bool) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    fun showThemeDialog() {
        updateThemeDialogState(true)
    }

    fun dismissThemeDialog() {
        updateThemeDialogState(false)
    }

    fun updateThemeDialogState(boolean: Boolean) {
        if (showThemeDialog != boolean)
            showThemeDialog = boolean
    }
}
