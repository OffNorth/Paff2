package com.trackforge.core.terrain

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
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
)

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
) {
    private val n = mesh.n
    private val zs = (mesh.maxH - mesh.minH).coerceAtLeast(1f)
    private val cells = (n - 1) * (n - 1)
    private val vu: FloatArray? = texture?.let { t ->
        FloatArray(n * n * 2).also { a -> for (j in 0 until n) for (i in 0 until n) { val p = t.uv(mesh.x(i), mesh.y(j)); a[(j * n + i) * 2] = p.first; a[(j * n + i) * 2 + 1] = p.second } }
    }
    private val segs: List<Pair<Pair<Double, Double>, Pair<Double, Double>>> =
        (0 until max(0, track.size - 1)).map { track[it] to track[it + 1] } + (if (closed && track.size > 1) listOf(track.last() to track.first()) else emptyList())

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
            cellColors[j * (n - 1) + i] = if (texture != null) shade(0xFFFFFFFF.toInt(), k.coerceAtMost(1.15f)) else shade(SceneBuilder.tint((avg - mesh.minH) / zs, avg), k)
        }
    }

    private fun shade(c: Int, k: Float): Int {
        fun ch(v: Int) = (v * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch((c shr 16) and 255) shl 16) or (ch((c shr 8) and 255) shl 8) or ch(c and 255)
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
        val verts = FloatArray((cells + extra) * 12); val colors = IntArray((cells + extra) * 6)
        val texs = if (texture != null) FloatArray((cells + extra) * 12) else null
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
