package com.trackforge.core.osm

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.LatLon
import kotlinx.serialization.json.*
import kotlin.math.abs

/** A building footprint with a height. [heightKnown] is false when the height was *estimated* (nothing tagged in OSM). */
class Building(val id: Long, val footprint: List<LatLon>, val heightM: Double, val heightKnown: Boolean, val kind: String)

enum class AreaKind { WOOD, WATER }
class Area(val id: Long, val ring: List<LatLon>, val kind: AreaKind)

/** A mapped tree or street lamp. [heightKnown] false = default height used (nothing tagged). */
class PointFeature(val id: Long, val pos: LatLon, val heightM: Double, val heightKnown: Boolean)

class OsmFeatures(
    val buildings: List<Building>, val areas: List<Area>,
    val trees: List<PointFeature> = emptyList(), val lamps: List<PointFeature> = emptyList(),
) {
    val knownHeightCount get() = buildings.count { it.heightKnown }
}

/**
 * Buildings, woods and water from Overpass `out geom` JSON (closed ways only).
 * Not handled: multipolygon *relations* (big lakes, large forests, buildings with courtyards) — they are simply absent.
 */
object Features {
    const val DEFAULT_HEIGHT_M = 6.0
    const val LEVEL_HEIGHT_M = 3.0
    const val DEFAULT_TREE_M = 8.0
    const val DEFAULT_LAMP_M = 5.0

    fun buildQuery(b: BBox, timeoutS: Int = 45): String {
        val bb = "${b.south},${b.west},${b.north},${b.east}"
        return "[out:json][timeout:$timeoutS];\n(\n" +
            "way[\"building\"]($bb);\n" +
            "way[\"natural\"~\"^(water|wood)\$\"]($bb);\n" +
            "way[\"landuse\"=\"forest\"]($bb);\n" +
            "way[\"waterway\"=\"riverbank\"]($bb);\n" +
            "node[\"natural\"=\"tree\"]($bb);\n" +
            "node[\"highway\"=\"street_lamp\"]($bb);\n" +
            ");\nout geom;"
    }

    /** "12", "12.5", "12 m", "12,5 m" → metres; feet/other units and junk → null (never guessed). */
    fun parseLength(s: String?): Double? {
        if (s == null) return null
        val t = s.trim().lowercase().replace(',', '.')
        val m = Regex("""^(\d+(?:\.\d+)?)\s*(m|meter|meters|metre|metres)?$""").find(t) ?: return null
        return m.groupValues[1].toDoubleOrNull()?.takeIf { it in 0.5..900.0 }
    }

    fun parse(json: String, maxBuildings: Int = Int.MAX_VALUE): OsmFeatures {
        val root = Json.parseToJsonElement(json).jsonObject
        val buildings = ArrayList<Building>(); val areas = ArrayList<Area>(); val trees = ArrayList<PointFeature>(); val lamps = ArrayList<PointFeature>()
        for (el in root["elements"]?.jsonArray ?: return OsmFeatures(emptyList(), emptyList())) {
            val o = el.jsonObject
            if (o["type"]?.jsonPrimitive?.content == "node") {
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: continue
                val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: continue; val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: continue
                val tags = o["tags"]?.jsonObject?.mapValues { (it.value as? JsonPrimitive)?.content ?: "" } ?: continue
                val h = parseLength(tags["height"])
                when {
                    tags["natural"] == "tree" -> trees.add(PointFeature(id, LatLon(lat, lon), h?.takeIf { it <= 60 } ?: DEFAULT_TREE_M, h != null && h <= 60))
                    tags["highway"] == "street_lamp" -> lamps.add(PointFeature(id, LatLon(lat, lon), h?.takeIf { it <= 25 } ?: DEFAULT_LAMP_M, h != null && h <= 25))
                }
                continue
            }
            if (o["type"]?.jsonPrimitive?.content != "way") continue
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: continue
            val tags = o["tags"]?.jsonObject?.mapValues { (it.value as? JsonPrimitive)?.content ?: "" } ?: continue
            val ring = (o["geometry"] as? JsonArray)?.mapNotNull { g -> (g as? JsonObject)?.let { LatLon(it["lat"]!!.jsonPrimitive.double, it["lon"]!!.jsonPrimitive.double) } } ?: continue
            if (ring.size < 4 || ring.first() != ring.last()) continue
            val open = ring.dropLast(1)
            if (open.size < 3) continue
            when {
                tags["building"] != null && tags["building"] != "no" -> {
                    if (tags["building:part"] != null && tags["building"] == null) continue
                    val h = parseLength(tags["height"]) ?: parseLength(tags["building:height"])
                    val levels = tags["building:levels"]?.toDoubleOrNull()?.takeIf { it in 1.0..200.0 }
                    val roof = parseLength(tags["roof:height"]) ?: 0.0
                    val (height, known) = when {
                        h != null -> h to true
                        levels != null -> (levels * LEVEL_HEIGHT_M + roof) to true
                        else -> DEFAULT_HEIGHT_M to false
                    }
                    buildings.add(Building(id, open, height, known, tags["building"]!!))
                }
                tags["natural"] == "water" || tags["waterway"] == "riverbank" -> areas.add(Area(id, open, AreaKind.WATER))
                tags["natural"] == "wood" || tags["landuse"] == "forest" -> areas.add(Area(id, open, AreaKind.WOOD))
            }
        }
        return OsmFeatures(if (buildings.size > maxBuildings) buildings.take(maxBuildings) else buildings, areas, trees, lamps)
    }

