package com.trackforge.core.export

import com.trackforge.core.geo.Geo
import com.trackforge.core.osm.Building
import com.trackforge.core.osm.OsmFeatures
import com.trackforge.core.osm.PointFeature
import kotlin.math.*
import kotlin.random.Random

/**
 * **Fictional** scenery for a road that has none in OSM (or when OSM could not be reached): pit building and grandstand
 * by the start line, street lamps along the road, scattered trees and a few houses — all placed clear of the road.
 * Nothing here describes the real place: ids are negative, kinds start with "fictif_", heights are flagged unknown,
 * and the exporter labels the whole set FICTIF. Deterministic for a given [seed].
 */
object FakeScenery {
    class Result(val features: OsmFeatures, val pits: Boolean, val grandstand: Boolean)

    fun generate(xs: DoubleArray, ys: DoubleArray, closed: Boolean, widthM: Double, loc: Geo.Local, seed: Long): Result {
        val rnd = Random(seed)
        val road = SegIndex(xs, ys)
        val half = widthM / 2
        val n = xs.size
        var nextId = -1L
        // tangent / right normal at sample i
        fun dir(i: Int): Pair<Double, Double> {
            val a = max(0, i - 1); val b = min(n - 1, i + 1)
            val dx = xs[b] - xs[a]; val dy = ys[b] - ys[a]; val l = hypot(dx, dy).takeIf { it > 1e-9 } ?: 1.0
            return dx / l to dy / l
        }
        val cum = DoubleArray(n); for (i in 1 until n) cum[i] = cum[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])

