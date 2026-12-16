package com.trackforge.app.data

import android.graphics.BitmapFactory
import com.trackforge.core.geo.BBox
import com.trackforge.core.terrain.HeightField
import com.trackforge.core.terrain.Terrarium
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Elevation tiles (Terrarium) with a persistent disk cache, so 3D / heightmap / offline zones work without network once downloaded. */
class DemRepo(private val dir: File, private val prefs: Prefs) {
    init { dir.mkdirs() }

    private fun template() = prefs.demUrl.ifBlank { Terrarium.URL }
    private fun file(z: Int, x: Int, y: Int) = File(dir, "${template().hashCode().toUInt()}_${z}_${x}_$y.png")

    private suspend fun tilePixels(z: Int, x: Int, y: Int): Pair<IntArray, Boolean> {
        val f = file(z, x, y)
        var fromNet = false
        if (!f.exists() || f.length() == 0L) {
            var last: Exception? = null
            for (attempt in 0 until 3) {
                try {
                    val bytes = Http.bytes(template().replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"))
                    f.writeBytes(bytes); fromNet = true; last = null; break
                } catch (e: Exception) { last = e; delay(600L * (attempt + 1)) }
            }
            last?.let { throw it }
        }
        val bmp = BitmapFactory.decodeFile(f.path) ?: run { f.delete(); throw IllegalStateException("tuile illisible") }
        val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height); bmp.recycle()
        if (px.size != Terrarium.TILE * Terrarium.TILE) { f.delete(); throw IllegalStateException("tuile de taille inattendue") }
        return px to fromNet
    }

    /** Real elevation field covering [area]; refuses (throws) if any tile is missing instead of inventing relief. */
    suspend fun field(area: BBox, maxTiles: Int = 12, onProgress: (String) -> Unit = {}): HeightField = withContext(Dispatchers.IO) {
        val z = Terrarium.chooseZoom(area, maxTiles)
        val list = Terrarium.tilesFor(area, z)
        val tiles = HashMap<Pair<Int, Int>, IntArray>()
        for ((i, t) in list.withIndex()) {
            onProgress("Relief : tuile ${i + 1}/${list.size}…")
            tiles[t] = tilePixels(z, t.first, t.second).first
        }
        HeightField.fromTiles(z, tiles)
    }

    /** Downloads (and keeps) the tiles for [area] at the zooms the 3D view / heightmap may ask for. Returns the number of tiles stored. */
    suspend fun prefetch(area: BBox, onProgress: (String) -> Unit = {}): Int = withContext(Dispatchers.IO) {
        val zooms = (11..14).filter { Terrarium.tilesFor(area, it).size <= 60 }.takeLast(2).ifEmpty { listOf(Terrarium.chooseZoom(area, 60)) }
        val all = zooms.flatMap { z -> Terrarium.tilesFor(area, z).map { Triple(z, it.first, it.second) } }
        var done = 0
        for ((z, x, y) in all) {
            onProgress("Relief hors ligne : ${done + 1}/${all.size}")
            tilePixels(z, x, y); done++
        }
        done
    }

    fun sizeBytes() = dir.listFiles()?.sumOf { it.length() } ?: 0L
    fun clear() { dir.listFiles()?.forEach { it.delete() } }
}
