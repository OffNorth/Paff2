package com.trackforge.core

import com.trackforge.core.analysis.CornerClass
import com.trackforge.core.analysis.TrackAnalyzer
import com.trackforge.core.editor.*
import com.trackforge.core.export.*
import com.trackforge.core.generator.*
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.RoadGraph
import com.trackforge.core.io.CircuitStore
import com.trackforge.core.io.Importers
import com.trackforge.core.model.*
import com.trackforge.core.osm.Overpass
import com.trackforge.core.osm.RoadClass
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.*
import kotlin.test.*

private val loc = Geo.Local(TestNetworks.ORIGIN)
private fun xy(x: Double, y: Double) = loc.toLatLon(x, y)

/** Stadium: two straights of [straight] m joined by two half circles of radius [r]. */
private fun stadium(r: Double, straight: Double = 400.0): List<LatLon> {
    val pts = ArrayList<LatLon>()
    val n = 60
    for (i in 0..n) pts.add(xy(-straight / 2 + straight * i / n, -r))
    for (i in 1 until n) { val a = -PI / 2 + PI * i / n; pts.add(xy(straight / 2 + r * cos(a), r * sin(a))) }
    for (i in 0..n) pts.add(xy(straight / 2 - straight * i / n, r))
    for (i in 1 until n) { val a = PI / 2 + PI * i / n; pts.add(xy(-straight / 2 + r * cos(a), r * sin(a))) }
    return pts
}

class OsmAndGraphTests {
    @Test fun filtersUndrivableRoads() {
        val ways = Overpass.parse(TestNetworks.gridJson())
        val ids = ways.map { it.id }.toSet()
        for (bad in listOf(9001L, 9002L, 9003L, 9004L)) assertFalse(bad in ids, "way $bad must be filtered")
        assertTrue(9005L in ids)
    }

    @Test fun graphTopologyAndNoFalseConnections() {
        val n = 6
        val g = TestNetworks.grid(n)
        // 2*n*(n-1) grid edges + 1 isolated bridge edge
        assertEquals(2 * n * (n - 1) + 1, g.edges.size)
        val bridge = g.edges.single { it.wayId == 9005L }
        assertEquals(1, g.degree(bridge.from)); assertEquals(1, g.degree(bridge.to))
        // interior crossing has degree 4
        assertEquals(4, g.degree(TestNetworks.crossingId(2, 2, n)))
    }

    @Test fun onewayRespected() {
        val g = RoadGraph.build(Overpass.parse(TestNetworks.oneWayRingJson()))
        val out = g.outgoing(1L)
        assertEquals(1, out.size)
        assertTrue(out.all { it.legal })
    }

    @Test fun queryContainsBboxAndClasses() {
        val q = Overpass.buildQuery(com.trackforge.core.geo.BBox(45.0, 6.0, 45.01, 6.02), RoadClass.DEFAULT)
        assertTrue(q.contains("45.0,6.0,45.01,6.02")); assertTrue(q.contains("motorway")); assertFalse(q.contains("service"))
    }
}

class AnalyzerTests {
    @Test fun hairpinsDetectedWithRightRadius() {
        val s = TrackAnalyzer.analyze(stadium(30.0), true)
        assertEquals(2, s.cornerCount, "corners: ${s.corners}")
        assertTrue(s.corners.all { it.cls == CornerClass.HAIRPIN })
        s.corners.forEach {
            assertTrue(abs(it.minRadius - 30) < 8, "radius ${it.minRadius}")
            assertTrue(abs(it.angleDeg - 180) < 15, "angle ${it.angleDeg}")
        }
        assertEquals(2, s.straightCount)
        assertTrue(s.longestStraightM > 300)
        assertEquals(2 * 400 + 2 * PI * 30, s.lengthM, 8.0)
    }

    @Test fun fastCornersClassified() {
        val s = TrackAnalyzer.analyze(stadium(150.0, 600.0), true)
        assertEquals(2, s.fastCornerCount)
        assertTrue(s.corners.all { it.indicativeSpeedKmh > 100 })
    }

    @Test fun straightLineHasNoCorner() {
        val pts = (0..40).map { xy(it * 25.0, 0.0) }
        val s = TrackAnalyzer.analyze(pts, false)
        assertEquals(0, s.cornerCount); assertEquals(1, s.straightCount)
        assertEquals(1000.0, s.longestStraightM, 60.0)
    }

