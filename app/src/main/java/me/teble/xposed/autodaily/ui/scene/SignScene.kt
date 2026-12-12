package me.teble.xposed.autodaily.ui.scene

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskGroup
import me.teble.xposed.autodaily.ui.composable.SmallTitle
import me.teble.xposed.autodaily.ui.composable.SwitchInfoDivideItem
import me.teble.xposed.autodaily.ui.composable.SwitchInfoItem
import me.teble.xposed.autodaily.ui.composable.SwitchTextItem
import me.teble.xposed.autodaily.ui.composable.XaScaffold
import me.teble.xposed.autodaily.ui.LocalHostAccount
import me.teble.xposed.autodaily.ui.runForDisplayedAccount
import me.teble.xposed.autodaily.ui.graphics.SmootherShape
import me.teble.xposed.autodaily.ui.layout.defaultNavigationBarPadding
import me.teble.xposed.autodaily.ui.theme.DefaultAlpha
import me.teble.xposed.autodaily.ui.theme.DisabledAlpha
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors


@Composable
fun SignScene(
    backClick: () -> Unit,
    hasBackProvider: () -> Boolean,
    onNavigateToEditEnvs: (taskGroup: String, taskId: String) -> Unit,
    signViewModel: SignViewModel = viewModel()
) {
    val account = LocalHostAccount.current
    val colors = colors
    LaunchedEffect(account) {
        signViewModel.refreshForAccount(account)
    }
    XaScaffold(
        text = "签到配置",
        backClick = backClick,
        hasBackProvider = hasBackProvider,
        containerColor = colors.colorBgLayout
    ) {

        val ready = { signViewModel.isReadyFor(account) }
        SwitchTextItem(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SmootherShape(12.dp))
                .drawBehind {
                    drawRect(colors.colorBgContainer)
                },
            text = "总开关",
            onClick = { enabled ->
                if (ready()) account.runForDisplayedAccount { signViewModel.updateGlobalEnable(enabled) }
            },
            clickEnabled = ready,
            enable = signViewModel::globalEnable
        )
        GroupColumn(
            onNavigateToEditEnvs = onNavigateToEditEnvs,
            taskGroupList = signViewModel.taskGroups,
            enable = { ready() && signViewModel.globalEnable },
            isTaskEnabled = signViewModel::isTaskEnabled,
            onTaskEnabledChange = { task, enabled ->
                if (ready()) account.runForDisplayedAccount { signViewModel.updateTaskEnabled(task, enabled) }
            },
        )
    }

}

@Composable
private fun ColumnScope.GroupColumn(
    onNavigateToEditEnvs: (taskGroup: String, taskId: String) -> Unit,
    taskGroupList: List<TaskGroup>,
    enable: () -> Boolean,
    isTaskEnabled: (String) -> Boolean,
    onTaskEnabledChange: (Task, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .weight(1f, false)
            .padding(top = 16.dp)
            .clip(SmootherShape(12.dp))
            .verticalScroll(rememberScrollState())
            .defaultNavigationBarPadding(),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        taskGroupList.forEach { taskGroup ->
            key(taskGroup.id) {
                SignItem(onNavigateToEditEnvs, taskGroup, enable, isTaskEnabled, onTaskEnabledChange)
            }

        }

    }
}

@Composable
private fun SignItem(
    onNavigateToEditEnvs: (taskGroup: String, taskId: String) -> Unit,
    taskGroup: TaskGroup,
    enable: () -> Boolean,
    isTaskEnabled: (String) -> Boolean,
    onTaskEnabledChange: (Task, Boolean) -> Unit,
) {
    val groupTitle by remember { derivedStateOf { taskGroup.id } }


    val tasks by remember { derivedStateOf { taskGroup.tasks } }

    val itemAlpha: Float by animateFloatAsState(
        targetValue = if (enable()) DefaultAlpha else DisabledAlpha,
        animationSpec = spring(), label = "switch item"
    )

    val colors = colors

    Column {
        SmallTitle(
            title = groupTitle,
            modifier = Modifier
                .padding(bottom = 8.dp, start = 16.dp),
        )


        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SmootherShape(12.dp))
                .drawBehind {
                    drawRect(colors.colorBgContainer)
                }
                .graphicsLayer {
                    alpha = itemAlpha
                }
        ) {
            tasks.forEach { task ->
                val checked = { isTaskEnabled(task.id) }
                val setEnabled: (Boolean) -> Unit = { enabled ->
                    onTaskEnabledChange(task, enabled)
                }
                val clickFlag by remember {
                    derivedStateOf { task.envs?.any { it.isEditable } == true }
                }
                val desc by remember { derivedStateOf { task.desc } }
                val title by remember { derivedStateOf { task.id } }

                if (desc.isNotBlank()) {
                    if (clickFlag) {
                        SwitchInfoDivideItem(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmootherShape(12.dp)),
                            enable = checked,
                            text = title,
                            infoText = desc,
                            clickEnabled = enable,
                            onClick = {
                                onNavigateToEditEnvs(taskGroup.id, task.id)
                            },
                            onChange = setEnabled,
                        )
                    } else {
                        SwitchInfoItem(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmootherShape(12.dp)),
                            enable = checked,
                            clickEnabled = enable,
                            text = title,
                            infoText = desc,
                            onClick = setEnabled
                        )
                    }


                } else {
                    if (clickFlag) {
                        SwitchInfoDivideItem(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmootherShape(12.dp)),
                            enable = checked,
                            text = title,
                            infoText = "点击编辑参数",
                            clickEnabled = enable,
                            onClick = {
                                onNavigateToEditEnvs(taskGroup.id, task.id)
                            },
                            onChange = setEnabled
                        )
                    } else {
                        SwitchTextItem(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmootherShape(12.dp)),
                            enable = checked,
                            text = title,
                            clickEnabled = enable,
                            onClick = setEnabled
                        )
                    }


                }
            }

        }
    }
}
