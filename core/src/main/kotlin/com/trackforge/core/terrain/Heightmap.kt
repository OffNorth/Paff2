package com.trackforge.core.terrain

import com.trackforge.core.export.PngWriter
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo

/** 16-bit heightmap of [area] sampled from real elevation data. Height = minH + v/65535 × (maxH − minH). */
class HeightmapResult(
    val png: ByteArray, val size: Int, val minH: Double, val maxH: Double, val metersPerPixel: Double, val sourceMetersPerPixel: Double,
    /** Absolute heights (m), row 0 = north, samples spaced [sampleSpacingM] apart over a square of side sampleSpacingM × (size − 1). */
    val heights: FloatArray = FloatArray(0), val sampleSpacingM: Double = metersPerPixel,
) {
    val heightScale get() = maxH - minH
}

object Heightmap {
    /** [size] is typically a power of two (BeamNG terrains: 256…4096). Raises if the area is not covered by [field]. */
    /** [squareM]: sample an exact square of that side (local metres) centred on the area, as a game terrain grid needs. */
    fun render(field: HeightField, area: BBox, size: Int = 1024, squareM: Double? = null): HeightmapResult {
        require(size in 16..4096) { "taille de heightmap invalide" }
        val loc = Geo.Local(area.center)
        val sx = squareM ?: area.widthMeters; val sy = squareM ?: area.heightMeters
        val h = FloatArray(size * size)
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (j in 0 until size) for (i in 0 until size) {
            // image row 0 = north
            val ll = loc.toLatLon(-sx / 2 + sx * i / (size - 1), sy / 2 - sy * j / (size - 1))
            val v = field.sample(ll.lat, ll.lon) ?: throw IllegalStateException("zone non couverte par les données d'altitude")
            h[j * size + i] = v.toFloat(); lo = minOf(lo, v); hi = maxOf(hi, v)
        }
        val range = (hi - lo).coerceAtLeast(1.0)
        val px = IntArray(size * size) { (((h[it] - lo) / range) * 65535).toInt() }
        return HeightmapResult(PngWriter.gray16(size, size, px), size, lo, lo + range, maxOf(sx, sy) / size, field.metersPerPixel(area.center.lat),
            h, maxOf(sx, sy) / (size - 1))
    }
}
