package me.teble.xposed.autodaily.ui.scene

import androidx.compose.runtime.Composable
import me.teble.xposed.autodaily.ui.composable.XaScaffold
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors

@Composable
fun ScriptScene(
    backClick: () -> Unit,
) {
    XaScaffold(
        text = "自定义脚本",
        backClick = backClick,
        containerColor = colors.colorBgLayout
    ) {

    }
}
