package com.trackforge.core.graph

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.osm.RoadWay
import java.util.PriorityQueue

class GraphNode(val id: Long, val pos: LatLon)

/**
 * A stretch of road between two junctions (or dead ends). Geometry runs from [from] to [to].
 * [canForward]/[canBackward] encode one-way restrictions.
 */
class GraphEdge(
    val id: Int,
    val wayId: Long,
    val from: Long,
    val to: Long,
    val geometry: List<LatLon>,
    val highway: String,
    val name: String?,
    val ref: String?,
    val surface: String?,
    val maxspeedKmh: Int?,
    val canForward: Boolean,
    val canBackward: Boolean,
    val roundabout: Boolean,
) {
    val length: Double = Geo.length(geometry)
    val paved: Boolean get() = surface == null || surface in PAVED
    val bbox: BBox = BBox.of(geometry)

    companion object {
        val PAVED = setOf("asphalt", "paved", "concrete", "concrete:plates", "concrete:lanes",
            "paving_stones", "sett", "cobblestone", "metal")
    }
}

/** An edge traversed in a given direction. */
data class Arc(val edge: GraphEdge, val forward: Boolean) {
    val start: Long get() = if (forward) edge.from else edge.to
    val end: Long get() = if (forward) edge.to else edge.from
    val points: List<LatLon> get() = if (forward) edge.geometry else edge.geometry.asReversed()
    val reversed: Arc get() = Arc(edge, !forward)
    val legal: Boolean get() = if (forward) edge.canForward else edge.canBackward
}

class RoadGraph(val nodes: Map<Long, GraphNode>, val edges: List<GraphEdge>) {
    private val incident: Map<Long, List<GraphEdge>>
    val edgeById: Map<Int, GraphEdge> = edges.associateBy { it.id }

    init {
        val m = HashMap<Long, MutableList<GraphEdge>>()
        for (e in edges) {
            m.getOrPut(e.from) { ArrayList(3) }.add(e)
            if (e.to != e.from) m.getOrPut(e.to) { ArrayList(3) }.add(e)
        }
        incident = m
    }

    fun edgesAt(node: Long): List<GraphEdge> = incident[node] ?: emptyList()

    /** Legal arcs leaving [node]. */
    fun outgoing(node: Long): List<Arc> {
        val res = ArrayList<Arc>(4)
        for (e in edgesAt(node)) {
            if (e.from == node && e.canForward) res.add(Arc(e, true))
            if (e.to == node && e.canBackward) res.add(Arc(e, false))
        }
        return res
    }

    fun degree(node: Long) = edgesAt(node).size

    /** Edge nearest to [p] within [maxDistM], with the hit location. */
    fun nearestEdge(p: LatLon, maxDistM: Double): Pair<GraphEdge, Double>? {
        var best: GraphEdge? = null
        var bestD = maxDistM
        val dLat = maxDistM / 111_000.0
        val dLon = dLat / Math.cos(Math.toRadians(p.lat)).coerceAtLeast(0.01)
        for (e in edges) {
            val b = e.bbox
            if (p.lat < b.south - dLat || p.lat > b.north + dLat || p.lon < b.west - dLon || p.lon > b.east + dLon) continue
            val g = e.geometry
            for (i in 1 until g.size) {
                val h = Geo.pointToSegment(p, g[i - 1], g[i])
                if (h.distance < bestD) { bestD = h.distance; best = e }
            }
        }
        return best?.let { it to bestD }
    }

