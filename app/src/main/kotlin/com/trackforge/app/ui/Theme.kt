package com.trackforge.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Orange = Color(0xFFFF7A1A)
val Cyan = Color(0xFF22D3EE)
val LocalDarkTheme = staticCompositionLocalOf { true }
val Anthracite: Color @Composable @ReadOnlyComposable get() = if (LocalDarkTheme.current) Color(0xFF0E1013) else Color(0xFFF4F6F9)
val Panel: Color @Composable @ReadOnlyComposable get() = if (LocalDarkTheme.current) Color(0xFF171B20) else Color(0xFFFFFFFF)
val PanelHigh: Color @Composable @ReadOnlyComposable get() = if (LocalDarkTheme.current) Color(0xFF1F252C) else Color(0xFFE6EAF0)
val Muted: Color @Composable @ReadOnlyComposable get() = if (LocalDarkTheme.current) Color(0xFF8B96A5) else Color(0xFF5B6675)

private val lightScheme = lightColorScheme(
    primary = Color(0xFFE8600A), onPrimary = Color.White,
    secondary = Color(0xFF0E7C90), onSecondary = Color.White,
    background = Color(0xFFF4F6F9), onBackground = Color(0xFF14181D),
    surface = Color.White, onSurface = Color(0xFF14181D),
    surfaceVariant = Color(0xFFE6EAF0), onSurfaceVariant = Color(0xFF5B6675),
    error = Color(0xFFC62828),
)

private val scheme = darkColorScheme(
    primary = Orange, onPrimary = Color(0xFF1A0E02),
    secondary = Cyan, onSecondary = Color(0xFF00232A),
    background = Color(0xFF0E1013), onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF171B20), onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF1F252C), onSurfaceVariant = Color(0xFF8B96A5),
    error = Color(0xFFFF6B6B),
)

/** [mode] : 0 = suivre le système, 1 = sombre, 2 = clair. */
@Composable
fun TrackForgeTheme(mode: Int = 1, content: @Composable () -> Unit) {
    val dark = when (mode) { 2 -> false; 0 -> androidx.compose.foundation.isSystemInDarkTheme(); else -> true }
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialTheme(colorScheme = if (dark) scheme else lightScheme, typography = Typography().let {
            it.copy(titleLarge = it.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        }, content = content)
    }
}

/** Bottom sheet-like panel drawn over the map. */
@Composable
fun SheetPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier.widthIn(max = 640.dp).fillMaxWidth(), color = Panel.copy(alpha = 0.97f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), tonalElevation = 6.dp, shadowElevation = 12.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), content = content)
    }
}

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, accent: Color = Color.Unspecified) {
    Column(modifier.padding(vertical = 4.dp)) {
        Text(value, style = MaterialTheme.typography.titleMedium, color = if (accent == Color.Unspecified) MaterialTheme.colorScheme.onSurface else accent)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}

fun km(m: Double) = "%.2f km".format(m / 1000.0)
fun meters(m: Double) = if (m >= 1000) km(m) else "${m.toInt()} m"
