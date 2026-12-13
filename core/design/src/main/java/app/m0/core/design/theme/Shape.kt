package app.m0.core.design.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class M0Shapes(
    val card: Shape = RoundedCornerShape(16.dp),
    val sheet: Shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    val chip: Shape = RoundedCornerShape(12.dp),
    val smallButton: Shape = RoundedCornerShape(12.dp),
    val inputBar: Shape = RoundedCornerShape(28.dp),
    val primaryButton: Shape = RoundedCornerShape(28.dp),
    val thumbnail: Shape = RoundedCornerShape(8.dp),
    val dot: Shape = CircleShape
)

@Immutable
data class M0Spacing(
    val xxs: Dp = 4.dp,
    val xs: Dp = 8.dp,
    val s: Dp = 12.dp,
    val m: Dp = 16.dp,
    val screenPadding: Dp = 20.dp,
    val l: Dp = 24.dp,
    val xl: Dp = 32.dp,
    val minTouchTarget: Dp = 48.dp
)

val LocalM0Shapes = staticCompositionLocalOf { M0Shapes() }
val LocalM0Spacing = staticCompositionLocalOf { M0Spacing() }
