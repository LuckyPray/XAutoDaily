package me.teble.xposed.autodaily.ui.composable


import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import me.teble.xposed.autodaily.ui.graphics.SmootherShape
import me.teble.xposed.autodaily.ui.theme.DefaultAlpha
import me.teble.xposed.autodaily.ui.theme.DisabledFontAlpha
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.colors
import me.teble.xposed.autodaily.ui.theme.XAutodailyTheme.signFontFamily
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds


@Composable
fun DatePicker(
    modifier: Modifier = Modifier,
    hour: Int = 0,
    minute: Int = 0,
    second: Int? = null,
    enabled: Boolean = true,
    onScrollingChanged: (Boolean) -> Unit = { },
    onScrollFinish: (time: Duration) -> Unit = { },
) {

    val currentOnScrollFinish by rememberUpdatedState(onScrollFinish)
    val currentOnScrollingChanged by rememberUpdatedState(onScrollingChanged)
    var selectedTime by remember(hour, minute, second) {
        mutableStateOf(
            Triple(
                hour.coerceIn(0, 23),
                minute.coerceIn(0, 59),
                (second ?: 0).coerceIn(0, 59),
            )
        )
    }
    var hourScrolling by remember { mutableStateOf(false) }
    var minuteScrolling by remember { mutableStateOf(false) }
    var secondScrolling by remember { mutableStateOf(false) }

    fun emitSelectedTime() {
        currentOnScrollFinish(
            selectedTime.first.hours +
                selectedTime.second.minutes +
                (if (second != null) selectedTime.third.seconds else Duration.ZERO)
        )
    }

    LaunchedEffect(hourScrolling, minuteScrolling, secondScrolling) {
        currentOnScrollingChanged(hourScrolling || minuteScrolling || secondScrolling)
    }
    DisposableEffect(Unit) {
        onDispose { currentOnScrollingChanged(false) }
    }

    Row(
        modifier = modifier.height(IntrinsicSize.Min).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (second == null) {
            Box(Modifier.weight(1f)) {
                TextPicker(
                    count = 24,
                    startIndex = selectedTime.first,
                    enabled = enabled,
                    onScrollingChanged = { hourScrolling = it },
                    onScrollFinish = {
                        selectedTime = selectedTime.copy(first = it)
                        emitSelectedTime()
                    },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 31.dp)
                )

                Text(
                    text = "时",
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 20.dp),
                    color = Color(0xFF4F5355),
                    style = TextStyle(
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                    )
                )
            }
            VerticalDivider(
                color = colors.colorDialogDivider,
                thickness = 2.dp,
                modifier = Modifier
                    .padding(vertical = 66.dp)
                    .clip(SmootherShape(1.dp)),
            )
            Box(Modifier.weight(1f)) {
                TextPicker(
                    count = 60,
                    startIndex = selectedTime.second,
                    enabled = enabled,
                    onScrollingChanged = { minuteScrolling = it },
                    onScrollFinish = {
                        selectedTime = selectedTime.copy(second = it)
                        emitSelectedTime()
                    },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 31.dp)
                )
                Text(
                    text = "分",
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 20.dp),
                    color = Color(0xFF4F5355),
                    style = TextStyle(
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                    )
                )
            }
        } else {
            CompactWheelColumn(
                count = 24,
                value = selectedTime.first,
                unit = "时",
                enabled = enabled,
                onWheelScrollingChanged = { hourScrolling = it },
                onWheelScrollFinish = {
                    selectedTime = selectedTime.copy(first = it)
                    emitSelectedTime()
                },
            )
            VerticalDivider(
                color = colors.colorDialogDivider,
                thickness = 2.dp,
                modifier = Modifier
                    .padding(vertical = 66.dp)
                    .clip(SmootherShape(1.dp)),
            )
            CompactWheelColumn(
                count = 60,
                value = selectedTime.second,
                unit = "分",
                enabled = enabled,
                onWheelScrollingChanged = { minuteScrolling = it },
                onWheelScrollFinish = {
                    selectedTime = selectedTime.copy(second = it)
                    emitSelectedTime()
                },
            )
            VerticalDivider(
                color = colors.colorDialogDivider,
                thickness = 2.dp,
                modifier = Modifier
                    .padding(vertical = 66.dp)
                    .clip(SmootherShape(1.dp)),
            )
            CompactWheelColumn(
                count = 60,
                value = selectedTime.third,
                unit = "秒",
                enabled = enabled,
                onWheelScrollingChanged = { secondScrolling = it },
                onWheelScrollFinish = {
                    selectedTime = selectedTime.copy(third = it)
                    emitSelectedTime()
                },
            )
        }
    }
}

