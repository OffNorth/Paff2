package com.trackforge.core.io

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.Circuit
import com.trackforge.core.model.CircuitSource
import kotlinx.serialization.json.*
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

object Importers {
    private const val CLOSE_TOL_M = 20.0

    private fun build(name: String, pts: List<LatLon>, ele: List<Double?>?, source: CircuitSource): Circuit {
        require(pts.size >= 3) { "Le fichier contient moins de 3 points" }
        val closed = Geo.distance(pts.first(), pts.last()) <= CLOSE_TOL_M && pts.size > 3
        val p = if (closed) pts.dropLast(1) else pts
        val e = ele?.let { if (it.all { v -> v == null }) null else if (closed) it.dropLast(1) else it }
        val now = System.currentTimeMillis()
        return Circuit(UUID.randomUUID().toString(), name, now, now, p, closed, source.name, elevations = e)
    }

    fun fromGpx(xml: String, fallbackName: String = "GPX importé"): Circuit {
        val f = DocumentBuilderFactory.newInstance()
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        f.isNamespaceAware = false
        val doc = f.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        var nodes = doc.getElementsByTagName("trkpt")
        if (nodes.length == 0) nodes = doc.getElementsByTagName("rtept")
        require(nodes.length > 0) { "Aucun point de trace (trkpt/rtept) trouvé" }
        val pts = ArrayList<LatLon>(); val ele = ArrayList<Double?>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val lat = el.getAttribute("lat").toDoubleOrNull() ?: continue
            val lon = el.getAttribute("lon").toDoubleOrNull() ?: continue
            pts.add(LatLon(lat, lon))
            ele.add(el.getElementsByTagName("ele").item(0)?.textContent?.trim()?.toDoubleOrNull())
        }
        val name = doc.getElementsByTagName("name").item(0)?.textContent?.trim()?.ifEmpty { null } ?: fallbackName
        return build(name, pts, ele, CircuitSource.IMPORT)
    }

    fun fromGeoJson(text: String, fallbackName: String = "GeoJSON importé"): Circuit {
        val root = Json.parseToJsonElement(text).jsonObject
        class Line(val coords: JsonArray, val name: String?, val centerline: Boolean)
        val lines = ArrayList<Line>()
        fun addGeom(g: JsonObject, props: JsonObject?) {
            val nm = props?.get("name")?.jsonPrimitive?.contentOrNull
            val cl = props?.get("kind")?.jsonPrimitive?.contentOrNull == "centerline"
            when (g["type"]?.jsonPrimitive?.content) {
                "LineString" -> lines.add(Line(g["coordinates"]!!.jsonArray, nm, cl))
                "MultiLineString" -> g["coordinates"]!!.jsonArray.forEach { lines.add(Line(it.jsonArray, nm, cl)) }
            }
        }
        fun walk(o: JsonObject) {
            when (o["type"]?.jsonPrimitive?.content) {
                "FeatureCollection" -> o["features"]?.jsonArray?.forEach { walk(it.jsonObject) }
                "Feature" -> o["geometry"]?.takeIf { it !is JsonNull }?.jsonObject?.let { addGeom(it, o["properties"]?.takeIf { p -> p !is JsonNull }?.jsonObject) }
                else -> addGeom(o, null)
            }
        }
        walk(root)
        require(lines.isNotEmpty()) { "Aucune LineString dans le GeoJSON" }
        val chosen = lines.firstOrNull { it.centerline } ?: lines.maxBy { it.coords.size }
        val pts = ArrayList<LatLon>(); val ele = ArrayList<Double?>()
        for (c in chosen.coords) {
            val a = c.jsonArray
            pts.add(LatLon(a[1].jsonPrimitive.double, a[0].jsonPrimitive.double))
            ele.add(a.getOrNull(2)?.jsonPrimitive?.doubleOrNull)
        }
        val name = chosen.name ?: root["name"]?.jsonPrimitive?.contentOrNull ?: fallbackName
        return build(name, pts, ele, CircuitSource.IMPORT)
    }

    /** Detects the format from the content. */
    fun auto(text: String, fallbackName: String): Circuit =
        if (text.trimStart().startsWith("{")) fromGeoJson(text, fallbackName) else fromGpx(text, fallbackName)
}