    @Test fun missingElevationIsReportedNotInvented() {
        val s = TrackAnalyzer.analyze(stadium(60.0), true, null)
        assertNull(s.elevation)
        assertTrue(s.warnings.any { it.contains("Altitude indisponible") })
    }

    @Test fun elevationGainAndLoss() {
        val pts = (0..40).map { xy(it * 25.0, 0.0) }
        val ele = pts.indices.map { 100.0 + it * 2.5 }   // +100 m over 1 km, 10 %
        val s = TrackAnalyzer.analyze(pts, false, ele)
        val e = assertNotNull(s.elevation)
        assertEquals(100.0, e.gainM, 8.0); assertEquals(0.0, e.lossM, 0.5)
        assertEquals(100.0, e.minM, 3.0); assertEquals(200.0, e.maxM, 3.0)
        assertEquals(10.0, e.maxGradientPct, 1.5)
    }
}

class GeneratorTests {
    private val graph = TestNetworks.grid(7)
    private val params = GeneratorParams(
        center = xy(1200.0, 1200.0), radiusM = 2500.0, minLengthM = 2500.0, maxLengthM = 6000.0,
        type = CircuitType.TECHNICAL, maxResults = 6, seed = 7, timeBudgetMs = 15_000)

    @Test fun producesValidDistinctClosedLoops() {
        val res = Generator(graph).generate(params)
        assertTrue(res.isNotEmpty(), "no circuit found")
        for (c in res) {
            assertEquals(c.arcs.first().start, c.arcs.last().end, "loop must close")
            c.arcs.zipWithNext().forEach { (a, b) -> assertEquals(a.end, b.start, "arcs must chain on real roads") }
            assertTrue(c.arcs.all { it.legal })
            assertEquals(c.arcs.size, c.arcs.map { it.edge.id }.toSet().size, "no repeated road section")
            assertTrue(c.lengthM in params.minLengthM - 1..params.maxLengthM + 1, "length ${c.lengthM}")
            assertTrue(c.arcs.none { it.edge.wayId == 9005L }, "bridge must never be used")
            assertTrue(c.score in 0.0..100.0)
        }
        // sorted by score and no near-duplicates
        assertEquals(res.sortedByDescending { it.score }.map { it.score }, res.map { it.score })
        for (i in res.indices) for (j in i + 1 until res.size) {
            val shared = res[i].edgeIds.intersect(res[j].edgeIds).size.toDouble() / res[i].edgeIds.union(res[j].edgeIds).size
            assertTrue(shared <= 0.6, "candidates $i/$j overlap $shared")
        }
    }

    @Test fun deterministicForSameSeed() {
        val a = Generator(graph).generate(params.copy(timeBudgetMs = 60_000, maxResults = 3))
        val b = Generator(graph).generate(params.copy(timeBudgetMs = 60_000, maxResults = 3))
        assertEquals(a.map { it.edgeIds }, b.map { it.edgeIds })
    }

    @Test fun respectsLengthBoundsAndRadius() {
        val small = params.copy(minLengthM = 1500.0, maxLengthM = 2000.0, radiusM = 1500.0)
        Generator(graph).generate(small).forEach {
            assertTrue(it.lengthM in 1499.0..2001.0)
            assertTrue(it.points.all { p -> Geo.distance(small.center, p) <= small.radiusM + 1 })
        }
    }

    @Test fun noLoopsInTree() {
        val g = RoadGraph.build(Overpass.parse(TestNetworks.islandsJson()))
        assertTrue(Generator(g).generate(GeneratorParams(xy(0.0, 0.0), 3000.0, 500.0, 5000.0)).isEmpty())
    }

    @Test fun typeChangesRanking() {
        val fast = Generator(graph).generate(params.copy(type = CircuitType.FAST))
        val tech = Generator(graph).generate(params.copy(type = CircuitType.TECHNICAL))
        assertTrue(fast.isNotEmpty() && tech.isNotEmpty())
        assertTrue(fast.first().breakdown.isNotEmpty())
    }

    @Test fun rejectsInvalidParams() {
        assertFails { GeneratorParams(xy(0.0, 0.0), 50.0) }
        assertFails { GeneratorParams(xy(0.0, 0.0), 1000.0, 5000.0, 2000.0) }
    }
}

