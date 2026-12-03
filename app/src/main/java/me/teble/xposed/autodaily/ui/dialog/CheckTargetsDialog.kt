package me.teble.xposed.autodaily.ui.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.ui.LocalHostAccount
import me.teble.xposed.autodaily.ui.composable.DialogButton
import me.teble.xposed.autodaily.ui.composable.DialogTopBar
import me.teble.xposed.autodaily.ui.composable.HintEditText
import me.teble.xposed.autodaily.ui.composable.SelectInfoItem
import me.teble.xposed.autodaily.ui.graphics.SmootherShape
import me.teble.xposed.autodaily.ui.icon.Icons
import me.teble.xposed.autodaily.ui.icon.icons.Search
import me.teble.xposed.autodaily.ui.layout.DialogHorizontalPadding
import me.teble.xposed.autodaily.ui.layout.defaultNavigationBarPadding
import me.teble.xposed.autodaily.ui.runForDisplayedAccount
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors
import me.teble.xposed.autodaily.utils.LogUtil

@Composable
fun CheckTargetsOverlayUI(
    type: String,
    initialValue: String,
    limit: Int,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val label = when (type) {
        "friend" -> "好友"
        "group" -> "群组"
        "guild" -> "频道"
        "intimateSpace" -> "亲密空间"
        else -> "对象"
    }
    val account = LocalHostAccount.current
    var loadAttempt by remember(type, account) { mutableIntStateOf(0) }
    var loaded by remember(type, initialValue, account, loadAttempt) { mutableStateOf<LoadedSelectionTargets?>(null) }
    var loadError by remember(type, initialValue, account, loadAttempt) { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(type, initialValue, account) {
        mutableStateOf<ArrayList<String>?>(null)
    }
    var searchText by rememberSaveable(type, initialValue, account) { mutableStateOf("") }

    LaunchedEffect(type, initialValue, account, loadAttempt) {
        if (account == null) {
            loadError = "请先登录宿主账号"
            return@LaunchedEffect
        }
        val restored = draft
        try {
            loaded = runInterruptible(Dispatchers.IO) {
                QApplicationUtil.withAccount(account) {
                    val saved = parseSelectedIds(initialValue)
                    val targets = includeSavedSelectionTargets(
                        loadSelectionTargets(type), if (restored == null) saved else saved + restored
                    )
                    LoadedSelectionTargets(targets, restored ?: saved)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(e, "获取${label}列表失败")
            loadError = "获取${label}列表失败，请重试"
        }
    }

    val list = loaded
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
        DialogTopBar(text = if (list == null) "${label}列表" else "${label}列表（${list.targets.size}）", iconClick = onDismiss)
        HorizontalDivider(
            color = colors.colorDialogDivider,
            modifier = Modifier.padding(DialogHorizontalPadding).padding(bottom = 16.dp)
        )
        if (list == null) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(loadError ?: "正在获取${label}列表…", color = colors.colorTextSecondary)
                if (loadError != null) TextButton("重试") { loadAttempt++ }
            }
            return@Column
        }

        fun selection() = draft ?: list.initialSelection
        val selected = selection()
        val selectedIds = remember(list, selected) {
            if (selected === list.initialSelection) list.initialIds else selected.toSet()
        }
        val ordered = remember(list, selectedIds) { list.ordered(selectedIds) }
        val visible = remember(ordered, searchText) { filterSelectionTargets(ordered, searchText) }
        val listState = rememberLazyListState()
        var selectionError by remember(list) { mutableStateOf<String?>(null) }
        fun updateSelection(updated: List<String>) {
            if (limit > 0 && updated.size > limit && updated.size >= selection().size) {
                selectionError = "最多选择 $limit 项"
            } else {
                // 勾选会移动列表项，保留当前滚动位置，方便继续选择。
                listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
                draft = ArrayList(updated)
                selectionError = null
            }
        }
        Column(Modifier.weight(1f).padding(DialogHorizontalPadding)) {
            SearchBar(text = { searchText }, onValueChange = {
                searchText = it
                listState.requestScrollToItem(0)
            })
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton("清空") { updateSelection(emptyList()) }
                TextButton(if (searchText.isBlank()) "反选" else "反选结果") {
                    updateSelection(updateTargetSelection(selection(), visible.map { it.id }, invert = true))
                }
                TextButton(if (searchText.isBlank()) "全选" else "全选结果") {
                    updateSelection(updateTargetSelection(selection(), visible.map { it.id }, invert = false))
                }
            }
            Text(
                text = "已选 ${selected.size} 项" + if (limit > 0) "，最多 $limit 项" else "",
                color = colors.colorTextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            selectionError?.let {
                Text(it, color = Color(0xFFFF4A4A), fontSize = 12.sp)
            }
            if (visible.isEmpty()) {
                Text(
                    if (searchText.isBlank()) "${label}列表为空" else "没有匹配的${label}",
                    color = colors.colorTextSecondary
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().clip(SmootherShape(12.dp))
            ) {
                items(visible, key = { it.id }) { target ->
                    SelectInfoItem(
                        text = target.title,
                        infoText = target.description,
                        modifier = Modifier.fillMaxWidth().clip(SmootherShape(12.dp)),
                        clickEnabled = { true },
                        enable = { target.id in selectedIds },
                        onClick = {
                            updateSelection(updateTargetSelection(selection(), listOf(target.id), invert = true))
                        }
                    )
                }
            }
            DialogButton(
                text = "确定",
                modifier = Modifier.defaultNavigationBarPadding().padding(top = 24.dp)
                    .align(Alignment.CenterHorizontally).fillMaxWidth(),
                clickEnabled = { limit <= 0 || selection().size <= limit },
                onClick = { account.runForDisplayedAccount { onConfirm(selection().joinToString(",")) } }
            )
        }
    }
}

private fun loadSelectionTargets(type: String): List<SelectionTarget> = when (type) {
    "friend" -> FunctionPool.friendsManager.getFriends().orEmpty().map {
        SelectionTarget(
            id = it.uin,
            title = it.remark?.takeIf(String::isNotBlank) ?: it.nike.ifBlank { it.uin },
            keywords = "${it.nike} ${it.remark.orEmpty()}"
        )
    }
    "group" -> FunctionPool.troopManager.getTroopInfoList().orEmpty().map {
        SelectionTarget(it.uin, it.name.ifBlank { it.uin })
    }
    "guild" -> FunctionPool.guildManager.getGuildInfoList().orEmpty().map {
        SelectionTarget(it.uin, it.name.ifBlank { it.uin })
    }
    "intimateSpace" -> FunctionPool.intimateSpaceManager.getInfoList().orEmpty().map {
        SelectionTarget(it.spaceId, it.name.ifBlank { it.spaceId })
    }
    else -> error("不支持的选择类型：$type")
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun TextButton(text: String, onClick: () -> Unit) {
    val fabColor = RippleConfiguration(
        color = colors.themeColor, rippleAlpha = RippleAlpha(
            pressedAlpha = 0.36f,
            focusedAlpha = 0.36f,
            draggedAlpha = 0.24f,
            hoveredAlpha = 0.16f
        )
    )

    CompositionLocalProvider(LocalRippleConfiguration provides fabColor) {
        Text(
            text = text,
            modifier = Modifier
                .clip(SmootherShape(4.dp))
                .clickable(
                    role = Role.Button,
                    onClick = onClick
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                color = colors.themeColor,
            )
        )
    }
}

@Composable
private fun SearchBar(text: () -> String, onValueChange: (String) -> Unit) {
    Row(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(SmootherShape(100.dp))
            .background(colors.colorBgSearch)
            .padding(vertical = 13.dp, horizontal = 12.dp)
    ) {
        Icon(
            imageVector = Icons.Search,
            tint = colors.colorTextSearch,
            contentDescription = ""
        )
        HintEditText(
            modifier = Modifier.padding(start = 12.dp).weight(1f),
            value = text,
            onValueChange = onValueChange,
            textStyle = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = colors.colorText,
            ),
            hintText = "关键词",
            hintTextStyle = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                color = colors.colorTextSearch,
            )
        )
    }
}
