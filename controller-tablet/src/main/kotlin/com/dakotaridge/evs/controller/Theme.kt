package com.dakotaridge.evs.controller

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Colours that carry meaning on the dashboard; the same everywhere a status appears. */
object EvsColors {
    val background = Color(0xFF0B1120)
    val tile = Color(0xFF151E2E)
    val screenDark = Color(0xFF060A12)
    val playing = Color(0xFF4ADE80)
    val standby = Color(0xFF7DD3FC)
    val casting = Color(0xFFFBBF24)
    val off = Color(0xFF94A3B8)
    val offline = Color(0xFFF87171)
    val muted = Color(0xFF94A3B8)
    val primary = Color(0xFF38BDF8)
}

private val scheme = darkColorScheme(
    primary = EvsColors.primary,
    onPrimary = Color(0xFF04263A),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF94A3B8),
    secondaryContainer = Color(0xFF1E293B),
    onSecondaryContainer = Color(0xFFE2E8F0),
    background = EvsColors.background,
    onBackground = Color(0xFFE2E8F0),
    surface = EvsColors.background,
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainer = EvsColors.tile,
    surfaceContainerHigh = Color(0xFF1B2638),
    surfaceContainerHighest = Color(0xFF223047),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF253247),
    error = EvsColors.offline,
)

private val base = Typography()
private val type = base.copy(
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 17.sp),
    labelLarge = base.labelLarge.copy(fontSize = 15.sp),
)

@Composable
fun EvsTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, typography = type, content = content)
