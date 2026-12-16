package com.trackforge.core.terrain

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.osm.Poly
import kotlin.math.*

/** Regular grid of heights in a local metric frame (x east, y north, origin = centre). */
class TerrainMesh(
    val n: Int, val sizeX: Double, val sizeY: Double,
    val heights: FloatArray, val minH: Float, val maxH: Float, val origin: LatLon,
) {
    fun x(i: Int) = -sizeX / 2 + sizeX * i / (n - 1)
    fun y(j: Int) = -sizeY / 2 + sizeY * j / (n - 1)
    fun h(i: Int, j: Int) = heights[j * n + i]

    /** Bilinear height at local (x, y) metres (clamped to the mesh). */
    fun heightAt(x: Double, y: Double): Double {
        val fx = ((x + sizeX / 2) / sizeX * (n - 1)).coerceIn(0.0, n - 1.0 - 1e-9)
        val fy = ((y + sizeY / 2) / sizeY * (n - 1)).coerceIn(0.0, n - 1.0 - 1e-9)
        val i = fx.toInt(); val j = fy.toInt(); val tx = fx - i; val ty = fy - j
        return (h(i, j) * (1 - tx) + h(i + 1, j) * tx) * (1 - ty) + (h(i, j + 1) * (1 - tx) + h(i + 1, j + 1) * tx) * ty
    }

    companion object {
        /** Samples [field] over [area] on an n×n grid. Cells outside the field take the nearest known value. */
        fun build(field: HeightField, area: BBox, n: Int = 72): TerrainMesh {
            val loc = Geo.Local(area.center)
            val sx = area.widthMeters; val sy = area.heightMeters
            val hs = FloatArray(n * n)
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for (j in 0 until n) for (i in 0 until n) {
                val ll = loc.toLatLon(-sx / 2 + sx * i / (n - 1), -sy / 2 + sy * j / (n - 1))
                val v = (field.sample(ll.lat, ll.lon) ?: field.sample(area.center.lat, area.center.lon) ?: 0.0).toFloat()
                hs[j * n + i] = v; lo = min(lo, v); hi = max(hi, v)
            }
            return TerrainMesh(n, sx, sy, hs, lo, hi, area.center)
        }
    }
}

/** [targetX]/[targetY] = local metres of the look-at point (null: mesh centre); [targetHeightM] = metres above ground at the target (fly-through). */
class Camera3D(var azimuthDeg: Double = 30.0, var pitchDeg: Double = 50.0, var distance: Double = 6000.0, var fovDeg: Double = 50.0,
               val targetX: Double? = null, val targetY: Double? = null, val targetHeightM: Double = 0.0) {
    /** Eye position and orthonormal basis looking at [target]. */
    class Basis(val ex: Double, val ey: Double, val ez: Double, val rx: Double, val ry: Double, val rz: Double,
                val ux: Double, val uy: Double, val uz: Double, val fx: Double, val fy: Double, val fz: Double)

    fun basis(tx: Double, ty: Double, tz: Double): Basis {
        val az = Math.toRadians(azimuthDeg); val p = Math.toRadians(pitchDeg.coerceIn(5.0, 89.0))
        val ex = tx + distance * cos(p) * sin(az); val ey = ty - distance * cos(p) * cos(az); val ez = tz + distance * sin(p)
        var fx = tx - ex; var fy = ty - ey; var fz = tz - ez
        val fl = sqrt(fx * fx + fy * fy + fz * fz); fx /= fl; fy /= fl; fz /= fl
        // right = forward × up(0,0,1)
        var rx = fy; var ry = -fx; var rz = 0.0
        val rl = sqrt(rx * rx + ry * ry); rx /= rl; ry /= rl
        // camera up = right × forward
        val ux = ry * fz - rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy - ry * fx
        return Basis(ex, ey, ez, rx, ry, rz, ux, uy, uz, fx, fy, fz)
    }
}

/** Optional texture: [uv] maps local metres to bitmap pixels; the two solid-colour pixels are used for the track ribbon / start line. */
class TextureMap(
    val widthPx: Int, val heightPx: Int,
    val uv: (x: Double, y: Double) -> Pair<Float, Float>,
    val trackPx: Pair<Float, Float>, val startPx: Pair<Float, Float>,
    /** A neutral light-grey pixel used for building volumes (shading comes from the vertex colours). */
    val buildingPx: Pair<Float, Float> = trackPx,
)

