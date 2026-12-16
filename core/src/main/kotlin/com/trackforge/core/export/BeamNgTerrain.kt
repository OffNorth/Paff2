package com.trackforge.core.export

import com.trackforge.core.terrain.HeightmapResult
import java.io.ByteArrayOutputStream
import kotlin.math.*

/**
 * Terrain grid in the level frame (x=east, y=north, metres; heights relative to the lowest real point).
 * Node (i, j) sits at (x0 + i·spacing, y0 + j·spacing), row j = 0 is the SOUTH edge (Torque/BeamNG terrain convention:
 * the TerrainBlock position is its south-west corner).
 */
class TerrainGrid(val size: Int, val spacing: Double, val x0: Double, val y0: Double, val h: FloatArray) {
    val sideM get() = spacing * (size - 1)

    fun sample(x: Double, y: Double): Double {
        val fx = ((x - x0) / spacing).coerceIn(0.0, size - 1.000001); val fy = ((y - y0) / spacing).coerceIn(0.0, size - 1.000001)
        val i = fx.toInt(); val j = fy.toInt(); val tx = fx - i; val ty = fy - j
        fun at(a: Int, b: Int) = h[b * size + a].toDouble()
        return (at(i, j) * (1 - tx) + at(i + 1, j) * tx) * (1 - ty) + (at(i, j + 1) * (1 - tx) + at(i + 1, j + 1) * tx) * ty
    }

    /**
     * Lays the terrain onto the smoothed road profile: flat under the carriageway (+1 m margin) at the road height,
     * then blended back to the real ground over [shoulderM]. This only moves ground near the road; the rest stays real data.
     * Returns the largest vertical change made (m).
     */
    fun carveRoad(xs: DoubleArray, ys: DoubleArray, zs: DoubleArray, halfWidth: Double, shoulderM: Double = 12.0): Double {
        val n = size; val reach = halfWidth + 1.0 + shoulderM
        val bestD = FloatArray(n * n) { Float.MAX_VALUE }; val bestZ = FloatArray(n * n)
        for (k in 0 until xs.size - 1) {
            val ax = xs[k]; val ay = ys[k]; val dx = xs[k + 1] - ax; val dy = ys[k + 1] - ay; val l2 = dx * dx + dy * dy
            val i0 = max(0, floor((min(ax, ax + dx) - reach - x0) / spacing).toInt()); val i1 = min(n - 1, ceil((max(ax, ax + dx) + reach - x0) / spacing).toInt())
            val j0 = max(0, floor((min(ay, ay + dy) - reach - y0) / spacing).toInt()); val j1 = min(n - 1, ceil((max(ay, ay + dy) + reach - y0) / spacing).toInt())
            for (j in j0..j1) for (i in i0..i1) {
                val px = x0 + i * spacing; val py = y0 + j * spacing
                val t = if (l2 < 1e-12) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                val d = hypot(px - ax - dx * t, py - ay - dy * t)
                val idx = j * n + i
                if (d < bestD[idx]) { bestD[idx] = d.toFloat(); bestZ[idx] = (zs[k] + (zs[k + 1] - zs[k]) * t).toFloat() }
            }
        }
        var moved = 0.0
        for (idx in 0 until n * n) {
            val d = bestD[idx].toDouble(); if (d > reach) continue
            val flat = halfWidth + 1.0
            val w = if (d <= flat) 0.0 else ((d - flat) / shoulderM).let { it * it * (3 - 2 * it) }   // smoothstep
            val nh = bestZ[idx] * (1 - w) + h[idx] * w
            moved = max(moved, abs(nh - h[idx])); h[idx] = nh.toFloat()
        }
        return moved
    }

    /** BeamNG maps a stored u16 to metres as value / 65536 × maxHeight (documentation.beamng.com, level_formats/terrain). */
    fun maxHeight(): Double = max(1.0, (h.maxOrNull() ?: 0f).toDouble() + 1.0)

    private fun stored(v: Float, maxH: Double) = (v.coerceAtLeast(0f) / maxH * 65536).roundToInt().coerceIn(0, 65535)

    /**
     * .ter binary (documented layout, version 9, little-endian): u8 version, u32 size, u16[size²] heights, u8[size²] layer map,
     * u32 material count, material names. NOT stated by the docs and assumed from Torque3D's TerrainFile (BeamNG's engine origin):
     * rows stored south → north, and each name written as a u8 length (< 255) followed by its bytes.
     */
    fun ter(materials: List<String>, maxH: Double): ByteArray {
        val out = ByteArrayOutputStream(size * size * 3 + 64)
        fun u32(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        out.write(9); u32(size)
        val row = ByteArray(size * 2)
        for (j in 0 until size) {
            for (i in 0 until size) { val v = stored(h[j * size + i], maxH); row[2 * i] = v.toByte(); row[2 * i + 1] = (v shr 8).toByte() }
            out.write(row)
        }
        out.write(ByteArray(size * size))   // layer map: material 0 everywhere
        u32(materials.size)
        for (m in materials) { val b = m.toByteArray(Charsets.UTF_8); require(b.size < 255); out.write(b.size); out.write(b) }
        return out.toByteArray()
    }

    /** 16-bit PNG, row 0 = north (image convention), same scale as the .ter: metres = value / 65536 × maxH. */
    fun png(maxH: Double): ByteArray {
        val px = IntArray(size * size)
        for (j in 0 until size) for (i in 0 until size) px[(size - 1 - j) * size + i] = stored(h[j * size + i], maxH)
        return PngWriter.gray16(size, size, px)
    }

    companion object {
        /** From a north-up heightmap centred on the level origin: heights made relative to its minimum. */
        fun from(hm: HeightmapResult): TerrainGrid {
            val n = hm.size; val g = FloatArray(n * n); val lo = hm.minH.toFloat()
            for (j in 0 until n) for (i in 0 until n) g[j * n + i] = hm.heights[(n - 1 - j) * n + i] - lo
            val side = hm.sampleSpacingM * (n - 1)
            return TerrainGrid(n, hm.sampleSpacingM, -side / 2, -side / 2, g)
        }

        /** Smallest power of two giving ≤ [targetM] metres between samples, within BeamNG's 128…8192 import range (capped for phone memory). */
        fun sizeFor(sideM: Double, targetM: Double = 2.0, maxSize: Int = 2048): Int {
            var s = 256
            while (s < maxSize && sideM / (s - 1) > targetM) s *= 2
            return s
        }
    }
}
