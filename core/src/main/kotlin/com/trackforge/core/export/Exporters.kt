package com.trackforge.core.export

import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.Locale

private fun f(d: Double) = String.format(Locale.US, "%.7f", d)
private fun f1(d: Double) = String.format(Locale.US, "%.1f", d)
internal fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

internal val prettyJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }
internal val compactJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

private fun eleOrNull(c: Circuit): List<Double?>? {
    val e = c.elevationsForExport() ?: return null
    return if (e.all { it != null }) e else null
}

object GpxExporter {
    fun export(c: Circuit): String {
        val pts = c.pathForExport()
        val ele = eleOrNull(c)
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"TrackForge\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:tf=\"https://trackforge.app/gpx/1\">\n")
        sb.append("  <metadata><name>${esc(c.name)}</name><desc>${esc(c.notes)}</desc><time>${Instant.ofEpochMilli(c.updatedAt)}</time></metadata>\n")
        for (m in TrackGeometry.markers(c)) {
            sb.append("  <wpt lat=\"${f(m.pos.lat)}\" lon=\"${f(m.pos.lon)}\"><name>${esc(m.label)}</name><sym>${if (m.kind == "start_finish") "Flag, Green" else "Waypoint"}</sym></wpt>\n")
        }
        sb.append("  <trk>\n    <name>${esc(c.name)}</name>\n    <trkseg>\n")
        pts.forEachIndexed { i, p ->
            sb.append("      <trkpt lat=\"${f(p.lat)}\" lon=\"${f(p.lon)}\">")
            if (ele != null) sb.append("<ele>${f1(ele[i]!!)}</ele>")
            sb.append("</trkpt>\n")
        }
        sb.append("    </trkseg>\n  </trk>\n")
        val cfg = c.config
        sb.append("  <extensions><tf:circuit closed=\"${c.closed}\" source=\"${esc(c.source)}\" trackWidth=\"${cfg.trackWidth}\" shoulderWidth=\"${cfg.shoulderWidth}\" ")
        sb.append("kerbs=\"${cfg.kerbs}\" runoffWidth=\"${cfg.runoffWidth}\" barriers=\"${cfg.barriers}\" startFinishDist=\"${cfg.startFinishDist}\" elevation=\"${if (ele != null) "available" else "unavailable"}\"/></extensions>\n")
        sb.append("</gpx>\n")
        return sb.toString()
    }
}

object GeoJsonExporter {
    private fun coord(p: LatLon, e: Double?) = buildJsonArray { add(p.lon); add(p.lat); if (e != null) add(e) }
    private fun line(pts: List<LatLon>, ele: List<Double?>? = null) = buildJsonObject {
        put("type", "LineString")
        put("coordinates", buildJsonArray { pts.forEachIndexed { i, p -> add(coord(p, ele?.get(i))) } })
    }
    private fun feature(geom: JsonObject, props: JsonObject) = buildJsonObject {
        put("type", "Feature"); put("geometry", geom); put("properties", props)
    }

    fun toJson(c: Circuit): JsonObject {
        val pts = c.pathForExport()
        val ele = eleOrNull(c)
        val stats = c.stats()
        val features = buildJsonArray {
            add(feature(line(pts, ele), buildJsonObject {
                put("kind", "centerline"); put("name", c.name); put("closed", c.closed); put("source", c.source)
                put("lengthM", Math.round(stats.lengthM * 10) / 10.0)
                put("corners", stats.cornerCount); put("hairpins", stats.hairpinCount)
                put("fastCorners", stats.fastCornerCount); put("straights", stats.straightCount)
                put("longestStraightM", Math.round(stats.longestStraightM * 10) / 10.0)
                put("difficulty", stats.difficulty); put("difficultyLabel", stats.difficultyLabel)
                stats.elevation?.let { put("elevationGainM", Math.round(it.gainM * 10) / 10.0); put("elevationLossM", Math.round(it.lossM * 10) / 10.0) }
                put("elevation", if (ele != null) "available" else "unavailable")
                put("manuallyEdited", c.manuallyEdited)
                put("config", compactJson.encodeToJsonElement(TrackConfig.serializer(), c.config))
                put("wayIds", buildJsonArray { c.wayIds.forEach { add(it) } })
            }))
            val half = c.config.trackWidth / 2 + c.config.shoulderWidth
            if (pts.size >= 3) {
                val ring = TrackGeometry.ribbon(c.orderedPoints(), c.closed, half)
                add(feature(buildJsonObject {
                    put("type", "Polygon")
                    put("coordinates", buildJsonArray { add(buildJsonArray { ring.forEach { add(coord(it, null)) } }) })
                }, buildJsonObject { put("kind", "surface"); put("trackWidth", c.config.trackWidth); put("shoulderWidth", c.config.shoulderWidth); put("kerbs", c.config.kerbs.name) }))
            }
            TrackGeometry.barrierLines(c)?.let { (l, r) ->
                add(feature(line(l), buildJsonObject { put("kind", "barrier"); put("side", "left"); put("type", c.config.barriers.name) }))
                add(feature(line(r), buildJsonObject { put("kind", "barrier"); put("side", "right"); put("type", c.config.barriers.name) }))
            }
            TrackGeometry.pitLane(c)?.let { add(feature(line(it), buildJsonObject { put("kind", "pit_lane") })) }
            for (m in TrackGeometry.markers(c)) {
                add(feature(buildJsonObject { put("type", "Point"); put("coordinates", coord(m.pos, null)) },
                    buildJsonObject { put("kind", m.kind); put("label", m.label); put("distanceM", m.dist) }))
            }
        }
        return buildJsonObject {
            put("type", "FeatureCollection")
            put("name", c.name)
            put("generator", "TrackForge")
            put("features", features)
        }
    }

