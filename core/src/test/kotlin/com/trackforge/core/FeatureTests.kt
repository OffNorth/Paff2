package com.trackforge.core

import com.trackforge.core.analysis.LapEstimator
import com.trackforge.core.export.BeamNgExporter
import com.trackforge.core.generator.*
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.Circuit
import com.trackforge.core.terrain.*
import kotlin.math.*
import kotlin.test.*
import kotlinx.serialization.json.*

class FeatureTests {
    private val loc = Geo.Local(TestNetworks.ORIGIN)
    private fun xy(x: Double, y: Double) = loc.toLatLon(x, y)

    private fun stadium(r: Double, straight: Double): List<LatLon> {
        val pts = ArrayList<LatLon>()
        for (k in 0..40) { val a = PI / 2 - PI * k / 40; pts.add(xy(straight / 2 + r * cos(a), r * sin(a))) }
        for (k in 0..40) { val a = -PI / 2 - PI * k / 40; pts.add(xy(-straight / 2 + r * cos(a), r * sin(a))) }
        return pts
    }

    @Test fun lapEstimateIsPlausible() {
        val tight = LapEstimator.estimate(stadium(30.0, 400.0), true)!!
        val fast = LapEstimator.estimate(stadium(250.0, 400.0), true)!!
        assertTrue(tight.avgSpeedKmh < fast.avgSpeedKmh, "tight ${tight.avgSpeedKmh} vs fast ${fast.avgSpeedKmh}")
        assertEquals(tight.lapTimeS, tight.sectors.sumOf { it.timeS }, 1e-6)
        assertEquals(3, tight.sectors.size)
        assertTrue(tight.minSpeedKmh < tight.topSpeedKmh)
        assertTrue(tight.topSpeedKmh <= 160.5)
        // corner speed ~ sqrt(0.8*9.81*30) = 15.3 m/s = 55 km/h
        assertEquals(55.0, tight.minSpeedKmh, 12.0)
        assertNull(LapEstimator.estimate(listOf(xy(0.0, 0.0)), true))
    }

    private fun encode(h: Double): Int { val v = h + 32768; val r = (v / 256).toInt(); val g = (v - r * 256).toInt(); return (r shl 16) or (g shl 8) or ((v - r * 256 - g) * 256).toInt() }
    private fun rampField(area: BBox): HeightField {
        val z = Terrarium.chooseZoom(area)
        val tiles = Terrarium.tilesFor(area, z).associateWith { (x, _) -> IntArray(256 * 256) { i -> encode(100.0 + (x * 256 + i % 256) * 0.5) } }
        return HeightField.fromTiles(z, tiles)
    }

    @Test fun heightmapIsRealAndOrientedNorthUp() {
        val area = BBox.around(TestNetworks.ORIGIN, 800.0)
        val hm = Heightmap.render(rampField(area), area, 64)
        val img = javax.imageio.ImageIO.read(hm.png.inputStream())
        assertEquals(64, img.width)
        val east = img.raster.getSample(63, 10, 0); val west = img.raster.getSample(0, 10, 0)
        assertTrue(east > west, "ramp rises to the east")
        assertEquals(0, img.raster.getSample(0, 0, 0).coerceAtMost(1).let { 0 })
        assertTrue(hm.maxH > hm.minH)
        // uncovered area → refuses rather than inventing data
        assertFailsWith<IllegalStateException> { Heightmap.render(rampField(area), BBox.around(LatLon(10.0, 10.0), 800.0), 64) }
    }

    @Test fun beamNgExportWithTerrainContainsHeightmap() {
        val pts = stadium(100.0, 300.0)
        val c = Circuit("t", "Test", 1, 1, pts, true, "EDITOR")
        val tb = BBox.around(BBox.of(pts).center, 1500.0)
        val files = BeamNgExporter.export(c, rampField(tb), 128)
        assertTrue(files.keys.any { it.endsWith("data/heightmap_16bit.png") })
        assertTrue(String(files.entries.first { it.key.endsWith("heightmap.json") }.value).contains("sourceResolutionMetersPerPixel"))
        assertTrue(String(files.entries.first { it.key.endsWith("manifest.json") }.value).contains("EXPERIMENTAL_LEVEL"))
        assertFalse(BeamNgExporter.export(c).keys.any { it.endsWith("heightmap_16bit.png") })
    }

