package me.teble.xposed.autodaily.ui.scene

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.task.util.EnvFormatUtil
import me.teble.xposed.autodaily.task.util.SECOND_ENV_NAME
import me.teble.xposed.autodaily.task.util.editableEnvsFor
import me.teble.xposed.autodaily.ui.LocalHostAccount
import me.teble.xposed.autodaily.ui.LocalHostAccountReady
import me.teble.xposed.autodaily.ui.composable.DatePicker
import me.teble.xposed.autodaily.ui.composable.FloatingButton
import me.teble.xposed.autodaily.ui.composable.HintEditText
import me.teble.xposed.autodaily.ui.composable.IconEditText
import me.teble.xposed.autodaily.ui.composable.SmallTitle
import me.teble.xposed.autodaily.ui.composable.Text
import me.teble.xposed.autodaily.ui.composable.XaScaffold
import me.teble.xposed.autodaily.ui.dialog.TASK_ENV_SELECTION_RESULT
import me.teble.xposed.autodaily.ui.getVariable
import me.teble.xposed.autodaily.ui.graphics.SmootherShape
import me.teble.xposed.autodaily.ui.layout.defaultNavigationBarPadding
import me.teble.xposed.autodaily.ui.nextShouldExecTime
import me.teble.xposed.autodaily.ui.setVariable
import me.teble.xposed.autodaily.ui.theme.DisabledAlpha
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskScheduleEvents

