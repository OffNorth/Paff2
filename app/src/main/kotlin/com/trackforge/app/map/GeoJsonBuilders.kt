package com.trackforge.app.map

import com.trackforge.core.generator.Candidate
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.RoadGraph
import com.trackforge.core.osm.RoadClass
import java.util.Locale

/** Small hand-rolled GeoJSON writers (fast for tens of thousands of vertices). */
object GeoJsonBuilders {
    const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

    private fun c(p: LatLon) = String.format(Locale.US, "[%.6f,%.6f]", p.lon, p.lat)
    private fun coords(pts: List<LatLon>) = pts.joinToString(",", "[", "]") { c(it) }
    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
    private fun fc(features: List<String>) = features.joinToString(",", "{\"type\":\"FeatureCollection\",\"features\":[", "]}")
    private fun line(pts: List<LatLon>, props: String) = "{\"type\":\"Feature\",\"properties\":{$props},\"geometry\":{\"type\":\"LineString\",\"coordinates\":${coords(pts)}}}"
    private fun point(p: LatLon, props: String) = "{\"type\":\"Feature\",\"properties\":{$props},\"geometry\":{\"type\":\"Point\",\"coordinates\":${c(p)}}}"

    fun roads(g: RoadGraph): String = fc(g.edges.map { e ->
        val cls = RoadClass.fromOsm(e.highway)?.osm ?: "residential"
        line(e.geometry, "\"cls\":\"$cls\",\"id\":${e.id}")
    })

    fun track(points: List<LatLon>, closed: Boolean): String =
        if (points.size < 2) EMPTY else fc(listOf(line(if (closed) points + points.first() else points, "")))

    fun candidates(list: List<Candidate>, selected: Int): String =
        fc(list.mapIndexed { i, cand -> line(cand.points + cand.points.first(), "\"sel\":${if (i == selected) 1 else 0}") })

    fun vertices(points: List<LatLon>, selected: Int): String =
        fc(points.mapIndexed { i, p -> point(p, "\"sel\":${if (i == selected) 1 else 0}") })

    fun marks(items: List<Triple<String, LatLon, String>>): String =
        fc(items.map { (kind, p, label) -> point(p, "\"kind\":\"$kind\",\"label\":\"${esc(label)}\"") })

    fun measure(pts: List<LatLon>): String {
        val f = ArrayList<String>()
        if (pts.size >= 2) f.add(line(pts, ""))
        pts.forEach { f.add(point(it, "")) }
        return fc(f)
    }

    fun me(p: LatLon?): String = if (p == null) EMPTY else fc(listOf(point(p, "")))
}
