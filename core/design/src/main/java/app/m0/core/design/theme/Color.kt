package app.m0.core.design.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Surface tokens
val M0Base = Color(0xFF0B0B0C)
val M0Surface = Color(0xFF141416)
val M0SurfaceHi = Color(0xFF1C1C1F)
val M0Border = Color(0xFF232326)
val M0BorderHi = Color(0xFF33333A)

// Text tokens
val M0TextPrimary = Color(0xFFFAFAFA)
val M0TextSecondary = Color(0xFFA1A1A6)
val M0TextTertiary = Color(0xFF6B6B70)

// Accent tokens
val M0Accent = Color(0xFFFFFFFF)
val M0OnAccent = Color(0xFF0B0B0C)

// Semantic tokens
val M0Confirmed = Color(0xFF3ECF8E)
val M0Uncertain = Color(0xFFE8B44A)
val M0Destructive = Color(0xFFE5484D)

@Immutable
data class M0Colors(
    val base: Color = M0Base,
    val surface: Color = M0Surface,
    val surfaceHi: Color = M0SurfaceHi,
    val border: Color = M0Border,
    val borderHi: Color = M0BorderHi,
    val textPrimary: Color = M0TextPrimary,
    val textSecondary: Color = M0TextSecondary,
    val textTertiary: Color = M0TextTertiary,
    val accent: Color = M0Accent,
    val onAccent: Color = M0OnAccent,
    val confirmed: Color = M0Confirmed,
    val uncertain: Color = M0Uncertain,
    val destructive: Color = M0Destructive
)

val LocalM0Colors = staticCompositionLocalOf { M0Colors() }
