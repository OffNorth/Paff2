package com.trackforge.core.analysis

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import kotlin.math.*

/**
 * Indicative lap-time model (NOT a driving simulation): speed limited by corner grip v = √(µ·g·R),
 * capped by [vMax], then forward/backward passes with fixed acceleration and braking.
 * Ignores gradient, surface, traffic, driver and car. Useful to compare tracks and sectors, not to predict a time.
 */
class LapEstimate(val lapTimeS: Double, val sectors: List<Sector>, val avgSpeedKmh: Double, val topSpeedKmh: Double, val minSpeedKmh: Double) {
    class Sector(val index: Int, val startM: Double, val endM: Double, val timeS: Double, val avgKmh: Double, val minKmh: Double)
}

object LapEstimator {
    fun estimate(
        points: List<LatLon>, closed: Boolean, sectorCount: Int = 3,
        vMaxKmh: Double = 160.0, accel: Double = 4.5, brake: Double = 8.0, friction: Double = 0.8,
    ): LapEstimate? {
        val pts = if (closed && points.size > 1) points + points.first() else points
        if (pts.size < 3) return null
        val ds = 5.0
        val rs = Geo.resample(pts, ds)
        if (rs.size < 8) return null
        val n = rs.size
        val loc = Geo.Local(rs[0])
        val x = DoubleArray(n) { loc.x(rs[it]) }; val y = DoubleArray(n) { loc.y(rs[it]) }
        val win = 3   // ±15 m
        val vmax = vMaxKmh / 3.6
        val v = DoubleArray(n) { i ->
            val a = if (closed) Math.floorMod(i - win, n) else (i - win).coerceAtLeast(0)
            val c = if (closed) (i + win) % n else (i + win).coerceAtMost(n - 1)
            val r = circumradius(x[a], y[a], x[i], y[i], x[c], y[c])
            min(vmax, sqrt(friction * 9.81 * r))
        }
        val passes = if (closed) 2 else 1
        // closed tracks: sweep two laps' worth so the wrap-around constraint converges
        for (k in 1 until n * passes) { val i = k % n; val p = (k - 1) % n; v[i] = min(v[i], sqrt(v[p] * v[p] + 2 * accel * ds)) }
        for (k in n * passes - 2 downTo 0) { val i = k % n; val q = (k + 1) % n; v[i] = min(v[i], sqrt(v[q] * v[q] + 2 * brake * ds)) }
        val t = DoubleArray(n) { ds / max(v[it], 1.0) }
        val total = t.sum()
        val sc = sectorCount.coerceIn(1, 10)
        val sectors = (0 until sc).map { s ->
            val a = n * s / sc; val b = n * (s + 1) / sc
            val time = (a until b).sumOf { t[it] }
            val len = (b - a) * ds
            LapEstimate.Sector(s + 1, a * ds, b * ds, time, len / time * 3.6, (a until b).minOf { v[it] } * 3.6)
        }
        return LapEstimate(total, sectors, n * ds / total * 3.6, v.max() * 3.6, v.min() * 3.6)
    }

    private fun circumradius(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
        val ab = hypot(bx - ax, by - ay); val bc = hypot(cx - bx, cy - by); val ca = hypot(ax - cx, ay - cy)
        val area2 = abs((bx - ax) * (cy - ay) - (by - ay) * (cx - ax))
        return if (area2 < 1e-6) 1e6 else (ab * bc * ca) / (2 * area2)
    }
}