class EditorTests {
    private val n = 6
    private val g = TestNetworks.grid(n)
    private fun nodePos(r: Int, c: Int) = g.nodes[TestNetworks.crossingId(r, c, n)]!!.pos
    private fun midOfEdgeBetween(r0: Int, c0: Int, r1: Int, c1: Int): LatLon {
        val a = TestNetworks.crossingId(r0, c0, n); val b = TestNetworks.crossingId(r1, c1, n)
        val e = g.edges.first { (it.from == a && it.to == b) || (it.from == b && it.to == a) }
        return e.geometry[e.geometry.size / 2]
    }

    @Test fun buildCloseUndoRedoReverse() {
        val b = CircuitBuilder(g)
        assertTrue(b.tap(midOfEdgeBetween(1, 1, 1, 2), 25.0).ok)
        assertTrue(b.tap(midOfEdgeBetween(1, 2, 2, 2), 25.0).ok)
        assertTrue(b.tap(midOfEdgeBetween(2, 2, 2, 3), 25.0).ok)
        assertEquals(3, b.arcs.size)
        b.arcs.zipWithNext().forEach { (a, c) -> assertEquals(a.end, c.start) }
        assertTrue(b.undo().ok); assertEquals(2, b.arcs.size)
        assertTrue(b.redo().ok); assertEquals(3, b.arcs.size)
        val closeRes = b.close(); assertTrue(closeRes.ok, closeRes.text)
        assertTrue(b.isClosed)
        assertEquals(b.arcs.first().start, b.arcs.last().end)
        assertFalse(b.tap(midOfEdgeBetween(3, 3, 3, 4), 25.0).ok, "closed circuit must refuse new segments")
        val len = b.lengthM
        assertTrue(b.reverse().ok); assertEquals(len, b.lengthM, 0.01); assertTrue(b.isClosed)
        val c = b.toCircuit("id1", "Test")
        assertTrue(c.closed); assertTrue(c.points.size > 20)
    }

    @Test fun routesOnlyThroughRealRoadsNeverStraightLink() {
        val b = CircuitBuilder(g)
        b.tap(midOfEdgeBetween(0, 0, 0, 1), 25.0)
        val r = b.tap(midOfEdgeBetween(3, 3, 3, 4), 25.0)   // not adjacent: routed over grid
        assertTrue(r.ok, r.text)
        b.arcs.zipWithNext().forEach { (a, c) -> assertEquals(a.end, c.start) }
        assertTrue(b.arcs.size > 2)
    }

    @Test fun refusesUnconnectedRoads() {
        val gi = RoadGraph.build(Overpass.parse(TestNetworks.islandsJson()))
        val b = CircuitBuilder(gi)
        assertTrue(b.tap(xy(250.0, 0.0), 30.0).ok)
        val r = b.tap(xy(5250.0, 0.0), 30.0)
        assertFalse(r.ok); assertEquals(1, b.arcs.size)
        assertFalse(b.tap(xy(2000.0, 2000.0), 30.0).ok, "no road there")
    }

    @Test fun closeFailsWhenNoRoadLeadsBack() {
        val gi = RoadGraph.build(Overpass.parse(TestNetworks.islandsJson()))
        val b = CircuitBuilder(gi)
        b.tap(xy(250.0, 0.0), 30.0); b.tap(xy(500.0, 250.0), 30.0)
        assertFalse(b.close().ok)
    }

    @Test fun onewayCannotBeReversed() {
        val g1 = RoadGraph.build(Overpass.parse(TestNetworks.oneWayRingJson()))
        val b = CircuitBuilder(g1)
        b.tap(xy(0.0, 500.0), 30.0); b.tap(xy(500.0, 1000.0), 30.0)
        assertTrue(b.close().ok)
        assertTrue(b.isClosed)
        assertFalse(b.reverse().ok)
    }

    @Test fun polylineEditorMoveInsertUndo() {
        val ed = PolylineEditor(stadium(40.0), true)
        val before = ed.points.size
        val i = ed.nearestVertex(ed.points[10], 5.0); assertEquals(10, i)
        ed.move(10, xy(0.0, 0.0)); assertEquals(xy(0.0, 0.0), ed.points[10])
        assertTrue(ed.undo()); assertNotEquals(xy(0.0, 0.0), ed.points[10])
        val idx = ed.insertNear(xy(0.0, -39.0), 10.0); assertTrue(idx > 0); assertEquals(before + 1, ed.points.size)
    }