/** Building prism in the local metric frame. */
class LocalBuilding(val ring: List<Pair<Double, Double>>, val heightM: Double, val heightKnown: Boolean)
class LocalArea(val ring: List<Pair<Double, Double>>, val kind: com.trackforge.core.osm.AreaKind)
class LocalPoint(val x: Double, val y: Double, val heightM: Double, val heightKnown: Boolean)
class LocalScene(val buildings: List<LocalBuilding>, val areas: List<LocalArea>, val trees: List<LocalPoint>, val lamps: List<LocalPoint>)

object FeatureLocalizer {
    fun localizeAll(f: com.trackforge.core.osm.OsmFeatures, mesh: TerrainMesh, maxBuildings: Int = 4000, maxTrees: Int = 3000, maxLamps: Int = 1500): LocalScene {
        val (b, a) = localize(f, mesh, maxBuildings)
        val loc = com.trackforge.core.geo.Geo.Local(mesh.origin)
        fun pts(l: List<com.trackforge.core.osm.PointFeature>, max: Int) = l.map { LocalPoint(loc.x(it.pos), loc.y(it.pos), it.heightM, it.heightKnown) }
            .filter { abs(it.x) <= mesh.sizeX / 2 && abs(it.y) <= mesh.sizeY / 2 }.sortedBy { it.x * it.x + it.y * it.y }.take(max)
        return LocalScene(b, a, pts(f.trees, maxTrees), pts(f.lamps, maxLamps))
    }

    /** Converts OSM features to the mesh frame, drops what lies outside the mesh and keeps the [maxBuildings] closest to the centre. */
    fun localize(f: com.trackforge.core.osm.OsmFeatures, mesh: TerrainMesh, maxBuildings: Int = 4000): Pair<List<LocalBuilding>, List<LocalArea>> {
        val loc = com.trackforge.core.geo.Geo.Local(mesh.origin)
        fun inside(x: Double, y: Double) = abs(x) <= mesh.sizeX / 2 && abs(y) <= mesh.sizeY / 2
        val b = f.buildings.mapNotNull { bd ->
            val r = bd.footprint.map { loc.x(it) to loc.y(it) }
            val cx = r.map { it.first }.average(); val cy = r.map { it.second }.average()
            if (!inside(cx, cy) || Poly.absArea(r) < 4.0) null else Triple(LocalBuilding(r, bd.heightM, bd.heightKnown), cx, cy)
        }.sortedBy { (_, x, y) -> x * x + y * y }.take(maxBuildings).map { it.first }
        val a = f.areas.mapNotNull { ar ->
            val r = ar.ring.map { loc.x(it) to loc.y(it) }
            if (r.none { inside(it.first, it.second) } && r.map { it.first }.let { xs -> xs.min() > mesh.sizeX / 2 || xs.max() < -mesh.sizeX / 2 }) null else LocalArea(r, ar.kind)
        }
        return b to a
    }
}

/** Triangles for `Canvas.drawVertices` (flat colours, or texture coordinates when textured), already in painter order. */
class Scene(val verts: FloatArray, val colors: IntArray, val texs: FloatArray?, val vertexCount: Int)

/**
 * Terrain + track renderer producing GPU-friendly triangle lists.
 * No sorting: grid cells are emitted back-to-front by walking each axis towards the camera cell (exact painter's order
 * for a height field); track ribbon segments are emitted right after the last-drawn cell they touch, so hills hide them correctly.
 * Grid vertices are projected once per frame (n² instead of 4 per quad), colours are cached per exaggeration.
 */