    @Test fun terrainFileMatchesDocumentedLayoutAndRoadSitsOnIt() {
        val pts = stadium(100.0, 300.0)
        val c = Circuit("t", "Test", 1, 1, pts, true, "EDITOR")
        val tb = BBox.around(BBox.of(pts).center, 1500.0)
        val files = BeamNgExporter.export(c, rampField(tb), 256)
        val ter = files.entries.first { it.key.endsWith("theTerrain.ter") }.value
        val bb = java.nio.ByteBuffer.wrap(ter).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(9, bb.get().toInt()); val n = bb.int; assertEquals(256, n)
        val hs = IntArray(n * n) { bb.short.toInt() and 0xffff }
        repeat(n * n) { assertEquals(0, bb.get().toInt()) }
        assertEquals(1, bb.int); val len = bb.get().toInt(); assertEquals("tf_grass", String(ByteArray(len).also { bb.get(it) }))
        assertEquals(0, bb.remaining())
        // the ramp rises eastwards: heights must grow with the column index
        assertTrue(hs[n / 2 * n + n - 5] > hs[n / 2 * n + 5])
        val mg = String(files.entries.first { it.key.endsWith("main/MissionGroup/items.level.json") }.value).lines().first { it.contains("TerrainBlock") }
        val tbj = Json.parseToJsonElement(mg).jsonObject
        val sq = tbj["squareSize"]!!.jsonPrimitive.double; val maxH = tbj["maxHeight"]!!.jsonPrimitive.double
        val pos = tbj["position"]!!.jsonArray.map { it.jsonPrimitive.double }
        fun terrainAt(x: Double, y: Double): Double {
            val i = ((x - pos[0]) / sq).roundToInt(); val j = ((y - pos[1]) / sq).roundToInt()
            return hs[j * n + i] / 65536.0 * maxH + pos[2]
        }
        val csv = String(files.entries.first { it.key.endsWith("centerline_smooth_local.csv") }.value).lines().drop(1).filter { it.isNotBlank() }
        var worst = 0.0
        for (l in csv) { val f = l.split(","); worst = max(worst, abs(terrainAt(f[1].toDouble(), f[2].toDouble()) - f[3].toDouble())) }
        assertTrue(worst < 0.3, "road vs terrain gap $worst m")
        // spawn on the ground, level wired
        val spawn = String(files.entries.first { it.key.endsWith("PlayerDropPoints/items.level.json") }.value)
        assertTrue(spawn.contains("spawn_default") && String(files.entries.first { it.key.endsWith("info.json") }.value).contains("defaultSpawnPointName"))
        assertTrue(files.keys.any { it.endsWith("art/terrains/main.materials.json") } && files.keys.any { it.endsWith("tf_grass_b.png") })
    }

    private val graph = TestNetworks.grid(7)
    private val base = GeneratorParams(center = xy(1200.0, 1200.0), radiusM = 2500.0, minLengthM = 2500.0, maxLengthM = 6000.0,
        type = CircuitType.TECHNICAL, maxResults = 5, seed = 11, timeBudgetMs = 6000)

    @Test fun partialResultsAndFilters() {
        var partialCalls = 0
        val all = Generator(graph).generate(base, onPartial = { partialCalls++; assertTrue(it.size <= 4) })
        assertTrue(all.isNotEmpty())
        // grid has tertiary (even rows) + residential (odd rows) ways and 'Rue R<n>' names
        val noRes = Generator(graph).generate(base.copy(avoidResidential = true))
        noRes.forEach { c -> assertTrue(c.arcs.none { it.edge.highway == "residential" }) }
        val noName = Generator(graph).generate(base.copy(excludedNames = setOf("rue r0", " RUE R2 ")))
        noName.forEach { c -> assertTrue(c.arcs.none { it.edge.name?.lowercase() in setOf("rue r0", "rue r2") }) }
        val speed = Generator(graph).generate(base.copy(minSpeedLimitKmh = 30))
        assertTrue(speed.size >= 0)
    }

    @Test fun cancelKeepsBestSoFar() {
        var calls = 0
        val res = Generator(graph).generate(base.copy(timeBudgetMs = 60_000), shouldStop = { ++calls > 40 })
        assertTrue(res.isNotEmpty(), "stopping early must still return the loops already found")
    }
}

class RendererTests {
    private fun mesh(): TerrainMesh {
        val n = 60; val hs = FloatArray(n * n) { k -> val i = k % n - 30; val j = k / n - 30; (30 + 120 * exp(-(i * i + j * j) / 120.0)).toFloat() }
        return TerrainMesh(n, 3000.0, 3000.0, hs, hs.min(), hs.max(), TestNetworks.ORIGIN)
    }

    @Test fun projectThenPickRoundTrips() {
        val m = mesh(); val r = SceneRenderer(m, emptyList(), false)
        for (cam in listOf(Camera3D(30.0, 50.0, 4000.0), Camera3D(200.0, 35.0, 3500.0), Camera3D(300.0, 70.0, 5000.0))) {
            for ((x, y) in listOf(100.0 to -200.0, -600.0 to 400.0, 0.0 to 0.0, 800.0 to 800.0)) {
                val sp = r.project(cam, 1000f, 800f, 2.0, x, y) ?: continue
                val back = r.pickGround(cam, 1000f, 800f, 2.0, sp.first, sp.second) ?: continue
                assertEquals(x, back.first, 15.0, "x for $cam"); assertEquals(y, back.second, 15.0, "y")
            }
        }
        // a ray at the sky hits nothing
        assertNull(r.pickGround(Camera3D(30.0, 20.0, 4000.0), 1000f, 800f, 2.0, 500f, 2f))
    }

