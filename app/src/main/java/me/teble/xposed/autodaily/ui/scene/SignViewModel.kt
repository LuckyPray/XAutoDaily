package me.teble.xposed.autodaily.ui.scene

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskGroup
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.enable
import me.teble.xposed.autodaily.ui.scene.base.BaseViewModel
import me.teble.xposed.autodaily.utils.LogUtil

@Stable
class SignViewModel : BaseViewModel() {

    private var refreshJob: Job? = null
    private var mutationVersion = 0L

    private var loadedAccount by mutableStateOf<HostAccountSession?>(null)

    var globalEnable by mutableStateOf(false)
        private set

    val taskGroups = mutableStateListOf<TaskGroup>()
    private val enabledTasks = mutableStateMapOf<String, Boolean>()

    internal fun isReadyFor(account: HostAccountSession?): Boolean =
        account != null && loadedAccount === account

    internal fun refreshForAccount(account: HostAccountSession?) {
        refreshJob?.cancel()
        if (loadedAccount !== account) {
            loadedAccount = null
            globalEnable = false
            enabledTasks.clear()
        }
        if (account == null) return
        val startMutation = mutationVersion
        refreshJob = viewModelScope.launch {
            try {
                val (groups, global, states) = withContext(Dispatchers.IO) {
                    val conf = ConfigUtil.loadSaveConf()
                    QApplicationUtil.withAccount(account) {
                        val map = conf.taskGroups.flatMap { it.tasks }.associate { it.id to it.enable }
                        Triple(conf.taskGroups, ConfUnit.globalEnable, map)
                    }
                }
                if (mutationVersion != startMutation || !account.isCurrent()) return@launch
                taskGroups.clear()
                taskGroups.addAll(groups)
                globalEnable = global
                enabledTasks.clear()
                enabledTasks.putAll(states)
                loadedAccount = account
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(e, "读取签到配置失败")
            }
        }
    }

    fun isTaskEnabled(taskId: String): Boolean = enabledTasks[taskId] == true

    fun updateGlobalEnable(enabled: Boolean) {
        mutationVersion++
        ConfUnit.globalEnable = enabled
        globalEnable = enabled
    }

    fun updateTaskEnabled(task: Task, enabled: Boolean) {
        mutationVersion++
        task.enable = enabled
        enabledTasks[task.id] = enabled
    }
}