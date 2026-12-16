package com.trackforge.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Orange = Color(0xFFFF7A1A)
val Cyan = Color(0xFF22D3EE)
val Anthracite = Color(0xFF0E1013)
val Panel = Color(0xFF171B20)
val PanelHigh = Color(0xFF1F252C)
val Muted = Color(0xFF8B96A5)

private val scheme = darkColorScheme(
    primary = Orange, onPrimary = Color(0xFF1A0E02),
    secondary = Cyan, onSecondary = Color(0xFF00232A),
    background = Anthracite, onBackground = Color(0xFFE6EAF0),
    surface = Panel, onSurface = Color(0xFFE6EAF0),
    surfaceVariant = PanelHigh, onSurfaceVariant = Muted,
    error = Color(0xFFFF6B6B),
)

@Composable
fun TrackForgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = Typography().let {
        it.copy(titleLarge = it.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
            titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold))
    }, content = content)
}

/** Bottom sheet-like panel drawn over the map. */
@Composable
fun SheetPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier.fillMaxWidth(), color = Panel.copy(alpha = 0.97f),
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
