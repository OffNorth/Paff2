package com.trackforge.core.osm

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.LatLon
import kotlinx.serialization.json.*

data class RoadWay(
    val id: Long,
    val tags: Map<String, String>,
    val nodeIds: List<Long>,
    val geometry: List<LatLon>,
) {
    val highway get() = tags["highway"] ?: ""
    val name get() = tags["name"]
    val ref get() = tags["ref"]
    val surface get() = tags["surface"]
    val isRoundabout get() = tags["junction"] == "roundabout" || tags["junction"] == "circular"
    val maxspeedKmh: Int? get() = tags["maxspeed"]?.takeWhile { it.isDigit() }?.toIntOrNull()

    /** true when drivable only in way direction. */
    val onewayForward get() = tags["oneway"] in setOf("yes", "true", "1") || isRoundabout ||
        (tags["oneway"] == null && tags["highway"] == "motorway")
    val onewayBackward get() = tags["oneway"] == "-1" || tags["oneway"] == "reverse"
}

object Overpass {
    /** Overpass endpoints, tried in order. Public instances are rate-limited: use your own for heavy use. */
    val DEFAULT_ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.osm.ch/api/interpreter",
        "https://overpass.openstreetmap.fr/api/interpreter",
    )

    /** Largest area requested in a single Overpass query: bigger zones are split into tiles. */
    const val MAX_TILE_KM2 = 5.0

    /** Splits [b] into a grid of tiles of at most ~[maxKm2] km² each (row-major order). */
    fun tiles(b: BBox, maxKm2: Double = MAX_TILE_KM2): List<BBox> {
        val n = Math.ceil(Math.sqrt(b.areaKm2 / maxKm2)).toInt().coerceAtLeast(1)
        val out = ArrayList<BBox>(n * n)
        val dLat = (b.north - b.south) / n; val dLon = (b.east - b.west) / n
        for (r in 0 until n) for (c in 0 until n)
            out.add(BBox(b.south + r * dLat, b.west + c * dLon, b.south + (r + 1) * dLat, b.west + (c + 1) * dLon))
        return out
    }

    /**
     * Returns a human-readable reason when [body] is not a usable Overpass answer (HTML error page,
     * rate limit, runtime error / timeout remark), or null when it looks fine.
     */
    fun describeError(body: String): String? {
        val t = body.trim()
        if (t.startsWith("{")) {
            val remark = runCatching { Json.parseToJsonElement(t).jsonObject["remark"]?.jsonPrimitive?.content }.getOrNull()
            return if (remark != null && remark.contains("error", ignoreCase = true)) "Overpass : ${remark.take(160)}" else null
        }
        val plain = t.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim()
        val low = plain.lowercase()
        return when {
            "rate_limited" in low || "too many requests" in low || "rate limit" in low -> "Overpass : limite de débit atteinte, serveur saturé"
            Regex("time-?out|timed out").containsMatchIn(low) -> "Overpass : délai dépassé côté serveur"
            plain.isEmpty() -> "Overpass : réponse vide"
            else -> "Overpass : ${plain.take(160)}"
        }
    }

    /** Largest searchable area (km²) – protects the public servers. */
    const val MAX_AREA_KM2 = 60.0

    fun buildQuery(bbox: BBox, classes: Set<RoadClass>, timeoutS: Int = 60): String {
        val set = classes.joinToString("|") { it.osm + "|" + it.osm + "_link" }
        val b = "${bbox.south},${bbox.west},${bbox.north},${bbox.east}"
        return "[out:json][timeout:$timeoutS];\n" +
            "way[\"highway\"~\"^($set)\$\"][\"area\"!=\"yes\"][\"access\"!~\"^(no|private)\$\"]($b);\n" +
            "out geom;"
    }

    /** Parses an Overpass `out geom` JSON response into drivable ways. */
    fun parse(json: String, allowed: Set<RoadClass> = RoadClass.entries.toSet()): List<RoadWay> {
        val root = Json.parseToJsonElement(json).jsonObject
        val elements = root["elements"]?.jsonArray ?: return emptyList()
        val out = ArrayList<RoadWay>(elements.size)
        for (el in elements) {
            val o = el.jsonObject
            if (o["type"]?.jsonPrimitive?.content != "way") continue
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: continue
            val tags = o["tags"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: continue
            if (!RoadFilter.isDrivable(tags, allowed)) continue
            val nodes = o["nodes"]?.jsonArray?.map { it.jsonPrimitive.long } ?: continue
            val geomEl = o["geometry"]?.jsonArray ?: continue
            if (geomEl.size != nodes.size) continue
            var ok = true
            val geom = ArrayList<LatLon>(geomEl.size)
            for (g in geomEl) {
                if (g is JsonNull) { ok = false; break }
                val go = g.jsonObject
                geom.add(LatLon(go["lat"]!!.jsonPrimitive.double, go["lon"]!!.jsonPrimitive.double))
            }
            if (!ok || geom.size < 2) continue
            out.add(RoadWay(id, tags, nodes, geom))
        }
        return out
    }
}
