package com.trackforge.app

import com.trackforge.app.map.GeoJsonBuilders
import com.trackforge.app.map.MapIds
import com.trackforge.app.map.MapStyle
import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.Demo
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MapJsonTest {
    private val tiles = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"

    @Test fun styleIsConsistent() {
        for ((sat, dem, light) in listOf(Triple(false, false, false), Triple(true, false, false), Triple(true, true, false), Triple(false, false, true))) {
            val json = Json.parseToJsonElement(MapStyle.build(tiles, "https://example.org/sat/{z}/{x}/{y}.jpg", if (dem) "https://example.org/dem/{z}/{x}/{y}.png" else "", sat, dem, light)).jsonObject
            val sources = json["sources"]!!.jsonObject.keys
            val layers = json["layers"]!!.jsonArray.map { it.jsonObject }
            assertEquals(layers.size, layers.map { it["id"]!!.jsonPrimitive.content }.toSet().size)
            for (l in layers) l["source"]?.jsonPrimitive?.content?.let { assertTrue("missing source $it", it in sources) }
            for (id in MapIds.SOURCES) assertTrue(id in sources)
            File("build/style-${sat}-${dem}${if (light) "-light" else ""}.json").apply { parentFile.mkdirs() }.writeText(json.toString())
        }
    }

    @Test fun geoJsonValid() {
        val c = Demo.all()[1]
        for (s in listOf(GeoJsonBuilders.track(c.points, true), GeoJsonBuilders.vertices(c.points.take(5), 2),
            GeoJsonBuilders.marks(listOf(Triple("start_finish", c.points[0], "D\"é\"part"))),
            GeoJsonBuilders.measure(listOf(LatLon(1.0, 2.0), LatLon(1.1, 2.1))), GeoJsonBuilders.me(LatLon(1.0, 2.0)), GeoJsonBuilders.EMPTY)) {
            val o = Json.parseToJsonElement(s).jsonObject
            assertEquals("FeatureCollection", o["type"]!!.jsonPrimitive.content)
        }
    }
}
