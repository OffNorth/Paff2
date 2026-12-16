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

/** Triangles ready for `Canvas.drawVertices` (6 vertices per quad, flat colour), sorted far → near. */
class Scene(val verts: FloatArray, val colors: IntArray, val vertexCount: Int, val depthsSorted: FloatArray)

object SceneBuilder {
    private const val NEAR = 5.0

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
    private fun shade(c: Int, k: Float): Int {
        val r = ((c shr 16) and 255) * k; val g = ((c shr 8) and 255) * k; val b = (c and 255) * k
        return rgb(r.toInt(), g.toInt(), b.toInt())
    }

    /**
     * Builds the scene. [track] is the circuit as local metres (x, y); it is draped on the terrain as a ribbon
     * of [trackWidthM] and takes part in the depth sort, so hills correctly hide it.
     */
    fun build(
        mesh: TerrainMesh, track: List<Pair<Double, Double>>, closed: Boolean, cam: Camera3D,
        w: Float, h: Float, exaggeration: Double, trackWidthM: Double = 14.0, trackColor: Int = 0xFFFF7A1A.toInt(),
        startColor: Int = 0xFFFFFFFF.toInt(),
    ): Scene {
        val n = mesh.n
        val zs = (mesh.maxH - mesh.minH).coerceAtLeast(1f)
        fun wz(hh: Double) = (hh - mesh.minH) * exaggeration
        val tx = cam.targetX ?: 0.0; val ty = cam.targetY ?: 0.0
        val tz = if (cam.targetX != null) wz(mesh.heightAt(tx, ty)) + cam.targetHeightM else wz((mesh.minH + mesh.maxH) / 2.0)
        val b = cam.basis(tx, ty, tz)
        val f = 0.5 * h / tan(Math.toRadians(cam.fovDeg) / 2)
        val cx = w / 2f; val cy = h / 2f

        val quadCount = (n - 1) * (n - 1)
        val ribbon = max(0, track.size - 1 + if (closed && track.size > 1) 1 else 0)
        val total = quadCount + ribbon + 1
        val qv = FloatArray(total * 8)      // 4 corners × (sx, sy)
        val qc = IntArray(total)
        val qd = FloatArray(total)
        var cnt = 0
        val ox = DoubleArray(4); val oy = DoubleArray(4); val oz = DoubleArray(4)
        val sxs = FloatArray(4); val sys = FloatArray(4)

        fun addQuad(px: DoubleArray, py: DoubleArray, pz: DoubleArray, color: Int, bias: Double): Boolean {
            var dsum = 0.0
            for (k in 0 until 4) {
                val dx = px[k] - b.ex; val dy = py[k] - b.ey; val dz = pz[k] - b.ez
                val zc = dx * b.fx + dy * b.fy + dz * b.fz
                if (zc <= NEAR) return false
                val xc = dx * b.rx + dy * b.ry + dz * b.rz
                val yc = dx * b.ux + dy * b.uy + dz * b.uz
                sxs[k] = (cx + f * xc / zc).toFloat(); sys[k] = (cy - f * yc / zc).toFloat()
                dsum += zc
            }
            for (k in 0 until 4) { qv[cnt * 8 + k * 2] = sxs[k]; qv[cnt * 8 + k * 2 + 1] = sys[k] }
            qc[cnt] = color; qd[cnt] = ((dsum / 4) - bias).toFloat(); cnt++
            return true
        }

        // light from the north-west, high in the sky
        val lx = -0.5; val ly = 0.6; val lz = 0.62; val ll = sqrt(lx * lx + ly * ly + lz * lz)
        for (j in 0 until n - 1) for (i in 0 until n - 1) {
            val h00 = mesh.h(i, j).toDouble(); val h10 = mesh.h(i + 1, j).toDouble()
            val h01 = mesh.h(i, j + 1).toDouble(); val h11 = mesh.h(i + 1, j + 1).toDouble()
            ox[0] = mesh.x(i); oy[0] = mesh.y(j); oz[0] = wz(h00)
            ox[1] = mesh.x(i + 1); oy[1] = mesh.y(j); oz[1] = wz(h10)
            ox[2] = mesh.x(i + 1); oy[2] = mesh.y(j + 1); oz[2] = wz(h11)
            ox[3] = mesh.x(i); oy[3] = mesh.y(j + 1); oz[3] = wz(h01)
            // normal from the quad diagonals
            val ax = ox[2] - ox[0]; val ay = oy[2] - oy[0]; val az = oz[2] - oz[0]
            val bx = ox[3] - ox[1]; val by = oy[3] - oy[1]; val bz = oz[3] - oz[1]
            var nx = ay * bz - az * by; var ny = az * bx - ax * bz; var nz = ax * by - ay * bx
            val nl = sqrt(nx * nx + ny * ny + nz * nz); nx /= nl; ny /= nl; nz /= nl
            if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
            val lam = max(0.0, (nx * lx + ny * ly + nz * lz) / ll)
            val avg = ((h00 + h10 + h01 + h11) / 4).toFloat()
            val c = shade(tint((avg - mesh.minH) / zs, avg), (0.42 + 0.78 * lam).toFloat())
            addQuad(ox, oy, oz, c, 0.0)
        }
        // track ribbon, lifted slightly above the ground and biased toward the camera in the sort
        val lift = max(2.0, 3.0 * exaggeration)
        val half = trackWidthM / 2
        fun ribbonQuad(p0: Pair<Double, Double>, p1: Pair<Double, Double>, color: Int, scale: Double = 1.0) {
            val dx = p1.first - p0.first; val dy = p1.second - p0.second
            val l = sqrt(dx * dx + dy * dy); if (l < 1e-6) return
            val nx = -dy / l * half * scale; val ny = dx / l * half * scale
            val xs = doubleArrayOf(p0.first + nx, p1.first + nx, p1.first - nx, p0.first - nx)
            val ys = doubleArrayOf(p0.second + ny, p1.second + ny, p1.second - ny, p0.second - ny)
            for (k in 0 until 4) { ox[k] = xs[k]; oy[k] = ys[k]; oz[k] = wz(mesh.heightAt(xs[k], ys[k])) + lift }
            addQuad(ox, oy, oz, color, mesh.sizeX / n * 1.5)
        }
        for (k in 0 until track.size - 1) ribbonQuad(track[k], track[k + 1], trackColor)
        if (closed && track.size > 1) ribbonQuad(track.last(), track.first(), trackColor)
        if (track.size > 1) {   // start/finish marker: short white bar across the first segment
            val p0 = track[0]; val p1 = track[1]
            val dx = p1.first - p0.first; val dy = p1.second - p0.second; val l = sqrt(dx * dx + dy * dy)
            if (l > 1e-6) {
                val e = (p0.first + dx / l * 10 to p0.second + dy / l * 10)
                ribbonQuad(p0, e, startColor, 2.2)
            }
        }
        // painter's algorithm: far first
        val order = (0 until cnt).sortedByDescending { qd[it] }
        val verts = FloatArray(cnt * 12); val colors = IntArray(cnt * 6); val depths = FloatArray(cnt)
        order.forEachIndexed { r, q ->
            val s = q * 8
            val tri = intArrayOf(0, 1, 2, 0, 2, 3)
            for (t in 0 until 6) {
                verts[r * 12 + t * 2] = qv[s + tri[t] * 2]; verts[r * 12 + t * 2 + 1] = qv[s + tri[t] * 2 + 1]
                colors[r * 6 + t] = qc[q]
            }
            depths[r] = qd[q]
        }
        return Scene(verts, colors, cnt * 6, depths)
    }
}
