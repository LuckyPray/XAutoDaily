package me.teble.xposed.autodaily.ui.scene

import androidx.compose.runtime.Composable
import me.teble.xposed.autodaily.ui.composable.XaScaffold
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors

@Composable
fun DebugScene(
    backClick: () -> Unit,
) {
    XaScaffold(
        text = "调试",
        backClick = backClick,
        containerColor = colors.colorBgLayout
    ) {

    }
}
