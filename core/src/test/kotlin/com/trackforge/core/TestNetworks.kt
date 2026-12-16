package com.trackforge.core

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.RoadGraph
import com.trackforge.core.osm.Overpass
import kotlin.math.PI
import kotlin.math.sin

/** Builds Overpass-style `out geom` JSON for a wiggly grid (crossings share OSM nodes). */
object TestNetworks {
    val ORIGIN = LatLon(45.0, 6.0)
    private val loc = Geo.Local(ORIGIN)
    private var nextVertex = 100_000L

    fun crossingId(r: Int, c: Int, n: Int) = 1000L + r * n + c

    private class W(val id: Long, val tags: Map<String, String>, val nodes: List<Long>, val pts: List<LatLon>)

    private fun json(ways: List<W>): String = buildString {
        append("{\"version\":0.6,\"elements\":[")
        ways.forEachIndexed { i, w ->
            if (i > 0) append(',')
            append("{\"type\":\"way\",\"id\":${w.id},\"nodes\":[${w.nodes.joinToString(",")}],\"geometry\":[")
            append(w.pts.joinToString(",") { "{\"lat\":${it.lat},\"lon\":${it.lon}}" })
            append("],\"tags\":{")
            append(w.tags.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" })
            append("}}")
        }
        append("]}")
    }

    /** n x n grid, spacing metres apart, with wiggle amplitude metres between crossings. */
    fun gridJson(n: Int = 6, spacing: Double = 400.0, amp: Double = 70.0, extra: List<String> = emptyList()): String {
        val ways = ArrayList<W>()
        val sub = 8
        var wid = 1L
        for (r in 0 until n) {
            val nodes = ArrayList<Long>(); val pts = ArrayList<LatLon>()
            for (c in 0 until n) {
                for (k in 0 until sub) {
                    val x = c * spacing + spacing * k / sub
                    if (c == n - 1 && k > 0) break
                    val wig = if (k == 0) 0.0 else amp * sin(PI * k / sub) * (if ((r + c) % 2 == 0) 1 else -1)
                    nodes.add(if (k == 0) crossingId(r, c, n) else nextVertex++)
                    pts.add(loc.toLatLon(x, r * spacing + wig))
                }
            }
            ways.add(W(wid++, mapOf("highway" to if (r % 2 == 0) "tertiary" else "residential", "name" to "Rue R$r"), nodes, pts))
        }
        for (c in 0 until n) {
            val nodes = ArrayList<Long>(); val pts = ArrayList<LatLon>()
            for (r in 0 until n) {
                for (k in 0 until sub) {
                    val y = r * spacing + spacing * k / sub
                    if (r == n - 1 && k > 0) break
                    val wig = if (k == 0) 0.0 else amp * sin(PI * k / sub) * (if ((r + c) % 2 == 0) -1 else 1)
                    nodes.add(if (k == 0) crossingId(r, c, n) else nextVertex++)
                    pts.add(loc.toLatLon(c * spacing + wig, y))
                }
            }
            ways.add(W(wid++, mapOf("highway" to "secondary", "name" to "Avenue C$c"), nodes, pts))
        }
        // non-drivable / forbidden ways that must be filtered
        fun straight(id: Long, tags: Map<String, String>, y: Double): W {
            val a = nextVertex++; val b = nextVertex++
            return W(id, tags, listOf(a, b), listOf(loc.toLatLon(0.0, y), loc.toLatLon(300.0, y)))
        }
        ways.add(straight(9001, mapOf("highway" to "footway"), -300.0))
        ways.add(straight(9002, mapOf("highway" to "residential", "access" to "private"), -400.0))
        ways.add(straight(9003, mapOf("highway" to "tertiary", "motor_vehicle" to "no"), -500.0))
        ways.add(straight(9004, mapOf("highway" to "service", "service" to "parking_aisle"), -600.0))
        // a bridge crossing the grid WITHOUT a shared node: must never connect
        val a = nextVertex++; val b = nextVertex++
        ways.add(W(9005, mapOf("highway" to "primary", "bridge" to "yes"), listOf(a, b),
            listOf(loc.toLatLon(spacing * 0.5 + 37, -100.0), loc.toLatLon(spacing * 0.5 + 37, spacing * (n - 1) + 100.0))))
        return json(ways)
    }

    /** Two disconnected tiny networks. */
    fun islandsJson(): String {
        val ws = ArrayList<W>()
        fun line(id: Long, x0: Double, y0: Double, x1: Double, y1: Double, n0: Long, n1: Long) =
            W(id, mapOf("highway" to "residential"), listOf(n0, n1), listOf(loc.toLatLon(x0, y0), loc.toLatLon(x1, y1)))
        ws.add(line(1, 0.0, 0.0, 500.0, 0.0, 1, 2)); ws.add(line(2, 500.0, 0.0, 500.0, 500.0, 2, 3))
        ws.add(line(3, 5000.0, 0.0, 5500.0, 0.0, 10, 11))
        return json(ws)
    }

    fun oneWayRingJson(): String {
        // square ring of 4 one-way ways (clockwise), 1 km sides, shared corner nodes
        fun p(x: Double, y: Double) = loc.toLatLon(x, y)
        val c = listOf(p(0.0, 0.0), p(0.0, 1000.0), p(1000.0, 1000.0), p(1000.0, 0.0))
        val ws = (0 until 4).map { i ->
            W(i + 1L, mapOf("highway" to "residential", "oneway" to "yes"), listOf(i + 1L, (i + 1) % 4 + 1L), listOf(c[i], c[(i + 1) % 4]))
        }
        return json(ws)
    }

    fun grid(n: Int = 6) = RoadGraph.build(Overpass.parse(gridJson(n)))
}