    fun export(c: Circuit): String = prettyJson.encodeToString(JsonObject.serializer(), toJson(c))
}

object KmlExporter {
    private fun coords(pts: List<LatLon>, ele: List<Double?>?) =
        pts.mapIndexed { i, p -> "${f(p.lon)},${f(p.lat)},${ele?.get(i)?.let { f1(it) } ?: "0"}" }.joinToString(" ")

    fun export(c: Circuit): String {
        val pts = c.pathForExport()
        val ele = eleOrNull(c)
        val stats = c.stats()
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        sb.append("  <name>${esc(c.name)}</name>\n")
        sb.append("  <Style id=\"track\"><LineStyle><color>ff0080ff</color><width>4</width></LineStyle></Style>\n")
        sb.append("  <Style id=\"surface\"><LineStyle><color>ff555555</color></LineStyle><PolyStyle><color>7f333333</color></PolyStyle></Style>\n")
        sb.append("  <Style id=\"barrier\"><LineStyle><color>ff00ffff</color><width>2</width></LineStyle></Style>\n")
        sb.append("  <Placemark><name>${esc(c.name)}</name><styleUrl>#track</styleUrl>\n    <ExtendedData>\n")
        fun d(k: String, v: Any) = sb.append("      <Data name=\"$k\"><value>${esc(v.toString())}</value></Data>\n")
        d("lengthKm", String.format(Locale.US, "%.3f", stats.lengthKm)); d("closed", c.closed); d("corners", stats.cornerCount)
        d("hairpins", stats.hairpinCount); d("difficulty", stats.difficultyLabel); d("source", c.source)
        d("trackWidth", c.config.trackWidth); d("elevation", if (ele != null) "available" else "unavailable")
        sb.append("    </ExtendedData>\n    <LineString><tessellate>1</tessellate><altitudeMode>${if (ele != null) "absolute" else "clampToGround"}</altitudeMode><coordinates>${coords(pts, ele)}</coordinates></LineString>\n  </Placemark>\n")
        if (pts.size >= 3) {
            val ring = TrackGeometry.ribbon(c.orderedPoints(), c.closed, c.config.trackWidth / 2 + c.config.shoulderWidth)
            sb.append("  <Placemark><name>Surface</name><styleUrl>#surface</styleUrl><Polygon><outerBoundaryIs><LinearRing><coordinates>${coords(ring, null)}</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>\n")
        }
        TrackGeometry.barrierLines(c)?.let { (l, r) ->
            sb.append("  <Placemark><name>Barrières gauche</name><styleUrl>#barrier</styleUrl><LineString><coordinates>${coords(l, null)}</coordinates></LineString></Placemark>\n")
            sb.append("  <Placemark><name>Barrières droite</name><styleUrl>#barrier</styleUrl><LineString><coordinates>${coords(r, null)}</coordinates></LineString></Placemark>\n")
        }
        for (m in TrackGeometry.markers(c))
            sb.append("  <Placemark><name>${esc(m.label)}</name><Point><coordinates>${f(m.pos.lon)},${f(m.pos.lat)},0</coordinates></Point></Placemark>\n")
        sb.append("</Document>\n</kml>\n")
        return sb.toString()
    }
}