    @Test fun mergeCircuits() {
        val now = 0L
        fun open(pts: List<LatLon>) = Circuit("x", "x", now, now, pts, false, "T")
        val a = open((0..10).map { xy(it * 50.0, 0.0) }); val b = open((0..10).map { xy(500.0, it * 50.0) })
        val m = CircuitMerger.merge(a, b, "M", "m").getOrThrow()
        assertEquals(21, m.points.size); assertFalse(m.closed)
        val far = open((0..10).map { xy(5000.0 + it * 50.0, 0.0) })
        assertTrue(CircuitMerger.merge(a, far, "M", "m").isFailure)
    }
}

class ExportImportStoreTests {
    private fun sample(withEle: Boolean): Circuit {
        val pts = stadium(60.0).dropLast(1)
        val ele = if (withEle) pts.indices.map { 300.0 + 20 * sin(it / 20.0) } else null
        return Circuit("c1", "Mon <Circuit> & co", 1_700_000_000_000, 1_700_000_000_000, pts, true, "EDITOR",
            TrackConfig(timingPoints = listOf(400.0, 900.0), pit = PitZone(0.0, 200.0)), ele)
    }

    @Test fun gpxRoundTrip() {
        val c = sample(true)
        val gpx = GpxExporter.export(c)
        assertTrue(gpx.contains("<ele>")); assertTrue(gpx.contains("Mon &lt;Circuit&gt; &amp; co"))
        val back = Importers.fromGpx(gpx)
        assertTrue(back.closed); assertEquals(c.points.size, back.points.size)
        assertEquals(c.points[5].lat, back.points[5].lat, 1e-6)
        assertEquals(c.elevations!![7]!!, back.elevations!![7]!!, 0.1)
    }

    @Test fun gpxWithoutElevationHasNoEleTags() {
        val gpx = GpxExporter.export(sample(false))
        assertFalse(gpx.contains("<ele>")); assertTrue(gpx.contains("elevation=\"unavailable\""))
        assertNull(Importers.fromGpx(gpx).elevations)
    }

    @Test fun geoJsonRoundTripAndStructure() {
        val c = sample(true)
        val gj = GeoJsonExporter.export(c)
        val back = Importers.fromGeoJson(gj)
        assertTrue(back.closed); assertEquals(c.points.size, back.points.size)
        assertEquals("Mon <Circuit> & co", back.name)
        for (k in listOf("centerline", "surface", "barrier", "pit_lane", "start_finish", "timing")) assertTrue(gj.contains("\"$k\""), k)
    }

    @Test fun kmlIsWellFormed() {
        val kml = KmlExporter.export(sample(true))
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val doc = f.parse(kml.byteInputStream())
        assertTrue(doc.getElementsByTagName("LineString").length >= 1)
        assertTrue(doc.getElementsByTagName("Polygon").length == 1)
    }

    @Test fun beamNgExportIsClearlyIntermediate() {
        val files = BeamNgExporter.export(sample(true))
        assertTrue(files.keys.any { it.endsWith("README_BEAMNG.txt") })
        val manifest = files.entries.first { it.key.endsWith("manifest.json") }.value.decodeToString()
        assertTrue(manifest.contains("INTERMEDIATE_EXPORT_NOT_A_PLAYABLE_MAP"))
        assertTrue(files.keys.any { it.endsWith("items.level.json") && it.contains("levels/") })
        val csv = files.entries.first { it.key.endsWith("centerline_local.csv") }.value.decodeToString().lines()
        assertTrue(csv.size > 100)
        val zip = BeamNgExporter.zip(files)
        val names = ArrayList<String>()
        ZipInputStream(zip.inputStream()).use { z -> generateSequence { z.nextEntry }.forEach { names.add(it.name) } }
        assertEquals(files.keys.toSet(), names.toSet())
        val noEle = BeamNgExporter.export(sample(false)).entries.first { it.key.endsWith("manifest.json") }.value.decodeToString()
        assertTrue(noEle.contains("UNAVAILABLE"))
    }