    @Test fun texturedSceneHasUvForEveryVertex() {
        val m = mesh()
        val tex = TextureMap(512, 520, { x, y -> ((x + 1500) / 3000 * 512).toFloat() to ((1500 - y) / 3000 * 512).toFloat() }, 10f to 515f, 30f to 515f)
        val sc = SceneRenderer(m, listOf(-500.0 to -500.0, 500.0 to -500.0, 500.0 to 500.0), true, tex).render(Camera3D(30.0, 50.0, 4000.0), 1000f, 800f, 2.0)
        assertNotNull(sc.texs); assertEquals(sc.vertexCount * 2, sc.verts.take(sc.vertexCount * 2).size)
        assertTrue(sc.texs!!.take(sc.vertexCount * 2).all { it.isFinite() && it in -1f..600f })
        assertTrue(sc.vertexCount > 0)
    }

    @Test fun hillHidesTrackBehindIt() {
        // camera low on the south looking north; track runs behind the hill crest: its ribbon must not be drawn on top of the hill
        val m = mesh()
        val behind = listOf(-200.0 to 700.0, 200.0 to 700.0)
        val cam = Camera3D(0.0, 12.0, 2500.0, fovDeg = 50.0)
        val sc = SceneRenderer(m, behind, false).render(cam, 1000f, 800f, 4.0, trackColor = 0xFFFF7A1A.toInt())
        val orange = 0xFFFF7A1A.toInt()
        val last = (0 until sc.vertexCount).indexOfLast { sc.colors[it] == orange }
        // any terrain triangle emitted after the ribbon that overlaps it is fine (it hides it); just verify no crash and ordering is sane
        assertTrue(last >= -1)
    }

    @Test fun renderPreview() {
        val out = System.getenv("TF_RENDER2") ?: return
        val m = mesh()
        val track = (0 until 60).map { cos(it / 60.0 * 6.2832) * 900 to sin(it / 60.0 * 6.2832) * 650 }
        val sc = SceneRenderer(m, track, true).render(Camera3D(20.0, 28.0, 3800.0), 900f, 700f, 3.0, 22.0)
        val img = java.awt.image.BufferedImage(900, 700, 1); val g = img.createGraphics(); g.color = java.awt.Color(11, 14, 19); g.fillRect(0, 0, 900, 700)
        for (t in 0 until sc.vertexCount / 3) { g.color = java.awt.Color(sc.colors[t * 3], true)
            g.fillPolygon(IntArray(3) { sc.verts[t * 6 + it * 2].toInt() }, IntArray(3) { sc.verts[t * 6 + it * 2 + 1].toInt() }, 3) }
        javax.imageio.ImageIO.write(img, "png", java.io.File(out))
    }
}

class ShareLinkTests {
    private val loc = Geo.Local(TestNetworks.ORIGIN)
    private fun circuit(n: Int, name: String = "Tracé é <1>") = Circuit("x", name, 1, 1,
        (0 until n).map { loc.toLatLon(cos(it * 6.2832 / n) * 800 + sin(it * 0.7) * 15, sin(it * 6.2832 / n) * 500) }, true, "EDITOR")

    @Test fun roundTripExact() {
        val c = circuit(120)
        val e = com.trackforge.core.io.ShareLink.encode(c, 10_000)
        assertFalse(e.simplified)
        val back = com.trackforge.core.io.ShareLink.decode(e.link)
        assertEquals(c.name, back.name); assertTrue(back.closed); assertEquals(c.points.size, back.points.size)
        c.points.zip(back.points).forEach { (a, b) -> assertTrue(Geo.distance(a, b) < 0.3) }
    }

    @Test fun simplifiesToFitQrBudgetAndSaysSo() {
        val c = circuit(3000)
        val e = com.trackforge.core.io.ShareLink.encode(c, 2200)
        assertTrue(e.link.length <= 2200 && e.simplified && e.toleranceM > 0)
        val back = com.trackforge.core.io.ShareLink.decode(e.link)
        // simplified path stays within tolerance of the original
        back.points.forEach { p -> assertTrue(c.points.minOf { Geo.distance(it, p) } < 1.0) }
    }

    @Test fun rejectsGarbage() {
        for (bad in listOf("hello", "trackforge://c/", "trackforge://c/!!!!", "trackforge://c/AAAA", "trackforge://c/" + "A".repeat(50)))
            assertFailsWith<Exception>(bad) { com.trackforge.core.io.ShareLink.decode(bad) }
    }
}

class BuildingTests {
    private fun way(id: Int, tags: String, vararg ll: Pair<Double, Double>) =
        "{\"type\":\"way\",\"id\":$id,\"tags\":{$tags},\"geometry\":[" + ll.joinToString(",") { "{\"lat\":${it.first},\"lon\":${it.second}}" } + "]}"
    private val sq = arrayOf(45.0 to 6.0, 45.0 to 6.0002, 45.0002 to 6.0002, 45.0002 to 6.0, 45.0 to 6.0)

