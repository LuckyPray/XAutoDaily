package me.teble.xposed.autodaily.ui.scene

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.ui.LocalHostAccount
import me.teble.xposed.autodaily.ui.composable.SmallTitle
import me.teble.xposed.autodaily.ui.composable.Text
import me.teble.xposed.autodaily.ui.composable.XaScaffold
import me.teble.xposed.autodaily.ui.enable
import me.teble.xposed.autodaily.ui.graphics.SmootherShape
import me.teble.xposed.autodaily.ui.lastExecMsg
import me.teble.xposed.autodaily.ui.lastExecTime
import me.teble.xposed.autodaily.ui.layout.defaultNavigationBarPadding
import me.teble.xposed.autodaily.ui.nextShouldExecTime
import me.teble.xposed.autodaily.ui.reset
import me.teble.xposed.autodaily.ui.runForDisplayedAccount
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors
import me.teble.xposed.autodaily.utils.LogUtil

private data class TaskStateSnapshot(
    val task: Task,
    val lastExecTime: String,
    val lastExecMsg: String,
    val nextShouldExecTime: String,
)

@Composable
fun SignStateScene(
    backClick: () -> Unit
) {
    val account = LocalHostAccount.current
    val colors = colors
    var resetVersion by remember(account) { mutableIntStateOf(0) }
    var snapshots by remember(account) { mutableStateOf<List<TaskStateSnapshot>>(emptyList()) }

    LaunchedEffect(account, resetVersion) {
        if (account == null) {
            snapshots = emptyList()
            return@LaunchedEffect
        }
        try {
            snapshots = withContext(Dispatchers.IO) {
                val tasks = ConfigUtil.loadSaveConf().taskGroups.flatMap { it.tasks }
                QApplicationUtil.withAccount(account) {
                    tasks.filter { it.enable }.map { task ->
                        TaskStateSnapshot(
                            task = task,
                            lastExecTime = task.lastExecTime ?: "从未执行",
                            lastExecMsg = task.lastExecMsg ?: "从未执行",
                            nextShouldExecTime = task.nextShouldExecTime ?: "从未执行",
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(e, "读取签到状态失败")
        }
    }

    XaScaffold(
        text = "签到状态",
        backClick = backClick,
        containerColor = colors.colorBgLayout
    ) {
        AnimatedVisibility(
            snapshots.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Column(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)) {
                SmallTitle(title = "已启用的项目", modifier = Modifier)
                Text(
                    text = "长按任务可重置执行记录",
                    modifier = Modifier.padding(top = 4.dp),
                    style = TextStyle(fontSize = 12.sp),
                    color = { colors.colorTextSecondary },
                )
            }
        }
        Column(
            modifier = Modifier
                .clip(SmootherShape(12.dp))
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .defaultNavigationBarPadding()
                .background(colors.colorBgContainer, SmootherShape(12.dp)),
        ) {
            snapshots.forEach { item ->
                StateItem(
                    text = item.task.id,
                    infoText = "上次: ${item.lastExecTime}, 响应: ${item.lastExecMsg}\n" +
                        "下次: ${item.nextShouldExecTime}",
                    onLongClick = {
                        account.runForDisplayedAccount {
                            item.task.reset()
                            resetVersion++
                            ToastUtil.send("已重置执行记录")
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StateItem(
    modifier: Modifier = Modifier,
    text: String,
    infoText: String,
    onLongClick: () -> Unit,
) {
    val colors = colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SmootherShape(12.dp))
            .combinedClickable(
                onClick = {},
                onLongClickLabel = "重置执行记录",
                onLongClick = onLongClick,
            )
            .padding(vertical = 20.dp, horizontal = 16.dp)
    ) {
        Text(
            text = text,
            maxLines = 1,
            style = TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            ),
            color = { colors.colorText }
        )

        Text(
            text = infoText,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal
            ),
            color = { colors.colorTextSecondary }
        )
    }
}