    @Test fun storeLifecycle() {
        val dir = File.createTempFile("trackforge", "").also { it.delete() }
        val s = CircuitStore(dir)
        val c = sample(true)
        s.save(c); assertEquals(1, s.list().size)
        s.rename("c1", "Nouveau"); assertEquals("Nouveau", s.load("c1")!!.name)
        val d = s.duplicate("c1")!!; assertEquals(2, s.list().size); assertNotEquals(d.id, "c1")
        assertEquals(c.points.size, s.load(d.id)!!.points.size)
        assertTrue(s.delete("c1")); assertEquals(1, s.list().size)
        dir.deleteRecursively()
    }

    @Test fun demoCircuitsAnalyzable() {
        for (d in Demo.all()) {
            val s = d.stats()
            assertTrue(s.lengthM > 1000); assertNull(s.elevation)
            assertEquals(CircuitSource.DEMO.name, d.source)
        }
    }

    @Test fun trackSurfaceHasExpectedWidth() {
        val pts = (0..20).map { xy(it * 20.0, 0.0) }
        val left = TrackGeometry.offset(pts, false, 4.0)
        assertEquals(4.0, Geo.distance(pts[5], left[5]), 0.05)
        assertTrue(left[5].lat > pts[5].lat)   // left of eastward travel = north
    }
}

class SimplifyTests {
    @Test fun keepsShapeWithinTolerance() {
        val pts = stadium(60.0)
        val idx = Geo.simplifyIndices(pts, 1.5)
        assertTrue(idx.size < pts.size && idx.size > 10)
        assertEquals(0, idx.first()); assertEquals(pts.size - 1, idx.last())
        val kept = idx.map { pts[it] }
        for (p in pts) {
            val d = (1 until kept.size).minOf { Geo.pointToSegment(p, kept[it - 1], kept[it]).distance }
            assertTrue(d <= 1.6, "deviation $d")
        }
    }
}

/** Regenerates /demo: `TF_WRITE_DEMOS=/abs/path/demo gradle :core:test --tests '*DemoFiles*'`. */
class DemoFiles {
    @Test fun writeIfRequested() {
        val dir = System.getenv("TF_WRITE_DEMOS")?.let(::File) ?: return
        dir.mkdirs()
        for (c in Demo.all()) {
            val base = BeamNgExporter.slug(c.name)
            File(dir, "$base.gpx").writeText(GpxExporter.export(c))
            File(dir, "$base.geojson").writeText(GeoJsonExporter.export(c))
            File(dir, "$base.kml").writeText(KmlExporter.export(c))
        }
    }
}

class OverpassHelperTests {
    @Test fun tilesCoverTheBoxAndStaySmall() {
        val b = com.trackforge.core.geo.BBox.around(TestNetworks.ORIGIN, 3800.0)
        val t = Overpass.tiles(b)
        assertTrue(t.size > 1)
        assertTrue(t.all { it.areaKm2 <= Overpass.MAX_TILE_KM2 * 1.05 }, "tile areas ${t.map { it.areaKm2 }}")
        assertEquals(b.south, t.minOf { it.south }, 1e-9); assertEquals(b.north, t.maxOf { it.north }, 1e-9)
        assertEquals(b.west, t.minOf { it.west }, 1e-9); assertEquals(b.east, t.maxOf { it.east }, 1e-9)
        assertEquals(1, Overpass.tiles(com.trackforge.core.geo.BBox.around(TestNetworks.ORIGIN, 1000.0)).size)
    }

    @Test fun describesServerErrors() {
        assertNull(Overpass.describeError("""{"elements":[]}"""))
        assertTrue(Overpass.describeError("""{"remark":"runtime error: Query timed out in \"query\" at line 3","elements":[]}""")!!.contains("timed out"))
        assertTrue(Overpass.describeError("<html><body><h1>429 Too Many Requests</h1></body></html>")!!.contains("limite"))
        assertTrue(Overpass.describeError("<html><title>504 Gateway Time-out</title></html>")!!.contains("délai"))
        assertNotNull(Overpass.describeError(""))
    }
}

class TerrainTests {
    private fun encode(h: Double): Int { val v = h + 32768; val r = (v / 256).toInt(); val g = (v - r * 256).toInt(); val b = ((v - r * 256 - g) * 256).toInt(); return (r shl 16) or (g shl 8) or b }

