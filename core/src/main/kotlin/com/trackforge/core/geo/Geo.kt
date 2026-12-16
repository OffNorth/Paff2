package com.trackforge.core.geo

import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable
data class LatLon(val lat: Double, val lon: Double)

/** Projection of a point on a segment. [t] in 0..1 along the segment. */
data class SegmentHit(val distance: Double, val t: Double, val point: LatLon)

object Geo {
    const val EARTH_RADIUS = 6371008.8

    fun rad(d: Double) = d * PI / 180.0
    fun deg(r: Double) = r * 180.0 / PI

    fun distance(a: LatLon, b: LatLon): Double {
        val dLat = rad(b.lat - a.lat)
        val dLon = rad(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(h)))
    }

    /** Initial bearing in degrees [0, 360). */
    fun bearing(a: LatLon, b: LatLon): Double {
        val dLon = rad(b.lon - a.lon)
        val y = sin(dLon) * cos(rad(b.lat))
        val x = cos(rad(a.lat)) * sin(rad(b.lat)) - sin(rad(a.lat)) * cos(rad(b.lat)) * cos(dLon)
        return (deg(atan2(y, x)) + 360.0) % 360.0
    }

    /** Signed difference b - a normalized to (-180, 180]. */
    fun angleDiff(a: Double, b: Double): Double {
        var d = (b - a) % 360.0
        if (d > 180) d -= 360
        if (d <= -180) d += 360
        return d
    }

    fun destination(a: LatLon, bearingDeg: Double, meters: Double): LatLon {
        val br = rad(bearingDeg)
        val d = meters / EARTH_RADIUS
        val lat1 = rad(a.lat)
        val lon1 = rad(a.lon)
        val lat2 = asin(sin(lat1) * cos(d) + cos(lat1) * sin(d) * cos(br))
        val lon2 = lon1 + atan2(sin(br) * sin(d) * cos(lat1), cos(d) - sin(lat1) * sin(lat2))
        return LatLon(deg(lat2), ((deg(lon2) + 540.0) % 360.0) - 180.0)
    }

    fun length(pts: List<LatLon>): Double {
        var s = 0.0
        for (i in 1 until pts.size) s += distance(pts[i - 1], pts[i])
        return s
    }

    /** Local equirectangular projection (meters): x east, y north. */
    class Local(val origin: LatLon) {
        private val kx = cos(rad(origin.lat)) * rad(1.0) * EARTH_RADIUS
        private val ky = rad(1.0) * EARTH_RADIUS
        fun x(p: LatLon) = (p.lon - origin.lon) * kx
        fun y(p: LatLon) = (p.lat - origin.lat) * ky
        fun toLatLon(x: Double, y: Double) = LatLon(origin.lat + y / ky, origin.lon + x / kx)
    }

    fun pointToSegment(p: LatLon, a: LatLon, b: LatLon): SegmentHit {
        val loc = Local(p)
        val ax = loc.x(a); val ay = loc.y(a)
        val bx = loc.x(b); val by = loc.y(b)
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 < 1e-9) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val tc = t.coerceIn(0.0, 1.0)
        val px = ax + tc * dx; val py = ay + tc * dy
        return SegmentHit(sqrt(px * px + py * py), tc, loc.toLatLon(px, py))
    }

    fun interpolate(a: LatLon, b: LatLon, t: Double) =
        LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)

    /** Points at constant spacing along the polyline (first point kept, last point kept). */
    fun resample(pts: List<LatLon>, step: Double): List<LatLon> {
        if (pts.size < 2) return pts
        val out = ArrayList<LatLon>()
        out.add(pts[0])
        var carry = 0.0
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val seg = distance(a, b)
            if (seg < 1e-9) continue
            var pos = step - carry
            while (pos <= seg) {
                out.add(interpolate(a, b, pos / seg))
                pos += step
            }
            carry = seg - (pos - step)
        }
        val last = pts.last()
        if (distance(out.last(), last) > step * 0.25) out.add(last)
        return out
    }

    /** Cumulative distances along polyline (first = 0). */
    fun cumulative(pts: List<LatLon>): DoubleArray {
        val c = DoubleArray(pts.size)
        for (i in 1 until pts.size) c[i] = c[i - 1] + distance(pts[i - 1], pts[i])
        return c
    }

    /** Point at distance [d] along the polyline. */
    fun pointAt(pts: List<LatLon>, cum: DoubleArray, d: Double): LatLon {
        if (pts.isEmpty()) error("empty")
        if (d <= 0) return pts.first()
        if (d >= cum.last()) return pts.last()
        var lo = 0; var hi = cum.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (cum[m] <= d) lo = m else hi = m }
        val seg = cum[hi] - cum[lo]
        return if (seg < 1e-9) pts[lo] else interpolate(pts[lo], pts[hi], (d - cum[lo]) / seg)
    }

    /** Heading (deg) of the polyline at distance [d]. */
    fun headingAt(pts: List<LatLon>, cum: DoubleArray, d: Double): Double {
        var lo = 0; var hi = cum.size - 1
        if (d <= 0) { lo = 0; hi = 1 }
        else if (d >= cum.last()) { lo = cum.size - 2; hi = cum.size - 1 }
        else {
            while (hi - lo > 1) { val m = (lo + hi) / 2; if (cum[m] <= d) lo = m else hi = m }
        }
        return bearing(pts[lo], pts[hi])
    }

    /**
     * Douglas-Peucker simplification returning the indices of the kept vertices (first and last always kept).
     * Used to turn dense OSM geometry into a manageable set of editable control points.
     */
    fun simplifyIndices(pts: List<LatLon>, toleranceM: Double): List<Int> {
        if (pts.size <= 2) return pts.indices.toList()
        val keep = BooleanArray(pts.size); keep[0] = true; keep[pts.size - 1] = true
        val stack = ArrayDeque<IntArray>(); stack.addLast(intArrayOf(0, pts.size - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = 0.0; var idx = -1
            for (i in a + 1 until b) {
                val d = pointToSegment(pts[i], pts[a], pts[b]).distance
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > toleranceM) { keep[idx] = true; stack.addLast(intArrayOf(a, idx)); stack.addLast(intArrayOf(idx, b)) }
        }
        return pts.indices.filter { keep[it] }
    }

    /** Distance along a polyline of the closest point to [p] and the lateral distance. */
    fun project(pts: List<LatLon>, cum: DoubleArray, p: LatLon): Pair<Double, Double> {
        var best = Double.MAX_VALUE; var bestD = 0.0
        for (i in 1 until pts.size) {
            val h = pointToSegment(p, pts[i - 1], pts[i])
            if (h.distance < best) { best = h.distance; bestD = cum[i - 1] + h.t * (cum[i] - cum[i - 1]) }
        }
        return bestD to best
    }
}

data class BBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    val center get() = LatLon((south + north) / 2, (west + east) / 2)
    val widthMeters get() = Geo.distance(LatLon(center.lat, west), LatLon(center.lat, east))
    val heightMeters get() = Geo.distance(LatLon(south, west), LatLon(north, west))
    val areaKm2 get() = widthMeters * heightMeters / 1e6
    fun contains(p: LatLon) = p.lat in south..north && p.lon in west..east

    companion object {
        fun around(c: LatLon, radiusM: Double): BBox {
            val n = Geo.destination(c, 0.0, radiusM); val s = Geo.destination(c, 180.0, radiusM)
            val e = Geo.destination(c, 90.0, radiusM); val w = Geo.destination(c, 270.0, radiusM)
            return BBox(s.lat, w.lon, n.lat, e.lon)
        }
        fun of(pts: List<LatLon>) = BBox(
            pts.minOf { it.lat }, pts.minOf { it.lon }, pts.maxOf { it.lat }, pts.maxOf { it.lon })
    }
}