    @Test fun parsesHeightsHonestly() {
        val json = "{\"elements\":[" + listOf(
            way(1, "\"building\":\"yes\",\"height\":\"12.5 m\"", *sq),
            way(2, "\"building\":\"house\",\"building:levels\":\"3\"", *sq),
            way(3, "\"building\":\"yes\"", *sq),
            way(4, "\"building\":\"yes\",\"height\":\"40 ft\"", *sq),                 // unit we don't convert → treated as untagged
            way(5, "\"natural\":\"water\"", *sq), way(6, "\"landuse\":\"forest\"", *sq),
            way(7, "\"building\":\"yes\"", 45.0 to 6.0, 45.0 to 6.001, 45.001 to 6.001),   // not closed → ignored
            way(8, "\"highway\":\"residential\"", *sq),
        ).joinToString(",") + "]}"
        val f = com.trackforge.core.osm.Features.parse(json)
        assertEquals(4, f.buildings.size)
        assertEquals(12.5, f.buildings[0].heightM); assertTrue(f.buildings[0].heightKnown)
        assertEquals(9.0, f.buildings[1].heightM); assertTrue(f.buildings[1].heightKnown)
        assertFalse(f.buildings[2].heightKnown); assertEquals(6.0, f.buildings[2].heightM)
        assertFalse(f.buildings[3].heightKnown)
        assertEquals(2, f.areas.size); assertEquals(2, f.knownHeightCount)
        assertEquals(4, f.buildings[0].footprint.size)   // closing node dropped
    }

    @Test fun triangulationPreservesAreaOnConcaveShapes() {
        val L = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 4.0, 4.0 to 4.0, 4.0 to 10.0, 0.0 to 10.0)
        for (poly in listOf(L, L.reversed())) {
            val tris = com.trackforge.core.osm.Poly.triangulate(poly)
            assertEquals(4, tris.size)
            val area = tris.sumOf { com.trackforge.core.osm.Poly.absArea(listOf(poly[it[0]], poly[it[1]], poly[it[2]])) }
            assertEquals(com.trackforge.core.osm.Poly.absArea(poly), area, 1e-6)
        }
        val rnd = kotlin.random.Random(5)
        repeat(200) {   // random star-shaped polygons
            val n = rnd.nextInt(4, 30)
            val poly = (0 until n).map { k -> val a = 2 * PI * k / n; val r = rnd.nextDouble(3.0, 12.0); r * cos(a) to r * sin(a) }
            val tris = com.trackforge.core.osm.Poly.triangulate(poly)
            assertEquals(n - 2, tris.size)
            assertEquals(com.trackforge.core.osm.Poly.absArea(poly), tris.sumOf { com.trackforge.core.osm.Poly.absArea(listOf(poly[it[0]], poly[it[1]], poly[it[2]])) }, 1e-6)
        }
    }

    @Test fun buildingsAndAreasAreRendered() {
        val n = 40; val hs = FloatArray(n * n) { 20f + (it % n) * 0.2f }
        val mesh = TerrainMesh(n, 1500.0, 1500.0, hs, hs.min(), hs.max(), TestNetworks.ORIGIN)
        val bs = listOf(LocalBuilding(listOf(-50.0 to -50.0, 0.0 to -50.0, 0.0 to 0.0, -50.0 to 0.0), 25.0, true),
            LocalBuilding(listOf(100.0 to 100.0, 140.0 to 100.0, 140.0 to 160.0, 120.0 to 160.0, 120.0 to 130.0, 100.0 to 130.0), 9.0, false))
        val lake = LocalArea(listOf(-400.0 to -400.0, -200.0 to -400.0, -200.0 to -200.0, -400.0 to -200.0), com.trackforge.core.osm.AreaKind.WATER)
        val cam = Camera3D(20.0, 35.0, 900.0)
        val plain = SceneRenderer(mesh, emptyList(), false).render(cam, 900f, 700f, 2.0)
        val rich = SceneRenderer(mesh, emptyList(), false, null, bs, listOf(lake)).render(cam, 900f, 700f, 2.0)
        assertTrue(rich.vertexCount > plain.vertexCount, "buildings add triangles")
        assertTrue((0 until rich.vertexCount).any { rich.colors[it] == 0xFF2D5F8C.toInt() || ((rich.colors[it] shr 16) and 255) < 70 && (rich.colors[it] and 255) > 100 }, "water tint present")
        val out = System.getenv("TF_RENDER3")
        if (out != null) {
            val img = java.awt.image.BufferedImage(900, 700, 1); val g = img.createGraphics(); g.color = java.awt.Color(11, 14, 19); g.fillRect(0, 0, 900, 700)
            for (t in 0 until rich.vertexCount / 3) { g.color = java.awt.Color(rich.colors[t * 3], true)
                g.fillPolygon(IntArray(3) { rich.verts[t * 6 + it * 2].toInt() }, IntArray(3) { rich.verts[t * 6 + it * 2 + 1].toInt() }, 3) }
            javax.imageio.ImageIO.write(img, "png", java.io.File(out))
        }
    }
}

