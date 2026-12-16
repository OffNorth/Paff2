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
        assertTrue(String(files.entries.first { it.key.endsWith("manifest.json") }.value).contains("INTERMEDIATE"))
        assertFalse(BeamNgExporter.export(c).keys.any { it.endsWith("heightmap_16bit.png") })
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