class SceneRenderer(
    val mesh: TerrainMesh, private val track: List<Pair<Double, Double>>, private val closed: Boolean,
    private val texture: TextureMap? = null,
    buildings: List<LocalBuilding> = emptyList(),
    areas: List<LocalArea> = emptyList(),
    trees: List<LocalPoint> = emptyList(),
    lamps: List<LocalPoint> = emptyList(),
) {
    private val n = mesh.n
    private val zs = (mesh.maxH - mesh.minH).coerceAtLeast(1f)
    private val cells = (n - 1) * (n - 1)
    private val vu: FloatArray? = texture?.let { t ->
        FloatArray(n * n * 2).also { a -> for (j in 0 until n) for (i in 0 until n) { val p = t.uv(mesh.x(i), mesh.y(j)); a[(j * n + i) * 2] = p.first; a[(j * n + i) * 2 + 1] = p.second } }
    }
    private val segs: List<Pair<Pair<Double, Double>, Pair<Double, Double>>> =
        (0 until max(0, track.size - 1)).map { track[it] to track[it + 1] } + (if (closed && track.size > 1) listOf(track.last() to track.first()) else emptyList())

    private class Prism(val ring: List<Pair<Double, Double>>, val heightM: Double, val known: Boolean, val tris: List<IntArray>, val cells: IntArray, val cx: Double, val cy: Double, val color: Int? = null, val lift: Double = 0.0)
    private class Cone(val x: Double, val y: Double, val radius: Double, val heightM: Double, val lift: Double, val cell: Int)
    private val prisms: List<Prism> = buildings.mapNotNull { bd ->
        if (bd.ring.size < 3) return@mapNotNull null
        val ring = if (Poly.area2(bd.ring) < 0) bd.ring.reversed() else bd.ring   // CCW: outward wall normal = (dy, -dx)
        val xs = ring.map { it.first }; val ys = ring.map { it.second }
        val cx = xs.average(); val cy = ys.average()
        val cs = intArrayOf(cellOf(xs.min(), ys.min()), cellOf(xs.max(), ys.min()), cellOf(xs.max(), ys.max()), cellOf(xs.min(), ys.max()), cellOf(cx, cy))
        Prism(ring, bd.heightM, bd.heightKnown, Poly.triangulate(ring), cs, cx, cy)
    }
    private fun sq(x: Double, y: Double, h: Double) = listOf(x - h to y - h, x + h to y - h, x + h to y + h, x - h to y + h)
    private fun smallPrism(x: Double, y: Double, half: Double, height: Double, lift: Double, color: Int): Prism {
        val ring = sq(x, y, half); val c = cellOf(x, y)
        return Prism(ring, height, true, Poly.triangulate(ring), intArrayOf(c), x, y, color, lift)
    }
    private val treePrisms = trees.map { smallPrism(it.x, it.y, 0.28, it.heightM * 0.38, 0.0, 0xFF6B4A2F.toInt()) }
    private val lampPrisms = lamps.flatMap { listOf(smallPrism(it.x, it.y, 0.13, it.heightM, 0.0, 0xFF5A6068.toInt()), smallPrism(it.x, it.y, 0.38, 0.32, it.heightM, 0xFFE8E2B0.toInt())) }
    private val cones = trees.map { Cone(it.x, it.y, it.heightM * 0.30, it.heightM * 0.70, it.heightM * 0.30, cellOf(it.x, it.y)) }
    private val allPrisms: List<Prism> = prisms + treePrisms + lampPrisms
    private val prismTriTotal = allPrisms.sumOf { it.ring.size * 2 + it.tris.size } + cones.size * 6
    /** 0 = none, 1 = wood, 2 = water — per ground cell, from polygon containment of the cell centre. */
    private val cellTint = ByteArray(cells).also { t ->
        for (a in areas) {
            val xs = a.ring.map { it.first }; val ys = a.ring.map { it.second }
            val i0 = ((xs.min() + mesh.sizeX / 2) / mesh.sizeX * (n - 1)).toInt().coerceIn(0, n - 2); val i1 = ((xs.max() + mesh.sizeX / 2) / mesh.sizeX * (n - 1)).toInt().coerceIn(0, n - 2)
            val j0 = ((ys.min() + mesh.sizeY / 2) / mesh.sizeY * (n - 1)).toInt().coerceIn(0, n - 2); val j1 = ((ys.max() + mesh.sizeY / 2) / mesh.sizeY * (n - 1)).toInt().coerceIn(0, n - 2)
            for (j in j0..j1) for (i in i0..i1) {
                val x = (mesh.x(i) + mesh.x(i + 1)) / 2; val y = (mesh.y(j) + mesh.y(j + 1)) / 2
                if (Poly.contains(a.ring, x, y)) t[j * (n - 1) + i] = if (a.kind == com.trackforge.core.osm.AreaKind.WATER) 2 else maxOf(t[j * (n - 1) + i].toInt(), 1).toByte()
            }
        }
    }

    private var bufV = FloatArray(0); private var bufC = IntArray(0); private var bufT: FloatArray? = null

    private var colorExag = Double.NaN
    private var cellColors = IntArray(cells)

    private fun cellOf(x: Double, y: Double): Int {
        val i = ((x + mesh.sizeX / 2) / mesh.sizeX * (n - 1)).toInt().coerceIn(0, n - 2)
        val j = ((y + mesh.sizeY / 2) / mesh.sizeY * (n - 1)).toInt().coerceIn(0, n - 2)
        return j * (n - 1) + i
    }
    private val segCells: Array<IntArray> = segs.map { (a, b) -> intArrayOf(cellOf(a.first, a.second), cellOf(b.first, b.second), cellOf((a.first + b.first) / 2, (a.second + b.second) / 2)) }.toTypedArray()

    private fun wz(h: Double, exag: Double) = (h - mesh.minH) * exag

    private fun ensureColors(exag: Double) {
        if (colorExag == exag) return
        colorExag = exag
        val lx = -0.5; val ly = 0.6; val lz = 0.62; val ll = sqrt(lx * lx + ly * ly + lz * lz)
        for (j in 0 until n - 1) for (i in 0 until n - 1) {
            val h00 = mesh.h(i, j).toDouble(); val h10 = mesh.h(i + 1, j).toDouble(); val h01 = mesh.h(i, j + 1).toDouble(); val h11 = mesh.h(i + 1, j + 1).toDouble()
            val ax = mesh.x(i + 1) - mesh.x(i); val ay = mesh.y(j + 1) - mesh.y(j); val az = wz(h11, exag) - wz(h00, exag)
            val bx = mesh.x(i) - mesh.x(i + 1); val by = mesh.y(j + 1) - mesh.y(j); val bz = wz(h01, exag) - wz(h10, exag)
            var nx = ay * bz - az * by; var ny = az * bx - ax * bz; var nz = ax * by - ay * bx
            val nl = sqrt(nx * nx + ny * ny + nz * nz); nx /= nl; ny /= nl; nz /= nl
            if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
            val lam = max(0.0, (nx * lx + ny * ly + nz * lz) / ll)
            val k = (0.42 + 0.78 * lam).toFloat()
            val avg = ((h00 + h10 + h01 + h11) / 4).toFloat()
            val tint = cellTint[j * (n - 1) + i].toInt()
            cellColors[j * (n - 1) + i] = when {
                texture != null -> shade(0xFFFFFFFF.toInt(), k.coerceAtMost(1.15f))
                tint == 2 -> shade(0xFF2D5F8C.toInt(), k)
                tint == 1 -> shade(0xFF2C5A38.toInt(), k)
                else -> shade(SceneBuilder.tint((avg - mesh.minH) / zs, avg), k)
            }
        }
    }

    private fun shade(c: Int, k: Float): Int {
        fun ch(v: Int) = (v * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch((c shr 16) and 255) shl 16) or (ch((c shr 8) and 255) shl 8) or ch(c and 255)
    }

    private fun emitPrism(
        pr: Prism, b: Camera3D.Basis, p: Proj, exag: Double, w: Float, h: Float, llx: Double, lly: Double,
        tri: (Float, Float, Float, Float, Float, Float, Int, Boolean) -> Unit,
    ) {
        val m = pr.ring.size
        val gz = DoubleArray(m) { wz(mesh.heightAt(pr.ring[it].first, pr.ring[it].second), exag) + pr.lift * exag }
        val topZ = gz.min() + pr.heightM * exag
        val bx = FloatArray(m); val by = FloatArray(m); val tx = FloatArray(m); val ty = FloatArray(m)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (k in 0 until m) {
            val x = pr.ring[k].first; val y = pr.ring[k].second
            for (top in 0..1) {
                val z = if (top == 1) topZ else gz[k]
                val dx = x - b.ex; val dy = y - b.ey; val dz = z - b.ez
                val zc = dx * b.fx + dy * b.fy + dz * b.fz
                if (zc <= NEAR) return
                val sx = (p.cx + p.f * (dx * b.rx + dy * b.ry + dz * b.rz) / zc).toFloat(); val sy = (p.cy - p.f * (dx * b.ux + dy * b.uy + dz * b.uz) / zc).toFloat()
                if (top == 1) { tx[k] = sx; ty[k] = sy } else { bx[k] = sx; by[k] = sy }
                minX = min(minX, sx); maxX = max(maxX, sx); minY = min(minY, sy); maxY = max(maxY, sy)
            }
        }
        if (maxX < 0 || minX > w || maxY < 0 || minY > h) return
        if (maxX - minX < 1.2f && maxY - minY < 1.2f) return   // sub-pixel: not worth drawing
        val base = if (pr.color != null) pr.color else if (texture != null) 0xFFFFFFFF.toInt() else if (pr.known) 0xFFD6CEC4.toInt() else 0xFFC0BEC6.toInt()
        for (k in 0 until m) {
            val a = pr.ring[k]; val c = pr.ring[(k + 1) % m]; val k1 = (k + 1) % m
            val dx = c.first - a.first; val dy = c.second - a.second; val len = sqrt(dx * dx + dy * dy); if (len < 1e-6) continue
            val nx = dy / len; val ny = -dx / len
            val vx = b.ex - (a.first + c.first) / 2; val vy = b.ey - (a.second + c.second) / 2
            if (nx * vx + ny * vy <= 0) continue            // wall faces away from the camera
            val lam = max(0.0, nx * llx + ny * lly)
            val col = shade(base, (0.52 + 0.48 * lam).toFloat())
            tri(bx[k], by[k], bx[k1], by[k1], tx[k1], ty[k1], col, false)
            tri(bx[k], by[k], tx[k1], ty[k1], tx[k], ty[k], col, false)
        }
        if (b.ez > topZ) {
            val roof = shade(base, 1.05f)
            for (t in pr.tris) tri(tx[t[0]], ty[t[0]], tx[t[1]], ty[t[1]], tx[t[2]], ty[t[2]], roof, true)
        }
    }

    private fun emitCone(cn: Cone, b: Camera3D.Basis, p: Proj, exag: Double, w: Float, h: Float, tri: (Float, Float, Float, Float, Float, Float, Int) -> Unit) {
        val seg = 6
        val g = wz(mesh.heightAt(cn.x, cn.y), exag)
        val z0 = g + cn.lift * exag; val z1 = z0 + cn.heightM * exag
        fun pr(x: Double, y: Double, z: Double): Pair<Float, Float>? {
            val dx = x - b.ex; val dy = y - b.ey; val dz = z - b.ez
            val zc = dx * b.fx + dy * b.fy + dz * b.fz
            if (zc <= NEAR) return null
            return (p.cx + p.f * (dx * b.rx + dy * b.ry + dz * b.rz) / zc).toFloat() to (p.cy - p.f * (dx * b.ux + dy * b.uy + dz * b.uz) / zc).toFloat()
        }
        val apex = pr(cn.x, cn.y, z1) ?: return
        val ring = Array(seg) { k -> val a = 2 * PI * k / seg; pr(cn.x + cn.radius * cos(a), cn.y + cn.radius * sin(a), z0) ?: return }
        val minX = min(apex.first, ring.minOf { it.first }); val maxX = max(apex.first, ring.maxOf { it.first })
        val minY = min(apex.second, ring.minOf { it.second }); val maxY = max(apex.second, ring.maxOf { it.second })
        if (maxX < 0 || minX > w || maxY < 0 || minY > h || (maxX - minX < 1.2f && maxY - minY < 1.2f)) return
        val lx = -0.5; val ly = 0.6; val lz = 0.62; val ll = sqrt(lx * lx + ly * ly + lz * lz)
        val slope = cn.radius / (cn.heightM * exag).coerceAtLeast(0.1)
        for (k in 0 until seg) {
            val a = 2 * PI * (k + 0.5) / seg
            val nx = cos(a); val ny = sin(a); val nz = slope; val nl = sqrt(nx * nx + ny * ny + nz * nz)
            val vx = b.ex - cn.x; val vy = b.ey - cn.y; val vz = b.ez - (z0 + z1) / 2
            if ((nx * vx + ny * vy + nz * vz) / nl <= 0) continue
            val lam = max(0.0, (nx * lx + ny * ly + nz * lz) / (nl * ll))
            val c = shade(0xFF3E7D4A.toInt(), (0.55 + 0.6 * lam).toFloat())
            val a2 = ring[k]; val b2 = ring[(k + 1) % seg]
            tri(a2.first, a2.second, b2.first, b2.second, apex.first, apex.second, c)
        }
    }

    private class Proj(val b: Camera3D.Basis, val f: Double, val cx: Double, val cy: Double)

    private fun proj(cam: Camera3D, w: Float, h: Float, exag: Double): Proj {
        val tx = cam.targetX ?: 0.0; val ty = cam.targetY ?: 0.0
        val tz = if (cam.targetX != null) wz(mesh.heightAt(tx, ty), exag) + cam.targetHeightM else wz((mesh.minH + mesh.maxH) / 2.0, exag)
        return Proj(cam.basis(tx, ty, tz), 0.5 * h / tan(Math.toRadians(cam.fovDeg) / 2), w / 2.0, h / 2.0)
    }

    /** Screen position of local point (x, y) at ground height [hM] (metres, real altitude), or null behind the camera. */
    fun project(cam: Camera3D, w: Float, h: Float, exag: Double, x: Double, y: Double, hM: Double = mesh.heightAt(x, y)): Pair<Float, Float>? {
        val p = proj(cam, w, h, exag)
        val dx = x - p.b.ex; val dy = y - p.b.ey; val dz = wz(hM, exag) - p.b.ez
        val zc = dx * p.b.fx + dy * p.b.fy + dz * p.b.fz
        if (zc <= NEAR) return null
        val xc = dx * p.b.rx + dy * p.b.ry + dz * p.b.rz; val yc = dx * p.b.ux + dy * p.b.uy + dz * p.b.uz
        return (p.cx + p.f * xc / zc).toFloat() to (p.cy - p.f * yc / zc).toFloat()
    }

    /** Local (x, y) where the view ray through screen pixel (sx, sy) meets the terrain, or null (sky / outside the mesh). */
    fun pickGround(cam: Camera3D, w: Float, h: Float, exag: Double, sx: Float, sy: Float): Pair<Double, Double>? {
        val p = proj(cam, w, h, exag); val b = p.b
        val u = (sx - p.cx) / p.f; val v = (p.cy - sy) / p.f
        var dx = b.fx + u * b.rx + v * b.ux; var dy = b.fy + u * b.ry + v * b.uy; var dz = b.fz + u * b.rz + v * b.uz
        val dl = sqrt(dx * dx + dy * dy + dz * dz); dx /= dl; dy /= dl; dz /= dl
        val step = max(mesh.sizeX, mesh.sizeY) / n / 2
        var t = 0.0; var prevT = 0.0
        val tMax = max(mesh.sizeX, mesh.sizeY) * 6
        var wasAbove = false
        while (t < tMax) {
            val x = b.ex + dx * t; val y = b.ey + dy * t; val z = b.ez + dz * t
            val inside = abs(x) <= mesh.sizeX / 2 && abs(y) <= mesh.sizeY / 2
            if (inside) {
                val g = wz(mesh.heightAt(x, y), exag)
                if (z <= g) {
                    if (!wasAbove) return null   // ray enters the mesh already below ground: no sensible hit
                    var lo = prevT; var hi = t
                    repeat(24) { val m = (lo + hi) / 2; if (b.ez + dz * m <= wz(mesh.heightAt(b.ex + dx * m, b.ey + dy * m), exag)) hi = m else lo = m }
                    return (b.ex + dx * hi) to (b.ey + dy * hi)
                }
                wasAbove = true
            }
            prevT = t; t += step
        }
        return null
    }

    fun render(
        cam: Camera3D, w: Float, h: Float, exag: Double, trackWidthM: Double = 14.0,
        trackColor: Int = 0xFFFF7A1A.toInt(), startColor: Int = 0xFFFFFFFF.toInt(),
    ): Scene {
        ensureColors(exag)
        val p = proj(cam, w, h, exag); val b = p.b
        // projected grid vertices
        val sx = FloatArray(n * n); val sy = FloatArray(n * n); val ok = BooleanArray(n * n)
        for (j in 0 until n) for (i in 0 until n) {
            val dx = mesh.x(i) - b.ex; val dy = mesh.y(j) - b.ey; val dz = wz(mesh.h(i, j).toDouble(), exag) - b.ez
            val zc = dx * b.fx + dy * b.fy + dz * b.fz
            val k = j * n + i
            if (zc > NEAR) {
                ok[k] = true
                sx[k] = (p.cx + p.f * (dx * b.rx + dy * b.ry + dz * b.rz) / zc).toFloat()
                sy[k] = (p.cy - p.f * (dx * b.ux + dy * b.uy + dz * b.uz) / zc).toFloat()
            }
        }
        // back-to-front walk order along each axis (towards the camera cell)
        val ci = ((b.ex + mesh.sizeX / 2) / mesh.sizeX * (n - 1)).toInt().coerceIn(0, n - 2)
        val cj = ((b.ey + mesh.sizeY / 2) / mesh.sizeY * (n - 1)).toInt().coerceIn(0, n - 2)
        fun order(c: Int): IntArray { val o = IntArray(n - 1); var k = 0; for (a in 0..c) o[k++] = a; for (a in n - 2 downTo c + 1) o[k++] = a; return o }
        val oi = order(ci); val oj = order(cj)
        val rankI = IntArray(n - 1); val rankJ = IntArray(n - 1)
        oi.forEachIndexed { r, a -> rankI[a] = r }; oj.forEachIndexed { r, a -> rankJ[a] = r }

        // ribbon segments → quads in screen space, bucketed after the last-drawn cell they touch
        val lift = max(2.0, 3.0 * exag)
        val half = trackWidthM / 2
        class Quad(val sx: FloatArray, val sy: FloatArray, val color: Int, val start: Boolean)
        val buckets = HashMap<Int, MutableList<Quad>>()
        fun ribbon(a: Pair<Double, Double>, c: Pair<Double, Double>, scale: Double, color: Int, start: Boolean, cellIdx: IntArray) {
            val dx = c.first - a.first; val dy = c.second - a.second
            val l = sqrt(dx * dx + dy * dy); if (l < 1e-6) return
            val nx = -dy / l * half * scale; val ny = dx / l * half * scale
            val xs = doubleArrayOf(a.first + nx, c.first + nx, c.first - nx, a.first - nx)
            val ys = doubleArrayOf(a.second + ny, c.second + ny, c.second - ny, a.second - ny)
            val qx = FloatArray(4); val qy = FloatArray(4)
            for (k in 0 until 4) {
                val ddx = xs[k] - b.ex; val ddy = ys[k] - b.ey; val ddz = wz(mesh.heightAt(xs[k], ys[k]), exag) + lift - b.ez
                val zc = ddx * b.fx + ddy * b.fy + ddz * b.fz
                if (zc <= NEAR) return
                qx[k] = (p.cx + p.f * (ddx * b.rx + ddy * b.ry + ddz * b.rz) / zc).toFloat()
                qy[k] = (p.cy - p.f * (ddx * b.ux + ddy * b.uy + ddz * b.uz) / zc).toFloat()
            }
            var best = -1; var bestRank = -1
            for (c0 in cellIdx) { val ci0 = c0 % (n - 1); val cj0 = c0 / (n - 1); val r = rankI[ci0] * (n - 1) + rankJ[cj0]; if (r > bestRank) { bestRank = r; best = c0 } }
            buckets.getOrPut(best) { ArrayList() }.add(Quad(qx, qy, color, start))
        }
        segs.forEachIndexed { k, (a, c) -> ribbon(a, c, 1.0, trackColor, false, segCells[k]) }
        if (segs.isNotEmpty()) {
            val (a, c) = segs[0]; val dx = c.first - a.first; val dy = c.second - a.second; val l = sqrt(dx * dx + dy * dy)
            if (l > 1e-6) ribbon(a, a.first + dx / l * 10 to a.second + dy / l * 10, 2.2, startColor, true, segCells[0])
        }

        val extra = buckets.values.sumOf { it.size }
        val triCap = (cells + extra) * 2 + prismTriTotal
        if (bufV.size < triCap * 6) { bufV = FloatArray(triCap * 6); bufC = IntArray(triCap * 3); bufT = null }
        if (texture != null && bufT == null) bufT = FloatArray(triCap * 6)
        val verts = bufV; val colors = bufC; val texs = if (texture != null) bufT else null

        // building prisms: culled, bucketed after the last-drawn ground cell they touch
        val prismBuckets = HashMap<Int, MutableList<Int>>()
        for ((pi, pr) in allPrisms.withIndex()) {
            var best = -1; var bestRank = -1
            for (c0 in pr.cells) { val r = rankI[c0 % (n - 1)] * (n - 1) + rankJ[c0 / (n - 1)]; if (r > bestRank) { bestRank = r; best = c0 } }
            prismBuckets.getOrPut(best) { ArrayList() }.add(pi)
        }
        for ((ci2, cn) in cones.withIndex()) prismBuckets.getOrPut(cn.cell) { ArrayList() }.add(allPrisms.size + ci2)
        val llx = -0.5 / 0.78; val lly = 0.6 / 0.78
        var vc = 0
        fun emit(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, color: Int, ua: Float = 0f, va: Float = 0f, ub: Float = 0f, vb: Float = 0f, uc: Float = 0f, vc2: Float = 0f) {
            verts[vc * 2] = ax; verts[vc * 2 + 1] = ay; verts[vc * 2 + 2] = bx; verts[vc * 2 + 3] = by; verts[vc * 2 + 4] = cx; verts[vc * 2 + 5] = cy
            colors[vc] = color; colors[vc + 1] = color; colors[vc + 2] = color
            if (texs != null) { texs[vc * 2] = ua; texs[vc * 2 + 1] = va; texs[vc * 2 + 2] = ub; texs[vc * 2 + 3] = vb; texs[vc * 2 + 4] = uc; texs[vc * 2 + 5] = vc2 }
            vc += 3
        }
        val white = 0xFFFFFFFF.toInt()
        for (i in oi) for (j in oj) {
            val k00 = j * n + i; val k10 = k00 + 1; val k01 = k00 + n; val k11 = k01 + 1
            if (ok[k00] && ok[k10] && ok[k01] && ok[k11]) {
                val minX = min(min(sx[k00], sx[k10]), min(sx[k01], sx[k11])); val maxX = max(max(sx[k00], sx[k10]), max(sx[k01], sx[k11]))
                val minY = min(min(sy[k00], sy[k10]), min(sy[k01], sy[k11])); val maxY = max(max(sy[k00], sy[k10]), max(sy[k01], sy[k11]))
                if (maxX >= 0 && minX <= w && maxY >= 0 && minY <= h) {
                    val c = cellColors[j * (n - 1) + i]
                    if (vu != null) {
                        emit(sx[k00], sy[k00], sx[k10], sy[k10], sx[k11], sy[k11], c, vu[k00 * 2], vu[k00 * 2 + 1], vu[k10 * 2], vu[k10 * 2 + 1], vu[k11 * 2], vu[k11 * 2 + 1])
                        emit(sx[k00], sy[k00], sx[k11], sy[k11], sx[k01], sy[k01], c, vu[k00 * 2], vu[k00 * 2 + 1], vu[k11 * 2], vu[k11 * 2 + 1], vu[k01 * 2], vu[k01 * 2 + 1])
                    } else {
                        emit(sx[k00], sy[k00], sx[k10], sy[k10], sx[k11], sy[k11], c)
                        emit(sx[k00], sy[k00], sx[k11], sy[k11], sx[k01], sy[k01], c)
                    }
                }
            }
            buckets[j * (n - 1) + i]?.forEach { q ->
                val tp = if (q.start) texture?.startPx else texture?.trackPx
                val col = if (texture != null) white else q.color
                val u = tp?.first ?: 0f; val v = tp?.second ?: 0f
                emit(q.sx[0], q.sy[0], q.sx[1], q.sy[1], q.sx[2], q.sy[2], col, u, v, u, v, u, v)
                emit(q.sx[0], q.sy[0], q.sx[2], q.sy[2], q.sx[3], q.sy[3], col, u, v, u, v, u, v)
            }
            prismBuckets[j * (n - 1) + i]?.sortedByDescending { pi ->
                val (ox, oy) = if (pi < allPrisms.size) allPrisms[pi].cx to allPrisms[pi].cy else cones[pi - allPrisms.size].let { it.x to it.y }
                (ox - b.ex) * (ox - b.ex) + (oy - b.ey) * (oy - b.ey)
            }?.forEach { pi ->
                if (pi < allPrisms.size) {
                    val pr = allPrisms[pi]
                    emitPrism(pr, b, p, exag, w, h, llx, lly) { ax, ay, bx, by, cx, cy, color, _ ->
                        val tp = if (pr.color != null) texture?.startPx else texture?.buildingPx
                        emit(ax, ay, bx, by, cx, cy, color, tp?.first ?: 0f, tp?.second ?: 0f, tp?.first ?: 0f, tp?.second ?: 0f, tp?.first ?: 0f, tp?.second ?: 0f)
                    }
                } else {
                    emitCone(cones[pi - allPrisms.size], b, p, exag, w, h) { ax, ay, bx, by, cx, cy, color ->
                        val tp = texture?.startPx
                        emit(ax, ay, bx, by, cx, cy, color, tp?.first ?: 0f, tp?.second ?: 0f, tp?.first ?: 0f, tp?.second ?: 0f, tp?.first ?: 0f, tp?.second ?: 0f)
                    }
                }
            }
        }
        return Scene(verts, colors, texs, vc)
    }

    companion object { private const val NEAR = 5.0 }
}