        val buildings = ArrayList<Building>(); val footprints = ArrayList<List<Pair<Double, Double>>>()
        fun rect(cx: Double, cy: Double, tx: Double, ty: Double, len: Double, depth: Double): List<Pair<Double, Double>> {
            val nx = ty; val ny = -tx
            return listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).map { (a, b) -> (cx + tx * len / 2 * a + nx * depth / 2 * b) to (cy + ty * len / 2 * a + ny * depth / 2 * b) }
        }
        fun clear(r: List<Pair<Double, Double>>, minD: Double): Boolean {
            for (k in r.indices) { val p = r[k]; val q = r[(k + 1) % r.size]
                for (s in 0..8) { val t = s / 8.0; if (road.dist(p.first + (q.first - p.first) * t, p.second + (q.second - p.second) * t) < minD) return false } }
            val cx = r.sumOf { it.first } / r.size; val cy = r.sumOf { it.second } / r.size
            if (road.dist(cx, cy) < minD) return false
            return footprints.none { f -> val fx = f.sumOf { it.first } / f.size; val fy = f.sumOf { it.second } / f.size; hypot(fx - cx, fy - cy) < 22 }
        }
        fun addBuilding(r: List<Pair<Double, Double>>, h: Double, kind: String) {
            footprints.add(r); buildings.add(Building(nextId--, r.map { loc.toLatLon(it.first, it.second) }, h, false, kind))
        }
        /** Tries positions along the road starting at index [from] on [side] (+1 right, -1 left). */
        fun placeAlong(from: Int, side: Int, len: Double, depth: Double, gap: Double, h: Double, kind: String): Boolean {
            for (extra in listOf(0.0, 3.0, 6.0, 10.0)) for (shift in listOf(0, 4, -4, 8, -8, 14, -14, 20, -20)) {
                val i = (from + shift).coerceIn(0, n - 1)
                val (tx, ty) = dir(i)
                val off = half + gap + extra + depth / 2
                val cx = xs[i] + ty * off * side; val cy = ys[i] - tx * off * side
                val r = rect(cx, cy, tx, ty, len, depth)
                if (clear(r, half + gap - 0.5)) { addBuilding(r, h, kind); return true }
            }
            return false
        }
        val startIdx = min(n - 1, max(0, (n * 0.02).toInt()))
        val pits = placeAlong(startIdx, 1, 60.0, 12.0, 6.0, 6.0, "fictif_stands")
        val stand = placeAlong(startIdx, -1, 50.0, 10.0, 8.0, 9.0, "fictif_tribune")
        // a few houses
        var tries = 0
        while (buildings.size < 14 && tries++ < 120) {
            val i = rnd.nextInt(n); val (tx, ty) = dir(i); val side = if (rnd.nextBoolean()) 1 else -1
            val off = half + 20 + rnd.nextDouble() * 45
            val cx = xs[i] + ty * off * side; val cy = ys[i] - tx * off * side
            val a = rnd.nextDouble() * 0.6 - 0.3; val ca = cos(a); val sa = sin(a)
            val r = rect(cx, cy, tx * ca - ty * sa, tx * sa + ty * ca, 9.0 + rnd.nextDouble() * 6, 7.0 + rnd.nextDouble() * 4)
            if (clear(r, half + 12)) addBuilding(r, 5.0 + rnd.nextInt(3) * 3.0, "fictif_maison")
        }
        fun inBuilding(x: Double, y: Double, margin: Double) = footprints.any { f ->
            val minX = f.minOf { it.first } - margin; val maxX = f.maxOf { it.first } + margin
            val minY = f.minOf { it.second } - margin; val maxY = f.maxOf { it.second } + margin
            x in minX..maxX && y in minY..maxY
        }
        // street lamps every 45 m on the right
        val lamps = ArrayList<PointFeature>()
        var nextLamp = 0.0
        for (i in 0 until n) {
            if (cum[i] < nextLamp) continue
            val (tx, ty) = dir(i); val off = half + 1.5
            val x = xs[i] + ty * off; val y = ys[i] - tx * off
            if (road.dist(x, y) >= half + 1.0 && !inBuilding(x, y, 1.0)) { lamps.add(PointFeature(nextId--, loc.toLatLon(x, y), 8.0, false)); nextLamp = cum[i] + 45.0 }
        }
        // trees in two bands, 6 to 45 m from the road edge, thinned by a minimum spacing
        val trees = ArrayList<PointFeature>(); val treeGrid = HashMap<Long, MutableList<Pair<Double, Double>>>()
        fun key(x: Double, y: Double) = (floor(x / 6).toLong() shl 32) xor (floor(y / 6).toLong() and 0xffffffffL)
        var s = 0.0
        while (s < cum.last() && trees.size < 2500) {
            val i = cum.indexOfFirst { it >= s }.let { if (it < 0) n - 1 else it }
            val (tx, ty) = dir(i)
            for (side in intArrayOf(1, -1)) {
                if (rnd.nextDouble() < 0.35) continue
                val off = half + 6 + rnd.nextDouble().pow(1.6) * 39
                val x = xs[i] + ty * off * side + tx * (rnd.nextDouble() - 0.5) * 6
                val y = ys[i] - tx * off * side + ty * (rnd.nextDouble() - 0.5) * 6
                if (road.dist(x, y) < half + 5 || inBuilding(x, y, 4.0)) continue
                val gx = floor(x / 6).toLong(); val gy = floor(y / 6).toLong()
                var close = false
                for (dx in -1L..1L) for (dy in -1L..1L) treeGrid[((gx + dx) shl 32) xor ((gy + dy) and 0xffffffffL)]?.forEach { if (hypot(it.first - x, it.second - y) < 4.5) close = true }
                if (close) continue
                treeGrid.getOrPut(key(x, y)) { ArrayList() }.add(x to y)
                trees.add(PointFeature(nextId--, loc.toLatLon(x, y), 6.0 + rnd.nextDouble() * 8, false))
            }
            s += 7.0
        }
        return Result(OsmFeatures(buildings, emptyList(), trees, lamps), pits, stand)
    }

    /**
     * Trees inside REAL OSM woods (mapped forest polygons), on a jittered ~9 m grid: the wood is real, the individual
     * positions are generated (OSM rarely maps single trees in forests). Kept clear of the road and of buildings. Ids negative.
     */
    fun fillWoods(
        woods: List<com.trackforge.core.osm.Area>, loc: Geo.Local, road: SegIndex, halfWidth: Double, seed: Long,
        buildings: List<Building>, spacingM: Double = 9.0, cap: Int = 6000,
    ): List<PointFeature> {
        val rnd = Random(seed xor 0x5eed); val out = ArrayList<PointFeature>(); var id = -1_000_000L
        for (w in woods) {
            val ring = w.ring.map { loc.x(it) to loc.y(it) }
            if (ring.size < 3) continue
            val minX = ring.minOf { it.first }; val maxX = ring.maxOf { it.first }; val minY = ring.minOf { it.second }; val maxY = ring.maxOf { it.second }
            var y = minY + spacingM / 2
            while (y < maxY) {
                var x = minX + spacingM / 2
                while (x < maxX) {
                    if (out.size >= cap) return out
                    val px = x + (rnd.nextDouble() - 0.5) * spacingM * 0.7; val py = y + (rnd.nextDouble() - 0.5) * spacingM * 0.7
                    if (com.trackforge.core.osm.Poly.contains(ring, px, py) && road.dist(px, py) >= halfWidth + 4 && buildings.none { inside(it, loc, px, py, 3.0) })
                        out.add(PointFeature(id--, loc.toLatLon(px, py), 10.0 + rnd.nextDouble() * 8, false))
                    x += spacingM
                }
                y += spacingM
            }
        }
        return out
    }

    /** Point within [margin] m of a building's bounding box. */
    fun inside(b: Building, loc: Geo.Local, x: Double, y: Double, margin: Double): Boolean {
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (p in b.footprint) { val px = loc.x(p); val py = loc.y(p); minX = min(minX, px); maxX = max(maxX, px); minY = min(minY, py); maxY = max(maxY, py) }
        return x in (minX - margin)..(maxX + margin) && y in (minY - margin)..(maxY + margin)
    }

    /** Distance from a point to the polyline, via a 40 m bucket grid of segments. */
    class SegIndex(private val xs: DoubleArray, private val ys: DoubleArray) {
        private val cell = 40.0
        private val grid = HashMap<Long, MutableList<Int>>()
        private fun key(i: Long, j: Long) = (i shl 32) xor (j and 0xffffffffL)
        init {
            for (k in 0 until xs.size - 1) {
                val i0 = floor(min(xs[k], xs[k + 1]) / cell).toLong(); val i1 = floor(max(xs[k], xs[k + 1]) / cell).toLong()
                val j0 = floor(min(ys[k], ys[k + 1]) / cell).toLong(); val j1 = floor(max(ys[k], ys[k + 1]) / cell).toLong()
                for (i in i0..i1) for (j in j0..j1) grid.getOrPut(key(i, j)) { ArrayList() }.add(k)
            }
        }
        /** Exact up to ~80 m; farther points report at least that. */
        fun dist(x: Double, y: Double): Double {
            val ci = floor(x / cell).toLong(); val cj = floor(y / cell).toLong()
            var best = Double.POSITIVE_INFINITY
            for (i in ci - 2..ci + 2) for (j in cj - 2..cj + 2) grid[key(i, j)]?.forEach { k ->
                val ax = xs[k]; val ay = ys[k]; val dx = xs[k + 1] - ax; val dy = ys[k + 1] - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 < 1e-12) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
                best = min(best, hypot(x - ax - dx * t, y - ay - dy * t))
            }
            return min(best, 2 * cell)
        }
    }
}