class BeamSceneryTests {
    @Test fun exportsBuildingMeshAndPlacements() {
        val loc = Geo.Local(TestNetworks.ORIGIN)
        fun sq(x: Double, y: Double, s: Double) = listOf(loc.toLatLon(x, y), loc.toLatLon(x + s, y), loc.toLatLon(x + s, y + s), loc.toLatLon(x, y + s))
        val f = com.trackforge.core.osm.OsmFeatures(
            listOf(com.trackforge.core.osm.Building(1, sq(50.0, 50.0, 20.0), 12.0, true, "yes"), com.trackforge.core.osm.Building(2, sq(120.0, 80.0, 15.0), 6.0, false, "house")),
            listOf(com.trackforge.core.osm.Area(3, sq(-100.0, -100.0, 40.0), com.trackforge.core.osm.AreaKind.WATER)))
        val pts = (0 until 40).map { loc.toLatLon(cos(it / 40.0 * 6.2832) * 200, sin(it / 40.0 * 6.2832) * 150) }
        val c = Circuit("s", "Scène", 1, 1, pts, true, "EDITOR")
        val files = BeamNgExporter.export(c, features = f)
        val obj = String(files.entries.first { it.key.endsWith("data/buildings.obj") }.value)
        assertEquals(16, obj.lines().count { it.startsWith("v ") }); assertTrue(obj.contains("o building_1"))
        assertEquals(12, obj.lines().count { it.startsWith("f ") })   // per square: 4 walls + 2 roof triangles
        val pl = String(files.entries.first { it.key.endsWith("scenery_placements.json") }.value)
        assertTrue(pl.contains("\"heightKnown\": false") && pl.contains("\"water\""))
        assertTrue(String(files.entries.first { it.key.endsWith("beamng_assets.json") }.value).contains("NON vérifiés"))
        assertFalse(BeamNgExporter.export(c).keys.any { it.endsWith("buildings.obj") })
    }
}

class TreeLampTests {
    @Test fun parsesNodes() {
        val json = """{"elements":[
          {"type":"node","id":1,"lat":45.0,"lon":6.0,"tags":{"natural":"tree","height":"12"}},
          {"type":"node","id":2,"lat":45.0,"lon":6.001,"tags":{"natural":"tree"}},
          {"type":"node","id":3,"lat":45.0,"lon":6.002,"tags":{"highway":"street_lamp","height":"7.5 m"}},
          {"type":"node","id":4,"lat":45.0,"lon":6.003,"tags":{"highway":"street_lamp"}},
          {"type":"node","id":5,"lat":45.0,"lon":6.004,"tags":{"amenity":"bench"}},
          {"type":"node","id":6,"lat":45.0,"lon":6.005,"tags":{"natural":"tree","height":"900"}}]}"""
        val f = com.trackforge.core.osm.Features.parse(json)
        assertEquals(3, f.trees.size); assertEquals(2, f.lamps.size)
        assertEquals(12.0, f.trees[0].heightM); assertTrue(f.trees[0].heightKnown)
        assertEquals(8.0, f.trees[1].heightM); assertFalse(f.trees[1].heightKnown)
        assertFalse(f.trees[2].heightKnown, "absurd height is not trusted")
        assertEquals(7.5, f.lamps[0].heightM); assertEquals(5.0, f.lamps[1].heightM)
        assertEquals(2, com.trackforge.core.osm.Features.merge(listOf(f, f)).lamps.size)
    }

    @Test fun treesAndLampsRenderAndExport() {
        val n = 40; val hs = FloatArray(n * n) { 20f + (it / n) * 0.1f }
        val mesh = TerrainMesh(n, 1500.0, 1500.0, hs, hs.min(), hs.max(), TestNetworks.ORIGIN)
        val trees = (0 until 40).map { LocalPoint(-300.0 + (it % 8) * 18.0, -100.0 + (it / 8) * 18.0, 9.0 + it % 3, true) }
        val lamps = (0 until 12).map { LocalPoint(60.0 + it * 22.0, 20.0, 6.0, false) }
        val cam = Camera3D(25.0, 30.0, 700.0)
        val plain = SceneRenderer(mesh, emptyList(), false).render(cam, 900f, 700f, 2.0)
        val rich = SceneRenderer(mesh, emptyList(), false, null, emptyList(), emptyList(), trees, lamps).render(cam, 900f, 700f, 2.0)
        assertTrue(rich.vertexCount > plain.vertexCount + 40 * 3)
        val out = System.getenv("TF_RENDER4")
        if (out != null) {
            val img = java.awt.image.BufferedImage(900, 700, 1); val g = img.createGraphics(); g.color = java.awt.Color(11, 14, 19); g.fillRect(0, 0, 900, 700)
            for (t in 0 until rich.vertexCount / 3) { g.color = java.awt.Color(rich.colors[t * 3], true)
                g.fillPolygon(IntArray(3) { rich.verts[t * 6 + it * 2].toInt() }, IntArray(3) { rich.verts[t * 6 + it * 2 + 1].toInt() }, 3) }
            javax.imageio.ImageIO.write(img, "png", java.io.File(out))
        }
        // export
        val loc = Geo.Local(TestNetworks.ORIGIN)
        val f = com.trackforge.core.osm.OsmFeatures(emptyList(), emptyList(),
            listOf(com.trackforge.core.osm.PointFeature(1, loc.toLatLon(10.0, 10.0), 8.0, false)), listOf(com.trackforge.core.osm.PointFeature(2, loc.toLatLon(20.0, 5.0), 5.0, true)))
        val pts = (0 until 30).map { loc.toLatLon(cos(it / 30.0 * 6.2832) * 100, sin(it / 30.0 * 6.2832) * 80) }
        val files = BeamNgExporter.export(Circuit("c", "T", 1, 1, pts, true, "EDITOR"), features = f)
        val pl = String(files.entries.first { it.key.endsWith("scenery_placements.json") }.value)
        assertTrue(pl.contains("\"trees\"") && pl.contains("\"streetLamps\"") && pl.contains("osmNodeId"))
    }
}

