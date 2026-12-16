package com.trackforge.core.terrain

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.LatLon
import kotlin.math.*

/**
 * Web-mercator "Terrarium" elevation tiles (AWS Open Data `elevation-tiles-prod/terrarium`):
 * elevation(m) = R*256 + G + B/256 - 32768, 256x256 px per tile.
 */
object Terrarium {
    const val TILE = 256
    const val URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"

    fun decode(r: Int, g: Int, b: Int): Float = (r * 256 + g + b / 256f) - 32768f

    /** Global pixel coordinates at zoom [z] (x right, y down). */
    fun px(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z) * TILE
    fun py(lat: Double, z: Int): Double {
        val s = sin(Math.toRadians(lat.coerceIn(-85.05, 85.05)))
        return (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * (1 shl z) * TILE
    }

    fun tilesFor(b: BBox, z: Int): List<Pair<Int, Int>> {
        val x0 = (px(b.west, z) / TILE).toInt(); val x1 = (px(b.east, z) / TILE).toInt()
        val y0 = (py(b.north, z) / TILE).toInt(); val y1 = (py(b.south, z) / TILE).toInt()
        val max = (1 shl z) - 1
        return (y0..y1).flatMap { y -> (x0..x1).map { x -> x.coerceIn(0, max) to y.coerceIn(0, max) } }.distinct()
    }

    /** Highest zoom (≤ [maxZ]) needing at most [maxTiles] tiles to cover [b]. */
    fun chooseZoom(b: BBox, maxTiles: Int = 12, maxZ: Int = 14): Int {
        for (z in maxZ downTo 6) if (tilesFor(b, z).size <= maxTiles) return z
        return 6
    }
}

/** Stitched elevation raster with bilinear sampling by latitude/longitude. */
class HeightField(
    val zoom: Int,
    private val originPx: Double, private val originPy: Double,
    private val width: Int, private val height: Int,
    private val data: FloatArray,
) {
    /** Elevation in metres, or null outside the stitched area. */
    fun sample(lat: Double, lon: Double): Double? {
        val x = Terrarium.px(lon, zoom) - originPx - 0.5
        val y = Terrarium.py(lat, zoom) - originPy - 0.5
        if (x < 0 || y < 0 || x > width - 1 || y > height - 1) return null
        val x0 = x.toInt().coerceAtMost(width - 2); val y0 = y.toInt().coerceAtMost(height - 2)
        val fx = (x - x0).toFloat(); val fy = (y - y0).toFloat()
        val a = data[y0 * width + x0]; val b = data[y0 * width + x0 + 1]
        val c = data[(y0 + 1) * width + x0]; val d = data[(y0 + 1) * width + x0 + 1]
        return ((a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy).toDouble()
    }

    /** Metres per pixel at [lat] — the true horizontal resolution of the data. */
    fun metersPerPixel(lat: Double) = 156543.03392 * cos(Math.toRadians(lat)) / (1 shl zoom)

    companion object {
        /** [tiles] maps (x, y) to 256*256 RGB pixels (0xRRGGBB, alpha ignored). Missing tiles are treated as sea level. */
        fun fromTiles(zoom: Int, tiles: Map<Pair<Int, Int>, IntArray>): HeightField {
            require(tiles.isNotEmpty()) { "aucune tuile" }
            val minX = tiles.keys.minOf { it.first }; val maxX = tiles.keys.maxOf { it.first }
            val minY = tiles.keys.minOf { it.second }; val maxY = tiles.keys.maxOf { it.second }
            val w = (maxX - minX + 1) * Terrarium.TILE; val h = (maxY - minY + 1) * Terrarium.TILE
            val data = FloatArray(w * h)
            for ((k, px) in tiles) {
                val ox = (k.first - minX) * Terrarium.TILE; val oy = (k.second - minY) * Terrarium.TILE
                for (j in 0 until Terrarium.TILE) for (i in 0 until Terrarium.TILE) {
                    val p = px[j * Terrarium.TILE + i]
                    data[(oy + j) * w + ox + i] = Terrarium.decode((p shr 16) and 255, (p shr 8) and 255, p and 255)
                }
            }
            return HeightField(zoom, minX.toDouble() * Terrarium.TILE, minY.toDouble() * Terrarium.TILE, w, h, data)
        }
    }
}