@Composable
fun EditEnvScene(
    onNavigateToSelection: (type: String, name: String, value: String, limit: Int, accountUin: Long) -> Unit,
    backClick: () -> Unit,
    savedStateHandle: SavedStateHandle,
    groupId: String,
    taskId: String
) {
    val account = LocalHostAccount.current
    val accountReady = LocalHostAccountReady.current
    val scope = rememberCoroutineScope()
    var task by remember(groupId, taskId, account) { mutableStateOf<Task?>(null) }
    var defaults by remember(groupId, taskId, account) { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 不把 account?.uin 放入 rememberSaveable inputs，避免冷启动账号从 null 变为同一 UIN 时误清草稿；
    // 跨账号隔离改由持久化的 draftUin 显式核验。
    var values by rememberSaveable(groupId, taskId) {
        mutableStateOf<HashMap<String, String>?>(null)
    }
    var draftUin by rememberSaveable(groupId, taskId) {
        mutableStateOf<Long?>(null)
    }
    var loading by remember(groupId, taskId, account) { mutableStateOf(true) }
    var loadError by remember(groupId, taskId, account) { mutableStateOf<String?>(null) }
    var saveAttempted by remember(groupId, taskId, account) { mutableStateOf(false) }
    var saving by remember(groupId, taskId, account) { mutableStateOf(false) }
    var timeScrolling by remember(groupId, taskId, account) { mutableStateOf(false) }

    LaunchedEffect(groupId, taskId, accountReady, account) {
        if (!accountReady && account == null) {
            return@LaunchedEffect
        }
        try {
            if (account == null) {
                loadError = "请先登录账号"
                return@LaunchedEffect
            }
            if (draftUin != account.uin) {
                values = null
                draftUin = null
            }
            val loadedTask = withContext(Dispatchers.IO) {
                ConfigUtil.loadSaveConf().taskGroups.firstOrNull { it.id == groupId }
                    ?.tasks?.firstOrNull { it.id == taskId }
            }
            if (loadedTask == null) {
                loadError = "未找到该任务，请返回并更新配置"
            } else {
                val envs = editableEnvsFor(loadedTask)
                val (storedValues, defaultValues) = withContext(Dispatchers.IO) {
                    QApplicationUtil.withAccount(account) {
                        val stored = envs.associate { it.name to loadedTask.getVariable(it.name, "") }
                        val fallback = envs.associate { env ->
                            env.name to runCatching {
                                EnvFormatUtil.format(env.default, mutableMapOf())
                            }.getOrElse {
                                if (it is CancellationException) throw it
                                LogUtil.e(it, "解析变量默认值失败：${env.name}")
                                env.default
                            }
                        }
                        stored to fallback
                    }
                }
                defaults = defaultValues
                if (values == null || draftUin != account.uin) {
                    values = HashMap(storedValues)
                    draftUin = account.uin
                }
                task = loadedTask
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(e, "读取任务参数失败")
            loadError = "读取任务参数失败，请返回后重试"
        } finally {
            loading = false
        }
    }

    val selectionResult by savedStateHandle
        .getStateFlow<ArrayList<String>?>(TASK_ENV_SELECTION_RESULT, null).collectAsState()
    LaunchedEffect(selectionResult, task, account, draftUin, saving) {
        if (saving) return@LaunchedEffect
        val result = selectionResult ?: return@LaunchedEffect
        val currentTask = task
        val currentAccount = account
        if (result.size != 4) {
            savedStateHandle[TASK_ENV_SELECTION_RESULT] = null
            return@LaunchedEffect
        }
        if (currentAccount != null && result[3] != currentAccount.uin.toString()) {
            savedStateHandle[TASK_ENV_SELECTION_RESULT] = null
            return@LaunchedEffect
        }
        if (currentTask != null && values != null && currentAccount != null && draftUin == currentAccount.uin) {
            values = HashMap(applyTaskEnvSelection(editableEnvsFor(currentTask), values.orEmpty(), result.take(3)))
            savedStateHandle[TASK_ENV_SELECTION_RESULT] = null
        }
    }

    val envs = task?.let(::editableEnvsFor).orEmpty()
    val time = if (task?.isCronTask == true) taskTime(envs, values.orEmpty(), defaults) else null
    val inputEnvs = if (time != null) {
        envs.filterNot {
            it.name == "hour" || it.name == "minute" ||
                (time.second != null && it.name == SECOND_ENV_NAME)
        }
    } else envs
    val palette = colors
    XaScaffold(
        text = taskId,
        backClick = backClick,
        floatingActionButton = {
            if (!loading && task != null && envs.isNotEmpty() && account != null && draftUin == account.uin) {
                FloatingButton(
                    modifier = Modifier.padding(end = 16.dp, bottom = 16.dp),
                    onClick = {
                        if (saving) return@FloatingButton
                        if (timeScrolling) {
                            ToastUtil.send("请等时间滚轮停稳后再保存")
                            return@FloatingButton
                        }
                        saveAttempted = true
                        val currentTask = task ?: return@FloatingButton
                        val currentAccount = account
                        if (draftUin != currentAccount.uin) return@FloatingButton
                        val draft = HashMap(values.orEmpty())
                        val snapshotDefaults = defaults
                        val snapshotEnvs = envs
                        val hasError = snapshotEnvs.any { env ->
                            taskEnvValueError(env, draft[env.name].orEmpty()) != null
                        }
                        if (hasError) {
                            ToastUtil.send("请检查填写的参数")
                            return@FloatingButton
                        }
                        saving = true
                        scope.launch {
                            try {
                                // Cron 计算会枚举秒级匹配，放在后台线程执行以避免阻塞主线程。
                                val normalized = withContext(Dispatchers.IO) {
                                    QApplicationUtil.withAccount(currentAccount) {
                                        val timeChanged = snapshotEnvs.filter {
                                            it.name == "hour" || it.name == "minute" || it.name == SECOND_ENV_NAME
                                        }.any { env ->
                                            val fallback = snapshotDefaults[env.name].orEmpty()
                                            currentTask.getVariable(env.name, fallback) !=
                                                draft[env.name].orEmpty().ifEmpty { fallback }
                                        }
                                        val errors = saveTaskEnvValues(snapshotEnvs, draft) { name, value ->
                                            currentTask.setVariable(name, value)
                                        }
                                        if (errors.isNotEmpty()) {
                                            null
                                        } else {
                                            if (currentTask.isCronTask && timeChanged) {
                                                currentTask.nextShouldExecTime = ConfigUtil.computeNextExecTime(currentTask)
                                                TaskScheduleEvents.changed()
                                            }
                                            HashMap(snapshotEnvs.associate {
                                                it.name to normalizeTaskEnvValue(it, draft[it.name].orEmpty())
                                            })
                                        }
                                    }
                                }
                                if (normalized == null) {
                                    ToastUtil.send("请检查填写的参数")
                                } else {
                                    if (account === currentAccount && draftUin == currentAccount.uin && values == draft) {
                                        values = normalized
                                    }
                                    ToastUtil.send("保存成功")
                                }
                            } catch (e: CancellationException) {
                                if (!currentAccount.isCurrent()) {
                                    ToastUtil.send("账号已切换，请重新操作")
                                } else {
                                    throw e
                                }
                            } catch (e: Exception) {
                                LogUtil.e(e, "保存任务参数失败")
                                ToastUtil.send("保存失败，详情请查看日志")
                            } finally {
                                if (account === currentAccount) {
                                    saving = false
                                }
                            }
                        }
                    }
                )
            }
        },
        containerColor = palette.colorBgContainer
    ) {
        when {
            loading -> Text("正在读取参数…", Modifier.padding(16.dp), color = palette.colorText)
            loadError != null -> Text(loadError!!, Modifier.padding(16.dp), color = palette.colorText)
            account == null || draftUin != account.uin -> Text("正在读取参数…", Modifier.padding(16.dp), color = palette.colorText)
            envs.isEmpty() -> Text("没有需要编辑的参数", Modifier.padding(16.dp), color = palette.colorText)
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().defaultNavigationBarPadding(),
                contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp)
            ) {
                if (inputEnvs.isNotEmpty()) {
                    item {
                        Text(
                            "留空将使用默认值，无默认值的项为必填",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = TextStyle(fontSize = 12.sp),
                            color = palette.colorTextSecondary
                        )
                    }
                }
                items(inputEnvs, key = { it.name }) { env ->
                    val value = values?.get(env.name).orEmpty()
                    val hint = defaults[env.name].orEmpty().ifEmpty { "请填写${env.name}" }
                    val error = taskEnvValueError(env, value)
                        .takeIf { saveAttempted || value.isNotEmpty() }
                    Column(Modifier.padding(bottom = 20.dp)) {
                        SmallTitle(
                            title = env.desc.ifBlank { env.name },
                            modifier = Modifier.padding(bottom = 8.dp, start = 16.dp, top = 8.dp)
                        )
                        val inputModifier = Modifier.fillMaxWidth()
                            .clip(SmootherShape(12.dp))
                            .drawBehind { drawRect(palette.colorBgEdit) }
                        val updateValue: (String) -> Unit = { updated ->
                            if (!saving) {
                                values = HashMap(values.orEmpty()).apply { put(env.name, updated) }
                            }
                        }
                        if (env.type in listOf("friend", "group", "guild", "intimateSpace", "lolArea")) {
                            IconEditText(
                                value = { value },
                                modifier = inputModifier,
                                enabled = !saving,
                                hintText = hint,
                                iconClick = {
                                    if (saving) return@IconEditText
                                    val currentAccount = account ?: return@IconEditText
                                    if (draftUin != currentAccount.uin) return@IconEditText
                                    onNavigateToSelection(
                                        env.type, env.name,
                                        value.ifEmpty { defaults[env.name].orEmpty() }, env.limit,
                                        currentAccount.uin
                                    )
                                },
                                onValueChange = updateValue
                            )
                        } else {
                            HintEditText(
                                value = { value },
                                modifier = inputModifier.padding(vertical = 18.dp, horizontal = 16.dp),
                                textStyle = TextStyle(fontSize = 18.sp, color = palette.colorText),
                                singleLine = env.type == "num",
                                enabled = !saving,
                                hintText = hint,
                                hintTextStyle = TextStyle(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = palette.colorText.copy(alpha = DisabledAlpha)
                                ),
                                onValueChange = updateValue
                            )
                        }
                        if (error != null) {
                            Text(
                                error, Modifier.padding(start = 16.dp, top = 6.dp),
                                style = TextStyle(fontSize = 12.sp), color = Color(0xFFFF4A4A)
                            )
                        }
                    }
                }
                if (time != null) {
                    item(key = "task-execution-time") {
                        SmallTitle("执行时间", Modifier.padding(start = 16.dp, top = 8.dp))
                        DatePicker(
                            hour = time.hour,
                            minute = time.minute,
                            second = time.second,
                            enabled = !saving,
                            onScrollingChanged = { timeScrolling = it },
                        ) { duration ->
                            if (saving) return@DatePicker
                            values = HashMap(values.orEmpty()).apply {
                                put("hour", duration.inWholeHours.toString())
                                put("minute", (duration.inWholeMinutes % 60).toString())
                                if (time.second != null) {
                                    put(SECOND_ENV_NAME, (duration.inWholeSeconds % 60).toString())
                                }
                            }
                        }
                        envs.filter {
                            it.name == "hour" || it.name == "minute" ||
                                (time.second != null && it.name == SECOND_ENV_NAME)
                        }.forEach { env ->
                            val value = values?.get(env.name).orEmpty()
                            taskEnvValueError(env, value)
                                ?.takeIf { saveAttempted || value.isNotEmpty() }
                                ?.let { error ->
                                    val label = when (env.name) {
                                        "hour" -> "小时"
                                        "minute" -> "分钟"
                                        else -> "秒"
                                    }
                                    Text(
                                        "$label：$error",
                                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                        style = TextStyle(fontSize = 12.sp),
                                        color = Color(0xFFFF4A4A)
                                    )
                                }
                        }
                    }
                }
            }
        }
    }
}