object SceneBuilder {
    /** Hypsometric tint: green lowlands → brown → light rock; blue at sea level. */
    fun tint(t: Float, h: Float): Int {
        if (h <= 0.5f) return rgb(40, 82, 122)
        val stops = arrayOf(floatArrayOf(0f, 52f, 98f, 62f), floatArrayOf(.35f, 120f, 134f, 74f), floatArrayOf(.68f, 156f, 122f, 86f), floatArrayOf(1f, 228f, 228f, 228f))
        val tt = t.coerceIn(0f, 1f)
        for (k in 1 until stops.size) if (tt <= stops[k][0]) {
            val a = stops[k - 1]; val b = stops[k]; val u = (tt - a[0]) / (b[0] - a[0])
            return rgb((a[1] + (b[1] - a[1]) * u).toInt(), (a[2] + (b[2] - a[2]) * u).toInt(), (a[3] + (b[3] - a[3]) * u).toInt())
        }
        return rgb(228, 228, 228)
    }
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** One-shot convenience wrapper (tests, previews). The app keeps a [SceneRenderer] and calls render() every frame. */
    fun build(
        mesh: TerrainMesh, track: List<Pair<Double, Double>>, closed: Boolean, cam: Camera3D,
        w: Float, h: Float, exaggeration: Double, trackWidthM: Double = 14.0, trackColor: Int = 0xFFFF7A1A.toInt(),
        startColor: Int = 0xFFFFFFFF.toInt(),
    ): Scene = SceneRenderer(mesh, track, closed).render(cam, w, h, exaggeration, trackWidthM, trackColor, startColor)
}
