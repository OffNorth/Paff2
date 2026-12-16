package com.trackforge.core

import com.trackforge.core.analysis.TrackAnalyzer
import com.trackforge.core.export.*
import com.trackforge.core.generator.*
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.io.Importers
import com.trackforge.core.model.Circuit
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*

/** Large randomized / property-based back-tests (deterministic seeds). */
class StressTests {
    private val loc = Geo.Local(TestNetworks.ORIGIN)
    private fun xy(x: Double, y: Double) = loc.toLatLon(x, y)

    @Test fun generatorInvariantsAcrossTypesSeedsAndNetworks() {
        var total = 0
        for (n in listOf(5, 7, 9)) {
            val graph = TestNetworks.grid(n)
            val mid = (n - 1) * 200.0
            for (type in CircuitType.entries) for (seed in 1..4) {
                val p = GeneratorParams(center = xy(mid, mid), radiusM = 3000.0, minLengthM = 2500.0, maxLengthM = 7000.0, type = type, maxResults = 5, seed = seed.toLong(), timeBudgetMs = 4000)
                val found = Generator(graph).generate(p)
                for (c in found) {
                    total++
                    assertEquals(c.arcs.first().start, c.arcs.last().end, "closed ($type n=$n seed=$seed)")
                    c.arcs.zipWithNext().forEach { (a, b) -> assertEquals(a.end, b.start, "chained") }
                    assertTrue(c.arcs.all { it.legal }, "oneway respected")
                    assertEquals(c.arcs.size, c.arcs.map { it.edge.id }.toSet().size, "no repeated section")
                    assertTrue(c.lengthM in p.minLengthM - 1..p.maxLengthM + 1)
                    assertTrue(c.score in 0.0..100.0 && c.score.isFinite())
                    assertTrue(c.points.zipWithNext().all { (a, b) -> Geo.distance(a, b) < 300 }, "no artificial jump between points")
                    assertTrue(c.points.all { Geo.distance(p.center, it) <= p.radiusM + 1 })
                    assertTrue(c.arcs.none { it.edge.wayId == 9005L }, "bridge never used")
                    assertTrue(c.stats.lengthM.isFinite())
                }
            }
        }
        assertTrue(total > 40, "generated only $total candidates")
        println("generator stress: $total candidates validated")
    }

    @Test fun analyzerNeverCrashesOnRandomShapes() {
        val rnd = Random(42)
        repeat(400) { k ->
            val n = rnd.nextInt(2, 300)
            var x = 0.0; var y = 0.0; var h = rnd.nextDouble() * 6.28
            val pts = ArrayList<LatLon>()
            repeat(n) {
                h += rnd.nextDouble(-1.2, 1.2) * (if (rnd.nextInt(10) == 0) 3.0 else 0.3)
                val step = if (rnd.nextInt(15) == 0) 0.0 else rnd.nextDouble(0.5, 60.0)   // includes duplicate points
                x += cos(h) * step; y += sin(h) * step; pts.add(xy(x, y))
            }
            val ele = if (k % 3 == 0) null else pts.map { if (rnd.nextInt(7) == 0) null else 100 + rnd.nextDouble() * 50 }
            val closed = k % 2 == 0
            val s = TrackAnalyzer.analyze(pts, closed, ele)
            assertTrue(s.lengthM.isFinite() && s.lengthM >= 0, "length $k")
            s.corners.forEach { assertTrue(it.minRadius.isFinite() && it.minRadius > 0, "radius") }
            s.elevation?.let { assertTrue(it.gainM >= 0 && it.lossM >= 0 && it.minM <= it.maxM) }
        }
    }

    @Test fun exportersProduceWellFormedFilesForRandomCircuits() {
        val rnd = Random(7)
        repeat(60) { k ->
            val n = rnd.nextInt(4, 150)
            var x = 0.0; var y = 0.0; var h = 0.0
            val pts = (0 until n).map { h += rnd.nextDouble(-0.5, 0.5); x += cos(h) * 25; y += sin(h) * 25; xy(x, y) }
            val ele = if (k % 2 == 0) pts.indices.map { 200.0 + 30 * sin(it / 9.0) } else null
            val name = listOf("Tracé <1> & \"co\"", "Éàç ñ 日本", "a'b", "x".repeat(200))[k % 4]
            val c = Circuit("id$k", name, 1L, 1L, pts, k % 2 == 1, "EDITOR", elevations = ele)
            val gpx = GpxExporter.export(c)
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.byteInputStream())
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(KmlExporter.export(c).byteInputStream())
            kotlinx.serialization.json.Json.parseToJsonElement(GeoJsonExporter.export(c))
            val back = Importers.fromGpx(gpx)
            assertEquals(c.points.size, back.points.size)
            assertTrue(Geo.distance(c.points[0], back.points[0]) < 0.5)
            val files = BeamNgExporter.export(c)
            assertTrue(files.keys.any { it.endsWith("manifest.json") || it.contains("manifest") })
            assertTrue(files.values.all { it.isNotEmpty() })
            assertTrue(files.keys.all { !it.contains("..") && !it.startsWith("/") }, "zip-slip safe names")
            assertTrue(String(files.entries.first { it.key.contains("manifest") }.value).contains("INTERMEDIATE"))
        }
    }

    @Test fun geometryHelpersAreConsistent() {
        val rnd = Random(3)
        repeat(2000) {
            val a = LatLon(rnd.nextDouble(-60.0, 60.0), rnd.nextDouble(-179.0, 179.0))
            val d = rnd.nextDouble(1.0, 20000.0); val b = rnd.nextDouble(0.0, 360.0)
            val p = Geo.destination(a, b, d)
            assertEquals(d, Geo.distance(a, p), d * 1e-6 + 1e-6)
        }
    }
}