    fun merge(parts: List<OsmFeatures>): OsmFeatures {
        val b = LinkedHashMap<Long, Building>(); val a = LinkedHashMap<Long, Area>(); val t = LinkedHashMap<Long, PointFeature>(); val l = LinkedHashMap<Long, PointFeature>()
        parts.forEach { p ->
            p.buildings.forEach { b.putIfAbsent(it.id, it) }; p.areas.forEach { a.putIfAbsent(it.id, it) }
            p.trees.forEach { t.putIfAbsent(it.id, it) }; p.lamps.forEach { l.putIfAbsent(it.id, it) }
        }
        return OsmFeatures(b.values.toList(), a.values.toList(), t.values.toList(), l.values.toList())
    }
}

/** Polygon helpers in a local metric frame. */
object Poly {
    fun area2(r: List<Pair<Double, Double>>): Double { var s = 0.0; for (i in r.indices) { val a = r[i]; val b = r[(i + 1) % r.size]; s += a.first * b.second - b.first * a.second }; return s }

    fun contains(r: List<Pair<Double, Double>>, x: Double, y: Double): Boolean {
        var inside = false; var j = r.size - 1
        for (i in r.indices) {
            val a = r[i]; val b = r[j]
            if ((a.second > y) != (b.second > y) && x < (b.first - a.first) * (y - a.second) / (b.second - a.second) + a.first) inside = !inside
            j = i
        }
        return inside
    }

    /** Ear clipping of a simple polygon (any winding). Returns index triples into [r]; falls back to a fan if the shape is degenerate. */
    fun triangulate(r: List<Pair<Double, Double>>): List<IntArray> {
        val n = r.size
        if (n < 3) return emptyList()
        val idx = (0 until n).toMutableList()
        if (area2(r) < 0) idx.reverse()   // make counter-clockwise
        val out = ArrayList<IntArray>()
        fun cross(a: Int, b: Int, c: Int) = (r[b].first - r[a].first) * (r[c].second - r[a].second) - (r[b].second - r[a].second) * (r[c].first - r[a].first)
        fun inTri(p: Int, a: Int, b: Int, c: Int): Boolean {
            val d1 = cross(a, b, p); val d2 = cross(b, c, p); val d3 = cross(c, a, p)
            return d1 >= 0 && d2 >= 0 && d3 >= 0
        }
        var guard = 0
        while (idx.size > 3 && guard++ < n * n) {
            var clipped = false
            for (k in idx.indices) {
                val a = idx[(k + idx.size - 1) % idx.size]; val b = idx[k]; val c = idx[(k + 1) % idx.size]
                if (cross(a, b, c) <= 1e-9) continue
                if (idx.any { it != a && it != b && it != c && inTri(it, a, b, c) && r[it] != r[a] && r[it] != r[b] && r[it] != r[c] }) continue
                out.add(intArrayOf(a, b, c)); idx.removeAt(k); clipped = true; break
            }
            if (!clipped) { for (k in 1 until idx.size - 1) out.add(intArrayOf(idx[0], idx[k], idx[k + 1])); return out }
        }
        if (idx.size == 3) out.add(intArrayOf(idx[0], idx[1], idx[2]))
        return out
    }

    fun absArea(r: List<Pair<Double, Double>>) = abs(area2(r)) / 2
}
