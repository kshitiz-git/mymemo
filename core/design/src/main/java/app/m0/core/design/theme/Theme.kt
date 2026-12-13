package app.m0.core.design.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

private val M0DarkColorScheme = darkColorScheme(
    primary = M0Accent,
    onPrimary = M0OnAccent,
    background = M0Base,
    onBackground = M0TextPrimary,
    surface = M0Surface,
    onSurface = M0TextPrimary,
    surfaceVariant = M0SurfaceHi,
    onSurfaceVariant = M0TextSecondary,
    outline = M0Border,
    outlineVariant = M0BorderHi,
    error = M0Destructive,
    onError = M0TextPrimary
)

@Composable
fun M0Theme(
    content: @Composable () -> Unit
) {
    val colors = M0Colors()
    val typography = M0Typography()
    val shapes = M0Shapes()
    val spacing = M0Spacing()

    CompositionLocalProvider(
        LocalM0Colors provides colors,
        LocalM0Typography provides typography,
        LocalM0Shapes provides shapes,
        LocalM0Spacing provides spacing
    ) {
        MaterialTheme(
            colorScheme = M0DarkColorScheme,
            content = content
        )
    }
}

object M0ThemeTokens {
    val colors: M0Colors
        @Composable
        @ReadOnlyComposable
        get() = LocalM0Colors.current

    val typography: M0Typography
        @Composable
        @ReadOnlyComposable
        get() = LocalM0Typography.current

    val shapes: M0Shapes
        @Composable
        @ReadOnlyComposable
        get() = LocalM0Shapes.current

    val spacing: M0Spacing
        @Composable
        @ReadOnlyComposable
        get() = LocalM0Spacing.current
}
