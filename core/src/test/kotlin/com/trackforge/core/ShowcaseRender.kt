package com.trackforge.core

import com.trackforge.core.osm.AreaKind
import com.trackforge.core.terrain.*
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.Test

/** Synthetic demo scene (NOT real map data) rendered with the app's own renderer. Enabled with TF_SHOWCASE=<output dir>. */
class ShowcaseRender {
    @Test fun render() {
        val dir = System.getenv("TF_SHOWCASE") ?: return
        val size = 4200.0; val n = 160
        fun hAt(x: Double, y: Double): Double {
            val ridge = 70 * exp(-((x - 900) * (x - 900) + (y + 700) * (y + 700)) / (2 * 650.0 * 650.0))
            val hill2 = 45 * exp(-((x + 1100) * (x + 1100) + (y - 900) * (y - 900)) / (2 * 500.0 * 500.0))
            val rolling = 9 * sin(x / 310.0) * cos(y / 270.0) + 5 * sin((x + y) / 150.0)
            val valley = -22 * exp(-((x + 700) * (x + 700) + (y + 650) * (y + 650)) / (2 * 380.0 * 380.0))
            return 38 + ridge + hill2 + rolling + valley
        }
        val hs = FloatArray(n * n) { k -> hAt(-size / 2 + size * (k % n) / (n - 1), -size / 2 + size * (k / n) / (n - 1)).toFloat() }
        val mesh = TerrainMesh(n, size, size, hs, hs.min(), hs.max(), TestNetworks.ORIGIN)

        // closed circuit, ~3 km
        val track = (0 until 140).map { i ->
            val t = 2 * PI * i / 140
            val r = 1.0 + 0.22 * sin(3 * t + 0.6) + 0.12 * cos(5 * t)
            (cos(t) * 1050 * r - 100) to (sin(t) * 640 * r + 50)
        }
        fun distToTrack(x: Double, y: Double) = track.minOf { hypot(it.first - x, it.second - y) }

        val rnd = Random(11)
        // lake in the valley, woodland, village
        val lake = LocalArea((0 until 24).map { val a = 2 * PI * it / 24; (-700 + cos(a) * (330 + 40 * sin(3 * a))) to (-650 + sin(a) * (230 + 30 * cos(2 * a))) }, AreaKind.WATER)
        val wood1 = LocalArea((0 until 20).map { val a = 2 * PI * it / 20; (1000 + cos(a) * (420 + 60 * sin(4 * a))) to (-700 + sin(a) * (330 + 50 * cos(3 * a))) }, AreaKind.WOOD)
        val wood2 = LocalArea((0 until 18).map { val a = 2 * PI * it / 18; (-1150 + cos(a) * 300) to (900 + sin(a) * 250) }, AreaKind.WOOD)

        val buildings = ArrayList<LocalBuilding>()
        for (gx in 0 until 9) for (gy in 0 until 5) {
            val cx = -250.0 + gx * 62 + rnd.nextDouble(-6.0, 6.0); val cy = 780.0 + gy * 58 + rnd.nextDouble(-6.0, 6.0)
            if (distToTrack(cx, cy) < 45) continue
            val w = rnd.nextDouble(14.0, 28.0); val d = rnd.nextDouble(10.0, 20.0); val a = rnd.nextDouble(-0.25, 0.25)
            fun rot(px: Double, py: Double) = (cx + px * cos(a) - py * sin(a)) to (cy + px * sin(a) + py * cos(a))
            val ring = listOf(rot(-w / 2, -d / 2), rot(w / 2, -d / 2), rot(w / 2, d / 2), rot(-w / 2, d / 2))
            val known = rnd.nextInt(3) != 0
            buildings.add(LocalBuilding(ring, if (known) listOf(6.0, 9.0, 9.0, 12.0, 15.0, 21.0).random(rnd) else 6.0, known))
        }
        // a few larger L-shaped buildings (hall / school)
        buildings.add(LocalBuilding(listOf(520.0 to 880.0, 600.0 to 880.0, 600.0 to 910.0, 548.0 to 910.0, 548.0 to 960.0, 520.0 to 960.0), 11.0, true))
        buildings.add(LocalBuilding(listOf(-420.0 to 760.0, -340.0 to 760.0, -340.0 to 800.0, -420.0 to 800.0), 26.0, true))

        val trees = ArrayList<LocalPoint>()
        repeat(900) {
            val inWood = rnd.nextBoolean()
            val x = if (inWood) 1000 + rnd.nextDouble(-450.0, 450.0) else rnd.nextDouble(-1900.0, 1900.0)
            val y = if (inWood) -700 + rnd.nextDouble(-340.0, 340.0) else rnd.nextDouble(-1900.0, 1900.0)
            if (distToTrack(x, y) < 16 || hypot(x + 700, (y + 650) * 1.4) < 330 || buildings.any { b -> b.ring.any { hypot(it.first - x, it.second - y) < 14 } }) return@repeat
            trees.add(LocalPoint(x, y, rnd.nextDouble(7.0, 15.0), rnd.nextInt(4) == 0))
        }
        // alley of trees along a straight part
        for (k in 0 until 26) { val p = track[(k * 2) % track.size]; val q = track[(k * 2 + 1) % track.size]
            val dx = q.first - p.first; val dy = q.second - p.second; val l = hypot(dx, dy); if (l < 1) continue
            trees.add(LocalPoint(p.first - dy / l * 16, p.second + dx / l * 16, 10.0, true)) }
        val lamps = ArrayList<LocalPoint>()
        for (k in 0 until track.size step 2) { val p = track[k]; val q = track[(k + 1) % track.size]
            val dx = q.first - p.first; val dy = q.second - p.second; val l = hypot(dx, dy); if (l < 1) continue
            if (k in 20..70) lamps.add(LocalPoint(p.first + dy / l * 11, p.second - dx / l * 11, 7.0, k % 4 == 0)) }

        val renderer = SceneRenderer(mesh, track, true, null, buildings, listOf(lake, wood1, wood2), trees, lamps)
        fun shot(name: String, cam: Camera3D, w: Int, h: Int, exag: Double, trackW: Double) {
            val sc = renderer.render(cam, w.toFloat(), h.toFloat(), exag, trackW, road = RoadStyle.REALISTIC)
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(120, 168, 214), 0f, h * 0.55f, java.awt.Color(218, 232, 244)); g.fillRect(0, 0, w, h)
            for (t in 0 until sc.vertexCount / 3) {
                g.color = java.awt.Color(sc.colors[t * 3], true)
                val xs = IntArray(3) { Math.round(sc.verts[t * 6 + it * 2]).toInt() }; val ys = IntArray(3) { Math.round(sc.verts[t * 6 + it * 2 + 1]).toInt() }
                g.fillPolygon(xs, ys, 3); g.drawPolygon(xs, ys, 3)   // outline hides hairline gaps between triangles
            }
            javax.imageio.ImageIO.write(img, "png", java.io.File(dir, name))
        }
        java.io.File(dir).mkdirs()
        shot("vue_aerienne.png", Camera3D(25.0, 34.0, 4300.0, 50.0), 1600, 900, 2.2, 18.0)
        // low view along the track
        val k = 36; val p = track[k]; val q = track[k + 4]
        val az = Math.toDegrees(atan2(-(q.first - p.first), q.second - p.second))
        shot("vue_survol.png", Camera3D(az, 9.0, 150.0, 70.0, p.first, p.second, 2.5), 1600, 900, 1.0, 8.0)
        shot("vue_village.png", Camera3D(200.0, 24.0, 520.0, 55.0, 130.0, 830.0, 4.0), 1600, 900, 1.0, 8.0)
        // start / finish line seen from behind, low
        val s0 = track[0]; val s1 = track[1]; val dl = hypot(s1.first - s0.first, s1.second - s0.second)
        val ux = (s1.first - s0.first) / dl; val uy = (s1.second - s0.second) / dl
        shot("vue_depart.png", Camera3D(Math.toDegrees(atan2(-ux, uy)), 16.0, 38.0, 62.0, s0.first + ux * 14, s0.second + uy * 14, 1.2), 1600, 900, 1.0, 8.0)
        println("SHOWCASE: ${buildings.size} bâtiments, ${trees.size} arbres, ${lamps.size} lampadaires, circuit ${track.zipWithNext { a, b -> hypot(a.first - b.first, a.second - b.second) }.sum().roundToInt()} m")
    }
}
