package me.teble.xposed.autodaily.ui.icon.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import me.teble.xposed.autodaily.ui.icon.Icons

val Icons.Debug: ImageVector
    get() {
        if (_debug != null) return _debug!!
        _debug = ImageVector.Builder(
            name = "Debug",
            defaultWidth = 32.dp,
            defaultHeight = 32.dp,
            viewportWidth = 32f,
            viewportHeight = 32f,
        ).apply {
            group(translationX = 4f, translationY = 4f) {
                path(
                    fill = null,
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(9f, 9f)
                    verticalLineTo(8f)
                    arcToRelative(3f, 3f, 0f, false, true, 6f, 0f)
                    verticalLineTo(9f)

                    moveTo(8f, 9f)
                    horizontalLineTo(16f)
                    arcToRelative(6f, 6f, 0f, false, true, 1f, 3f)
                    verticalLineTo(15f)
                    arcToRelative(5f, 5f, 0f, false, true, -10f, 0f)
                    verticalLineTo(12f)
                    arcToRelative(6f, 6f, 0f, false, true, 1f, -3f)

                    moveTo(3f, 13f)
                    horizontalLineTo(7f)
                    moveTo(17f, 13f)
                    horizontalLineTo(21f)
                    moveTo(12f, 20f)
                    verticalLineTo(14f)
                    moveTo(4f, 19f)
                    lineTo(7.35f, 17f)
                    moveTo(20f, 19f)
                    lineTo(16.65f, 17f)
                    moveTo(4f, 7f)
                    lineTo(7.75f, 9.4f)
                    moveTo(20f, 7f)
                    lineTo(16.25f, 9.4f)
                }
            }
        }.build()
        return _debug!!
    }

private var _debug: ImageVector? = null
