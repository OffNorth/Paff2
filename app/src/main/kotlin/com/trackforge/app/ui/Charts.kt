package com.trackforge.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trackforge.core.analysis.Corner
import com.trackforge.core.analysis.CornerClass
import com.trackforge.core.analysis.ElevationStats
import kotlin.math.*

@Composable
fun ElevationChart(e: ElevationStats, modifier: Modifier = Modifier) {
    val tm = rememberTextMeasurer()
    val style = TextStyle(color = Muted, fontSize = 10.sp)
    Canvas(modifier.fillMaxWidth().height(150.dp).background(PanelHigh, RoundedCornerShape(12.dp))) {
        val padL = 44.dp.toPx(); val padB = 20.dp.toPx(); val padT = 10.dp.toPx(); val padR = 10.dp.toPx()
        val w = size.width - padL - padR; val h = size.height - padB - padT
        val pts = e.profile
        if (pts.size < 2) return@Canvas
        val lo = floor(e.minM / 10) * 10; val hi = max(ceil(e.maxM / 10) * 10, lo + 20)
        val total = pts.last().dist
        fun x(d: Double) = padL + (d / total * w).toFloat()
        fun y(v: Double) = padT + (h - (v - lo) / (hi - lo) * h).toFloat()
        for (i in 0..3) {
            val v = lo + (hi - lo) * i / 3
            drawLine(Color(0x22FFFFFF), Offset(padL, y(v)), Offset(size.width - padR, y(v)))
            drawText(tm, "${v.roundToInt()} m", Offset(2.dp.toPx(), y(v) - 7.dp.toPx()), style)
        }
        for (i in 0..4) {
            val d = total * i / 4
            drawText(tm, "%.1f km".format(d / 1000), Offset(x(d) - 14.dp.toPx(), size.height - padB + 3.dp.toPx()), style)
        }
        val line = Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(x(p.dist), y(p.ele)) else lineTo(x(p.dist), y(p.ele)) } }
        val fill = Path().apply { addPath(line); lineTo(x(total), padT + h); lineTo(x(0.0), padT + h); close() }
        drawPath(fill, Brush.verticalGradient(listOf(Cyan.copy(alpha = 0.45f), Color.Transparent), startY = padT, endY = padT + h))
        drawPath(line, Cyan, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** One corner: sketch of the arc (angle & relative radius) plus numbers. */
@Composable
fun CornerRow(c: Corner, modifier: Modifier = Modifier) {
    val col = when (c.cls) {
        CornerClass.HAIRPIN -> Color(0xFFFF5D5D); CornerClass.TIGHT -> Orange
        CornerClass.MEDIUM -> Color(0xFFFBBF24); CornerClass.FAST -> Cyan
    }
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(52.dp)) {
            // stylised bend: arc of the real angle, radius scaled (log) from the real minimum radius
            val sweep = c.angleDeg.coerceIn(10.0, 330.0).toFloat()
            val r = (size.minDimension * (0.16 + 0.24 * ln(c.minRadius.coerceIn(10.0, 400.0) / 10.0) / ln(40.0))).toFloat()
            drawArc(col, startAngle = if (c.left) 0f else 180f, sweepAngle = if (c.left) -sweep else sweep, useCenter = false,
                topLeft = Offset(size.width / 2 - r, size.height / 2 - r), size = Size(2 * r, 2 * r),
                style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("#${c.index} · ${c.cls.label} ${if (c.left) "gauche ⟲" else "droite ⟳"}", style = MaterialTheme.typography.bodyMedium, color = col)
            Text("Angle ${c.angleDeg.roundToInt()}° · rayon ≈ ${c.minRadius.roundToInt()} m · à ${"%.2f".format(c.startDist / 1000)} km",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Text("≈ ${c.indicativeSpeedKmh.roundToInt()} km/h", style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}