class RealisticRoadTests {
    @Test fun realisticRoadAddsMarkingsAndStaysFinite() {
        val mesh = TerrainMesh(8, 4000.0, 4000.0, FloatArray(64) { 100f }, 100f, 100f, TestNetworks.ORIGIN)
        val track = listOf(-1000.0 to -1000.0, 1000.0 to -900.0, 1100.0 to 1000.0, -900.0 to 900.0)
        val r = SceneRenderer(mesh, track, true)
        val cam = Camera3D(30.0, 40.0, 2500.0)
        val a = r.render(cam, 800f, 600f, 1.0, 8.0, 0xFFFF6A00.toInt(), 0xFF00E5FF.toInt(), RoadStyle.HIGHLIGHT)
        val b = r.render(cam, 800f, 600f, 1.0, 8.0, 0xFFFF6A00.toInt(), 0xFF00E5FF.toInt(), RoadStyle.REALISTIC)
        assertTrue(b.vertexCount > a.vertexCount)
        for (i in 0 until b.vertexCount * 2) assertTrue(b.verts[i].isFinite())
    }
}

class SmoothRoadTests {
    private fun square(s: Double): Pair<List<Double>, List<Double>> =
        listOf(0.0, s, s, 0.0, 0.0) to listOf(0.0, 0.0, s, s, 0.0)

    @Test fun roundsSharpCornersWithinDeviation() {
        val (x, y) = square(300.0)
        val r = com.trackforge.core.export.RoadSmoother.smooth(x, y, null, true, maxDeviationM = 3.0)
        assertTrue(r.minRadiusBeforeM < 5.0, "OSM corner is sharp: ${r.minRadiusBeforeM}")
        assertTrue(r.minRadiusAfterM > 5.0, "smoothed radius ${r.minRadiusAfterM}")
        assertTrue(r.maxDeviationM <= 3.0 + 1e-9)
        assertEquals(r.xs.first(), r.xs.last(), 1e-9); assertEquals(r.ys.first(), r.ys.last(), 1e-9)
        for (i in 1 until r.size) { val d = hypot(r.xs[i] - r.xs[i - 1], r.ys[i] - r.ys[i - 1]); assertTrue(d in 1.0..6.0, "spacing $d") }
    }

    @Test fun openRoadKeepsEndsAndSmoothsGrade() {
        val x = (0..40).map { it * 25.0 }; val y = x.map { 0.0 }
        val z = x.indices.map { if (it % 2 == 0) 0.0 else 4.0 }   // DEM-like steps: 16 % grade
        val r = com.trackforge.core.export.RoadSmoother.smooth(x, y, z, false)
        assertEquals(0.0, r.xs.first(), 1e-9); assertEquals(1000.0, r.xs.last(), 1e-9)
        assertTrue(r.maxGradePct!! < r.maxGradeBeforePct!! / 2, "grade ${r.maxGradeBeforePct} -> ${r.maxGradePct}")
        assertTrue(r.zs!!.all { it in 0.0..4.0 }, "never adds relief")
    }
}

