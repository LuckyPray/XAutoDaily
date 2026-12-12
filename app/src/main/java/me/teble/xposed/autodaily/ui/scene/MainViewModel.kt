package me.teble.xposed.autodaily.ui.scene

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.enable
import me.teble.xposed.autodaily.ui.scene.base.BaseViewModel
import me.teble.xposed.autodaily.utils.TaskExecutor

@Stable
class MainViewModel : BaseViewModel() {

    private var lastClickTime by mutableLongStateOf(0L)
    private var accountRefreshJob: Job? = null

    var execTaskNum by mutableIntStateOf(0)

    var noticeText by mutableStateOf("")
    var turnTaskSize by mutableIntStateOf(0)

    init {
        initNotice()
    }

    internal fun refreshForAccount(account: HostAccountSession?) {
        accountRefreshJob?.cancel()
        if (account == null) {
            execTaskNum = 0
            turnTaskSize = 0
            return
        }
        accountRefreshJob = viewModelScope.launch {
            try {
                val (num, enabledCount) = withContext(Dispatchers.IO) {
                    QApplicationUtil.withAccount(account) {
                        val executed = ConfigUtil.getCurrentExecTaskNum()
                        val enabled = ConfigUtil.loadSaveConf().taskGroups
                            .flatMap { it.tasks }
                            .count { it.enable }
                        executed to enabled
                    }
                }
                turnTaskSize = enabledCount
                execTaskNum = 0
                for (i in 1..num) {
                    delay(15)
                    execTaskNum = i
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showSnackbar(e.stackTraceToString())
            }
        }
    }

    private fun initNotice() {
        viewModelScope.launch(Dispatchers.IO) {
            val meta = ConfUnit.metaInfoCache ?: ConfigUtil.fetchMeta()
            if (System.currentTimeMillis() - ConfUnit.lastFetchTime > 60 * 60 * 1000L) {
                ConfigUtil.fetchMeta()
            }
            meta?.let {
                withContext(Dispatchers.Main) {
                    noticeText = it.notice?.trimEnd() ?: "暂无公告"
                }
            } ?: run {
                showSnackbar("拉取公告失败")
            }
        }
    }

    internal fun signClick(account: HostAccountSession) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastClickTime < 5000L) {
            showSnackbar("点那么快怎么不上天呢")
            return
        }
        lastClickTime = currentTime
        TaskExecutor.handler.obtainMessage(TaskExecutor.EXEC_TASK, account).sendToTarget()
    }
}