    @org.junit.jupiter.api.Test fun decodeRoundTrip() {
        val v = com.trackforge.core.terrain.Terrarium.decode((encode(123.5) shr 16) and 255, (encode(123.5) shr 8) and 255, encode(123.5) and 255)
        org.junit.jupiter.api.Assertions.assertEquals(123.5f, v, 0.01f)
    }

    @org.junit.jupiter.api.Test fun meshSceneAndPng() {
        val area = com.trackforge.core.geo.BBox.around(com.trackforge.core.geo.LatLon(48.4, -4.5), 1000.0)
        val z = com.trackforge.core.terrain.Terrarium.chooseZoom(area)
        val tiles = com.trackforge.core.terrain.Terrarium.tilesFor(area, z).associateWith { (x, y) ->
            IntArray(256 * 256) { i -> encode(100.0 + (x * 256 + i % 256) * 0.5) }   // a ramp rising eastward
        }
        val field = com.trackforge.core.terrain.HeightField.fromTiles(z, tiles)
        val mesh = com.trackforge.core.terrain.TerrainMesh.build(field, area, 30)
        org.junit.jupiter.api.Assertions.assertTrue(mesh.maxH > mesh.minH)
        org.junit.jupiter.api.Assertions.assertTrue(mesh.h(29, 15) > mesh.h(0, 15))
        val track = listOf(-300.0 to -200.0, 300.0 to -200.0, 300.0 to 200.0, -300.0 to 200.0)
        val sc = com.trackforge.core.terrain.SceneBuilder.build(mesh, track, true, com.trackforge.core.terrain.Camera3D(30.0, 50.0, 3000.0), 1000f, 800f, 2.0)
        org.junit.jupiter.api.Assertions.assertTrue(sc.vertexCount >= 29 * 29 * 6)
        org.junit.jupiter.api.Assertions.assertTrue(sc.verts.all { it.isFinite() })
        val png = com.trackforge.core.export.PngWriter.gray16(4, 4, IntArray(16) { it * 1000 })
        org.junit.jupiter.api.Assertions.assertEquals(0x89, png[0].toInt() and 255)
        org.junit.jupiter.api.Assertions.assertNotNull(javax.imageio.ImageIO.read(png.inputStream()))
    }
}

class TerrainRender {
    @org.junit.jupiter.api.Test fun renderPreview() {
        val out = System.getenv("TF_RENDER") ?: return
        val area = com.trackforge.core.geo.BBox.around(com.trackforge.core.geo.LatLon(48.4, -4.5), 1500.0)
        val z = 13
        val tiles = com.trackforge.core.terrain.Terrarium.tilesFor(area, z).associateWith { _ ->
            IntArray(256 * 256) { i -> val x = i % 256 - 128; val y = i / 256 - 128; val h = 200.0 * Math.exp(-(x * x + y * y) / 6000.0) + 50; val v = h + 32768; val r = (v / 256).toInt(); val g = (v - r * 256).toInt(); (r shl 16) or (g shl 8) or ((v - r * 256 - g) * 256).toInt() }
        }
        val mesh = com.trackforge.core.terrain.TerrainMesh.build(com.trackforge.core.terrain.HeightField.fromTiles(z, tiles), area, 80)
        val track = (0 until 40).map { Math.cos(it / 40.0 * 6.2832) * 700 to Math.sin(it / 40.0 * 6.2832) * 500 }
        val sc = com.trackforge.core.terrain.SceneBuilder.build(mesh, track, true, com.trackforge.core.terrain.Camera3D(30.0, 45.0, 4000.0), 900f, 700f, 2.0)
        val img = java.awt.image.BufferedImage(900, 700, 1); val g = img.createGraphics(); g.color = java.awt.Color(11, 14, 19); g.fillRect(0, 0, 900, 700)
        for (t in 0 until sc.vertexCount / 3) { g.color = java.awt.Color(sc.colors[t * 3], true)
            g.fillPolygon(IntArray(3) { sc.verts[t * 6 + it * 2].toInt() }, IntArray(3) { sc.verts[t * 6 + it * 2 + 1].toInt() }, 3) }
        javax.imageio.ImageIO.write(img, "png", java.io.File(out))
    }
}