@Composable
private fun RowScope.CompactWheelColumn(
    count: Int,
    value: Int,
    unit: String,
    enabled: Boolean,
    onWheelScrollingChanged: (Boolean) -> Unit,
    onWheelScrollFinish: (Int) -> Unit,
) {
    Box(Modifier.weight(1f)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.align(Alignment.Center),
        ) {
            TextPicker(
                count = count,
                startIndex = value,
                pickerWidth = 56.dp,
                fontSize = 40.sp,
                enabled = enabled,
                onScrollingChanged = onWheelScrollingChanged,
                onScrollFinish = onWheelScrollFinish,
                modifier = Modifier.padding(vertical = 31.dp)
            )
            Text(
                text = unit,
                modifier = Modifier.padding(start = 2.dp),
                color = Color(0xFF4F5355),
                style = TextStyle(
                    fontWeight = FontWeight.Normal,
                    fontSize = 14.sp,
                )
            )
        }
    }
}

@Composable
internal fun TextPicker(
    modifier: Modifier = Modifier,
    startIndex: Int = 0,
    count: Int,
    itemHeight: Dp = 77.dp,
    pickerWidth: Dp = 64.dp,
    fontSize: TextUnit = 48.sp,
    visibleItemCount: Int = 3,
    enabled: Boolean = true,
    onScrollingChanged: (Boolean) -> Unit = { },
    onScrollFinish: (snappedIndex: Int) -> Unit
) {
    require(count > 0)
    val targetIndex = startIndex.coerceIn(0, count - 1)
    val centerIndex = Int.MAX_VALUE / 2 - Int.MAX_VALUE / 2 % count
    val state = rememberLazyListState(centerIndex + targetIndex)
    val snappingLayout = remember(state) { SnapLayoutInfoProvider(state) }
    val flingBehavior = rememberSnapFlingBehavior(snappingLayout)
    val centeredIndex by remember(state) {
        derivedStateOf {
            val layout = state.layoutInfo
            val center = layout.centerOffset
            layout.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index
        }
    }
    val currentOnScrollFinish by rememberUpdatedState(onScrollFinish)
    val currentOnScrollingChanged by rememberUpdatedState(onScrollingChanged)

    DisposableEffect(Unit) {
        onDispose { currentOnScrollingChanged(false) }
    }

    LaunchedEffect(state, count, targetIndex) {
        val layout = snapshotFlow { state.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        val snapOffset = layout.centerOffset - layout.visibleItemsInfo.first().size / 2
        if (layout.visibleItemsInfo.none { it.index % count == targetIndex && it.offset == snapOffset }) {
            state.scrollToItem(centerIndex + targetIndex, scrollOffset = -snapOffset)
        }
        snapshotFlow { state.isScrollInProgress to centeredIndex?.rem(count) }
            .distinctUntilChanged()
            .collect { (scrolling, snapped) ->
                if (scrolling) {
                    currentOnScrollingChanged(true)
                } else {
                    // 先同步选中值，再解除滚动中状态，保证保存时草稿与滚轮显示严格一致。
                    if (snapped != null && snapped != targetIndex) {
                        currentOnScrollFinish(snapped)
                    }
                    currentOnScrollingChanged(false)
                }
            }
    }

    LazyColumn(
        modifier = modifier
            .height(itemHeight * visibleItemCount)
            .width(pickerWidth),
        state = state,
        userScrollEnabled = enabled,
        horizontalAlignment = Alignment.CenterHorizontally,
        flingBehavior = flingBehavior,
        contentPadding = PaddingValues(vertical = itemHeight * (visibleItemCount / 2)),
    ) {

        items(Int.MAX_VALUE, key = { it }) { index ->
            TextPickerItem(
                isSelected = centeredIndex == index,
                index = index % count,
                itemHeight = itemHeight,
                fontSize = fontSize,
            )
        }
    }
}

/**
 * 可视区域的中心和列表项的偏移使用相同的像素坐标，包含上下内容边距。
 */
private val LazyListLayoutInfo.centerOffset: Int
    get() = (viewportStartOffset + viewportEndOffset) / 2

@Composable
private fun TextPickerItem(
    isSelected: Boolean,
    index: Int,
    itemHeight: Dp,
    fontSize: TextUnit = 48.sp,
) {
    val colors = colors
    val fontScale by animateFloatAsState(
        targetValue = if (isSelected) 1.0f else 0.8f,
        animationSpec = spring(), label = "Picker fontSize"
    )

    val alpha by animateFloatAsState(
        targetValue = if (isSelected) DefaultAlpha else DisabledFontAlpha,
        animationSpec = spring(), label = "Picker fontAlpha"
    )
    val fontWeight by animateIntAsState(
        targetValue = if (isSelected) FontWeight.Bold.weight else FontWeight.Normal.weight,
        label = "fontWeight"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(itemHeight)
            .graphicsLayer {
                this.alpha = alpha
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "%02d".format(index),
            color = colors.colorText,
            maxLines = 1,
            modifier = Modifier.graphicsLayer {
                this.scaleX = fontScale
                this.scaleY = fontScale

            },
            style = TextStyle(
                textAlign = TextAlign.Center,
                fontFamily = signFontFamily,
                fontWeight = FontWeight(fontWeight),
                fontSize = fontSize
            )
        )
    }
}

@Preview
@Composable
fun PreviewSignLayout() {
    Box(modifier = Modifier.background(Color(0xFFFFFFFF))) {
        DatePicker(modifier = Modifier.width(328.dp)) {

        }
    }

}