    /** Dijkstra over legal arcs. Returns arcs from [from] to [to], or null when unreachable. */
    fun shortestPath(from: Long, to: Long, forbiddenEdges: Set<Int> = emptySet(), maxLength: Double = Double.MAX_VALUE): List<Arc>? {
        if (from == to) return emptyList()
        val dist = HashMap<Long, Double>()
        val prev = HashMap<Long, Arc>()
        val pq = PriorityQueue<Pair<Long, Double>>(compareBy { it.second })
        dist[from] = 0.0
        pq.add(from to 0.0)
        while (pq.isNotEmpty()) {
            val (n, d) = pq.poll()
            if (d > (dist[n] ?: Double.MAX_VALUE)) continue
            if (n == to) break
            if (d > maxLength) break
            for (a in outgoing(n)) {
                if (a.edge.id in forbiddenEdges) continue
                val nd = d + a.edge.length
                if (nd < (dist[a.end] ?: Double.MAX_VALUE)) {
                    dist[a.end] = nd; prev[a.end] = a
                    pq.add(a.end to nd)
                }
            }
        }
        if (to !in prev) return null
        val path = ArrayList<Arc>()
        var cur = to
        while (cur != from) { val a = prev[cur]!!; path.add(a); cur = a.start }
        path.reverse()
        return path
    }

    /** Sub-graph restricted to edges entirely within [radiusM] of [center]. */
    fun filtered(keepEdge: (GraphEdge) -> Boolean): RoadGraph {
        val keep = edges.filter(keepEdge)
        val ids = HashSet<Long>()
        keep.forEach { ids.add(it.from); ids.add(it.to) }
        return RoadGraph(nodes.filterKeys { it in ids }, keep)
    }

    fun within(center: LatLon, radiusM: Double): RoadGraph {
        val keep = edges.filter { e -> e.geometry.all { Geo.distance(center, it) <= radiusM } }
        val ids = HashSet<Long>()
        keep.forEach { ids.add(it.from); ids.add(it.to) }
        return RoadGraph(nodes.filterKeys { it in ids }, keep)
    }

    /** Iteratively removes dead-end edges (degree-1 nodes) that can never belong to a loop. */
    fun prunedDeadEnds(): RoadGraph {
        var cur = edges
        while (true) {
            val deg = HashMap<Long, Int>()
            for (e in cur) {
                deg.merge(e.from, 1, Int::plus)
                if (e.to != e.from) deg.merge(e.to, 1, Int::plus) else deg.merge(e.to, 1, Int::plus)
            }
            val next = cur.filter { (deg[it.from] ?: 0) > 1 && (deg[it.to] ?: 0) > 1 }
            if (next.size == cur.size) break
            cur = next
        }
        val ids = HashSet<Long>()
        cur.forEach { ids.add(it.from); ids.add(it.to) }
        return RoadGraph(nodes.filterKeys { it in ids }, cur)
    }

    val totalLength: Double get() = edges.sumOf { it.length }

    companion object {
        /**
         * Builds the topological graph. Junctions are way endpoints and OSM nodes shared by several ways
         * (or visited twice by one way). Two roads only connect when they share an actual OSM node:
         * crossings without a shared node (bridges/tunnels) are never joined.
         */
        fun build(ways: List<RoadWay>): RoadGraph {
            val useCount = HashMap<Long, Int>()
            for (w in ways) for (n in w.nodeIds) useCount.merge(n, 1, Int::plus)
            val nodePos = HashMap<Long, LatLon>()
            val edges = ArrayList<GraphEdge>()
            var nextId = 0
            for (w in ways) {
                for (i in w.nodeIds.indices) nodePos[w.nodeIds[i]] = w.geometry[i]
                val fwdOk = !w.onewayBackward
                val bwdOk = !w.onewayForward
                var startIdx = 0
                for (i in 1 until w.nodeIds.size) {
                    val isCut = i == w.nodeIds.size - 1 || (useCount[w.nodeIds[i]] ?: 0) > 1
                    if (!isCut) continue
                    val geom = w.geometry.subList(startIdx, i + 1).toList()
                    if (geom.size >= 2) {
                        edges.add(
                            GraphEdge(nextId++, w.id, w.nodeIds[startIdx], w.nodeIds[i], geom, w.highway,
                                w.name, w.ref, w.surface, w.maxspeedKmh, fwdOk, bwdOk, w.isRoundabout)
                        )
                    }
                    startIdx = i
                }
            }
            val used = HashSet<Long>()
            edges.forEach { used.add(it.from); used.add(it.to) }
            val nodes = used.associateWith { GraphNode(it, nodePos[it]!!) }
            return RoadGraph(nodes, edges)
        }
    }
}