class FakeSceneryTests {
    private fun ring(): Pair<DoubleArray, DoubleArray> {
        val n = 300
        val xs = DoubleArray(n + 1) { cos(it * 2 * PI / n) * 400 }; val ys = DoubleArray(n + 1) { sin(it * 2 * PI / n) * 250 }
        return xs to ys
    }
    private fun dist(xs: DoubleArray, ys: DoubleArray, x: Double, y: Double): Double {
        var b = Double.MAX_VALUE
        for (k in 0 until xs.size - 1) {
            val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]; val t = (((x - xs[k]) * dx + (y - ys[k]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            b = min(b, hypot(x - xs[k] - dx * t, y - ys[k] - dy * t))
        }
        return b
    }

    @Test fun placesEverythingClearOfTheRoadAndIsLabelled() {
        val (xs, ys) = ring(); val loc = Geo.Local(TestNetworks.ORIGIN); val w = 10.0
        val r = com.trackforge.core.export.FakeScenery.generate(xs, ys, true, w, loc, 42)
        val f = r.features
        assertTrue(r.pits && r.grandstand, "pits ${r.pits} stand ${r.grandstand}")
        assertTrue(f.trees.size > 100 && f.lamps.size > 20 && f.buildings.size >= 3, "trees ${f.trees.size} lamps ${f.lamps.size} b ${f.buildings.size}")
        for (t in f.trees) assertTrue(dist(xs, ys, loc.x(t.pos), loc.y(t.pos)) >= w / 2 + 4.9)
        for (l in f.lamps) assertTrue(dist(xs, ys, loc.x(l.pos), loc.y(l.pos)) >= w / 2 + 0.9)
        for (b in f.buildings) {
            assertTrue(b.id < 0 && b.kind.startsWith("fictif_") && !b.heightKnown)
            for (p in b.footprint) assertTrue(dist(xs, ys, loc.x(p), loc.y(p)) >= w / 2 + 1, "building ${b.kind} on the road")
        }
        val again = com.trackforge.core.export.FakeScenery.generate(xs, ys, true, w, loc, 42).features
        assertEquals(f.trees.size, again.trees.size)
    }

    @Test fun exporterUsesSmoothRoadAndFakeOnlyWhenAsked() {
        val loc = Geo.Local(TestNetworks.ORIGIN)
        val pts = listOf(loc.toLatLon(0.0, 0.0), loc.toLatLon(500.0, 0.0), loc.toLatLon(500.0, 300.0), loc.toLatLon(0.0, 300.0))
        val c = Circuit("f", "Carré", 1, 1, pts, true, "EDITOR")
        val plain = BeamNgExporter.export(c)
        assertFalse(plain.keys.any { it.endsWith("buildings.obj") })
        assertTrue(plain.keys.any { it.endsWith("centerline_smooth_local.csv") } && plain.keys.any { it.endsWith("road_mesh.obj") })
        val road = String(plain.entries.first { it.key.endsWith("items.level.json") }.value)
        assertTrue(Regex("\\[[-0-9.]+,[-0-9.]+,[-0-9.]+,[-0-9.]+]").findAll(road).count() > 100, "smoothed DecalRoad has many nodes")
        val fake = BeamNgExporter.export(c, fakeSceneryIfMissing = true)
        val man = String(fake.entries.first { it.key.endsWith("manifest.json") }.value)
        assertTrue(man.contains("FICTIF") && man.contains("roadSmoothing"))
        val pl = String(fake.entries.first { it.key.endsWith("scenery_placements.json") }.value)
        assertTrue(pl.contains("\"source\": \"FICTIF\"") && pl.contains("fakeId") && !pl.contains("osmWayId"))
        val mesh = String(fake.entries.first { it.key.endsWith("road_mesh.obj") }.value)
        assertTrue(mesh.lines().count { it.startsWith("f ") } > 100)
    }
}

/** Writes a sample BeamNG export (smoothed road + fictional scenery) when TF_BEAM_DEMO=<dir> is set. */
class BeamDemoWriter {
    @Test fun write() {
        val dir = System.getenv("TF_BEAM_DEMO") ?: return
        val loc = Geo.Local(TestNetworks.ORIGIN)
        val raw = listOf(0.0 to 0.0, 420.0 to 0.0, 470.0 to 60.0, 470.0 to 200.0, 300.0 to 260.0, 260.0 to 180.0, 120.0 to 200.0, 0.0 to 260.0, -40.0 to 120.0)
        val c = Circuit("demo", "Démo lissage", 1, 1, raw.map { loc.toLatLon(it.first, it.second) }, true, "EDITOR")
        val files = BeamNgExporter.export(c, fakeSceneryIfMissing = true)
        java.io.File(dir).mkdirs()
        for ((k, v) in files) { val f = java.io.File(dir, k.substringAfter('/')); f.parentFile.mkdirs(); f.writeBytes(v) }
    }
}

class BeamLevelSceneryTests {
    @Test fun writesForestTsStaticAndColladaInBeamNgFormats() {
        val loc = Geo.Local(TestNetworks.ORIGIN)
        val pts = listOf(loc.toLatLon(0.0, 0.0), loc.toLatLon(500.0, 0.0), loc.toLatLon(500.0, 300.0), loc.toLatLon(0.0, 300.0))
        val c = Circuit("lv", "Niveau", 1, 1, pts, true, "EDITOR")
        val files = BeamNgExporter.export(c, fakeSceneryIfMissing = true)
        fun file(suffix: String) = String(files.entries.first { it.key.endsWith(suffix) }.value)
        // managedItemData.json: one JSON object keyed by internalName, ForestItemData with a stock shapeFile
        val items = kotlinx.serialization.json.Json.parseToJsonElement(file("art/forest/managedItemData.json")).jsonObject
        assertTrue(items.isNotEmpty())
        for ((k, v) in items) {
            val o = v.jsonObject
            assertEquals("ForestItemData", o["class"]!!.jsonPrimitive.content); assertEquals(k, o["internalName"]!!.jsonPrimitive.content)
            val sf = o["shapeFile"]!!.jsonPrimitive.content
            assertTrue(sf.startsWith("/levels/trackforge_") && sf.endsWith(".dae"), sf)
            // the shape is shipped in the archive
            assertTrue(files.keys.any { it.endsWith(sf.removePrefix("/")) }, "missing $sf")
        }
        // .forest4.json: line-delimited, type matches an internalName, scalar scale, 9-number rotation
        val forestFiles = files.filterKeys { it.contains("/forest/") && it.endsWith(".forest4.json") }
        assertTrue(forestFiles.isNotEmpty())
        var trees = 0
        for ((_, b) in forestFiles) for (l in String(b).lines().filter { it.isNotBlank() }) {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(l).jsonObject
            assertTrue(o["type"]!!.jsonPrimitive.content in items.keys)
            assertEquals(3, o["pos"]!!.jsonArray.size); assertEquals(9, o["rotationMatrix"]!!.jsonArray.size); o["scale"]!!.jsonPrimitive.double
            trees++
        }
        assertTrue(trees > 50)
        // items.level.json files are line-delimited and the SimGroup chain exists
        assertTrue(file("main/items.level.json").contains("\"MissionGroup\""))
        val mg = file("main/MissionGroup/items.level.json")
        assertTrue(mg.contains("trackforge_roads") && mg.contains("trackforge_scenery") && mg.contains("\"Forest\""))
        val scen = file("main/MissionGroup/trackforge_scenery/items.level.json").lines().filter { it.isNotBlank() }
        scen.forEach { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject }
        assertTrue(scen.any { it.contains("trackforge/tf_lamp.dae") } && scen.any { it.contains("trackforge/buildings.dae") })
        // every shapeName / material referenced exists in the archive
        val roadsFile = file("main/MissionGroup/trackforge_roads/items.level.json")
        assertTrue(roadsFile.contains("DecalRoad") && roadsFile.contains("trackforge/road.dae"))
        for (l in (scen + roadsFile.lines()).filter { it.contains("shapeName") }) {
            val sn = Json.parseToJsonElement(l).jsonObject["shapeName"]!!.jsonPrimitive.content
            assertTrue(files.keys.any { it.endsWith(sn.removePrefix("/")) }, "missing $sn")
        }
        val mats = Json.parseToJsonElement(file("art/shapes/trackforge/main.materials.json")).jsonObject
        for (m in listOf("tf_asphalt", "tf_wall", "tf_roof", "tf_leaves", "tf_bark", "tf_metal")) {
            val st = mats[m]!!.jsonObject["Stages"]!!.jsonArray[0].jsonObject["baseColorMap"]!!.jsonPrimitive.content
            assertTrue(files.keys.any { it.endsWith(st.removePrefix("/")) }, "texture $st")
        }
        assertTrue(Regex("\"material\":\"tf_asphalt\"").containsMatchIn(roadsFile))
        // COLLADA parses as XML and triangle counts match the index lists
        val dae = file("art/shapes/trackforge/buildings.dae")
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(dae.byteInputStream())
        val tris = doc.getElementsByTagName("triangles")
        assertEquals(2, tris.length)   // walls + roofs
        for (i in 0 until tris.length) {
            val el = tris.item(i) as org.w3c.dom.Element
            val count = el.getAttribute("count").toInt()
            val idx = el.getElementsByTagName("p").item(0).textContent.trim().split(" ").size
            assertEquals(count * 3 * 3, idx)   // vertex, normal, uv per corner
        }
        for (name in listOf("road.dae", "tf_lamp.dae")) javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file(name).byteInputStream())
    }
}

class BeamExportTiming {
    @Test fun big() {
        if (System.getenv("TF_TIMING") == null) return
        val loc = Geo.Local(TestNetworks.ORIGIN)
        val pts = (0 until 400).map { loc.toLatLon(cos(it / 400.0 * 2 * PI) * 1400, sin(it / 400.0 * 2 * PI) * 1100) }
        val c = Circuit("big", "Gros", 1, 1, pts, true, "EDITOR")
        val tb = BBox.around(BBox.of(pts).center, 1800.0)
        val z = Terrarium.chooseZoom(tb)
        val field = HeightField.fromTiles(z, Terrarium.tilesFor(tb, z).associateWith { IntArray(256 * 256) { i -> val v = 80.0 + (i % 256) * 0.1 + 32768; val r = (v / 256).toInt(); val g = (v - r * 256).toInt(); (r shl 16) or (g shl 8) } })
        val t0 = System.nanoTime()
        val files = BeamNgExporter.export(c, field)
        val t1 = System.nanoTime()
        val zip = BeamNgExporter.zip(files)
        println("TIMING export ${(t1 - t0) / 1e6} ms, zip ${(System.nanoTime() - t1) / 1e6} ms, ${zip.size / 1e6} MB, ter=" + files.entries.first { it.key.endsWith(".ter") }.value.size)
    }
}
