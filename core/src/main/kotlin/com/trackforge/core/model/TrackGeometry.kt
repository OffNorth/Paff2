package com.trackforge.core.model

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import kotlin.math.hypot

data class Marker(val kind: String, val label: String, val dist: Double, val pos: LatLon)

object TrackGeometry {
    /** Polyline offset by [offset] metres to the left (positive) or right (negative) of travel direction. */
    fun offset(points: List<LatLon>, closed: Boolean, offset: Double): List<LatLon> {
        if (points.size < 2) return points
        val loc = Geo.Local(points[0])
        val xs = DoubleArray(points.size) { loc.x(points[it]) }
        val ys = DoubleArray(points.size) { loc.y(points[it]) }
        val n = points.size
        val out = ArrayList<LatLon>(n)
        for (i in 0 until n) {
            val a = if (i > 0) i - 1 else if (closed) n - 1 else 0
            val b = if (i < n - 1) i + 1 else if (closed) 0 else n - 1
            var tx = xs[b] - xs[a]; var ty = ys[b] - ys[a]
            val l = hypot(tx, ty)
            if (l < 1e-9) { out.add(points[i]); continue }
            tx /= l; ty /= l
            // left normal = (-ty, tx)
            out.add(loc.toLatLon(xs[i] - ty * offset, ys[i] + tx * offset))
        }
        return out
    }

    /** Closed ring (lon/lat order not applied) of the surface of half-width [halfWidth]. */
    fun ribbon(points: List<LatLon>, closed: Boolean, halfWidth: Double): List<LatLon> {
        val left = offset(points, closed, halfWidth)
        val right = offset(points, closed, -halfWidth).asReversed()
        return left + right + left.first()
    }

    fun markers(c: Circuit): List<Marker> {
        val pts = c.pathForExport()
        if (pts.size < 2) return emptyList()
        val cum = Geo.cumulative(pts)
        val total = cum.last()
        fun at(d: Double): LatLon {
            val dd = if (c.closed) ((d % total) + total) % total else d.coerceIn(0.0, total)
            return Geo.pointAt(pts, cum, dd)
        }
        val sf = c.config.startFinishDist
        val res = ArrayList<Marker>()
        res.add(Marker("start_finish", "Départ / Arrivée", sf, at(sf)))
        c.config.timingPoints.forEachIndexed { i, t -> res.add(Marker("timing", "Chrono ${i + 1}", sf + t, at(sf + t))) }
        return res
    }

    /** Pit lane centre-line (offset to the pit side), or null. */
    fun pitLane(c: Circuit): List<LatLon>? {
        val pit = c.config.pit ?: return null
        val pts = c.pathForExport()
        if (pts.size < 2) return null
        val cum = Geo.cumulative(pts)
        val total = cum.last()
        val side = (c.config.trackWidth / 2 + c.config.shoulderWidth + pit.laneWidth / 2 + 1.0) * if (pit.rightSide) -1 else 1
        val seg = ArrayList<LatLon>()
        var d = pit.startDist
        val end = if (pit.endDist < pit.startDist) pit.endDist + total else pit.endDist
        while (d <= end) { seg.add(Geo.pointAt(pts, cum, if (c.closed) d % total else d.coerceAtMost(total))); d += 10.0 }
        if (seg.size < 2) return null
        return offset(seg, false, side)
    }

    fun barrierLines(c: Circuit): Pair<List<LatLon>, List<LatLon>>? {
        if (c.config.barriers == BarrierType.NONE) return null
        val pts = c.orderedPoints()
        if (pts.size < 3) return null
        val d = c.config.trackWidth / 2 + c.config.shoulderWidth + c.config.runoffWidth
        return offset(pts, c.closed, d) to offset(pts, c.closed, -d)
    }
}
