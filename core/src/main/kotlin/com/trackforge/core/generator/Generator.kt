package com.trackforge.core.generator

import com.trackforge.core.analysis.CornerClass
import com.trackforge.core.analysis.TrackAnalyzer
import com.trackforge.core.analysis.TrackStats
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.Arc
import com.trackforge.core.graph.GraphEdge
import com.trackforge.core.graph.RoadGraph
import java.util.Random
import kotlin.math.*

enum class CircuitType(val label: String) {
    TECHNICAL("Circuit technique"), FAST("Circuit rapide"), MOUNTAIN("Circuit montagneux"),
    WINDING("Circuit sinueux"), URBAN("Circuit urbain"), RALLY("Circuit rallye"), MIXED("Circuit mixte")
}

enum class Difficulty(val label: String, val target: Int) {
    EASY("Facile", 15), MEDIUM("Moyenne", 38), HARD("Difficile", 62), EXTREME("Extrême", 88)
}

data class GeneratorParams(
    val center: LatLon,
    val radiusM: Double = 3000.0,
    val minLengthM: Double = 2000.0,
    val maxLengthM: Double = 8000.0,
    val type: CircuitType = CircuitType.MIXED,
    val desiredCorners: Int? = null,
    val difficulty: Difficulty? = null,
    /** Desired total ascent (m). Only used once altitudes are known. */
    val desiredGainM: Double? = null,
    val maxResults: Int = 10,
    val seed: Long = 42,
    val timeBudgetMs: Long = 10_000,
    /** Excludes residential / service / living streets from the search (faster, more "road-like" loops). */
    val avoidResidential: Boolean = false,
    /** Excludes roads with a posted limit at or below this value (km/h). Roads without a posted limit are kept. */
    val minSpeedLimitKmh: Int? = null,
    /** Way names (case-insensitive) that must not be used. */
    val excludedNames: Set<String> = emptySet(),
) {
    init {
        require(minLengthM > 0 && maxLengthM > minLengthM) { "Longueurs invalides" }
        require(radiusM in 200.0..MAX_RADIUS_M) { "Rayon hors limites (200 m – ${MAX_RADIUS_M.toInt()} m)" }
    }

    companion object { const val MAX_RADIUS_M = 15_000.0 }
}

data class Candidate(
    val arcs: List<Arc>,
    val points: List<LatLon>,
    val stats: TrackStats,
    val score: Double,
    val breakdown: Map<String, Double>,
    val edgeIds: Set<Int>,
    val elevationKnown: Boolean = false,
    /** Altitudes parallel to [points] when they were fetched (reused when saving: no second request). */
    val elevations: List<Double?>? = null,
) {
    val lengthM get() = stats.lengthM
    val wayIds: List<Long> get() = arcs.map { it.edge.wayId }.distinct()
}

class Generator(private val fullGraph: RoadGraph) {

    /**
     * Searches closed loops (no repeated junction, no repeated road section) between the length bounds.
     * Results are *road loops that look interesting*, not homologated race circuits.
     */
    fun generate(
        params: GeneratorParams,
        shouldStop: () -> Boolean = { false },
        progress: (String) -> Unit = {},
        /** Called regularly with the best loops found so far (live preview). */
        onPartial: (List<Candidate>) -> Unit = {},
    ): List<Candidate> {
        val t0 = System.currentTimeMillis()
        cache.clear()
        val excluded = params.excludedNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val lowClasses = setOf("residential", "service", "living_street", "unclassified_never")
        val graph = fullGraph.within(params.center, params.radiusM).filtered { e ->
            !(params.avoidResidential && e.highway in lowClasses) &&
                !(params.minSpeedLimitKmh != null && (e.maxspeedKmh ?: Int.MAX_VALUE) <= params.minSpeedLimitKmh) &&
                !(excluded.isNotEmpty() && e.name?.lowercase() in excluded)
        }.prunedDeadEnds()
        if (graph.edges.isEmpty()) return emptyList()
        progress("Graphe : ${graph.nodes.size} carrefours, ${graph.edges.size} tronçons")

        val curv = HashMap<Int, Double>()
        for (e in graph.edges) curv[e.id] = curviness(e)
        val rnd = Random(params.seed)

        val starts = graph.nodes.values.filter { graph.degree(it.id) >= 2 }
            .map { it to graph.degree(it.id) + rnd.nextDouble() }   // key drawn once per node (a random key inside the comparator breaks sorting)
            .sortedByDescending { it.second }.map { it.first }
        val found = HashMap<Set<Int>, List<Arc>>()
        val maxRaw = 1500
        var si = 0
        for (st in starts) {
            if (shouldStop() || System.currentTimeMillis() - t0 > params.timeBudgetMs || found.size >= maxRaw) break
            si++
            searchFrom(graph, st.id, params, rnd, curv, found, 25, 20_000, t0, shouldStop)
            if (si % 10 == 0) {
                progress("Recherche : ${found.size} boucles depuis $si points de départ")
                if (found.isNotEmpty()) onPartial(select(found, cache, params, 4))
            }
        }
        progress("Évaluation de ${found.size} boucles…")

        // evaluation is cheap, so it is not skipped on cancel: "stop" keeps the best loops found so far
        val chosen = select(found, cache, params, params.maxResults)
        progress("${chosen.size} circuits retenus")
        return chosen
    }

    private val cache = HashMap<Set<Int>, Candidate>()

    /** Scores every found loop (cached) and keeps the best non-overlapping ones. */
    private fun select(found: Map<Set<Int>, List<Arc>>, cache: HashMap<Set<Int>, Candidate>, params: GeneratorParams, max: Int): List<Candidate> {
        val evaluated = found.map { (edgeSet, arcs) -> cache.getOrPut(edgeSet) { evaluate(arcs, edgeSet, params) } }.sortedByDescending { it.score }
        val chosen = ArrayList<Candidate>()
        for (c in evaluated) {   // greedy de-duplication: reject loops sharing too much road with a better one
            if (chosen.size >= max) break
            if (chosen.none { overlap(it, c) > 0.5 }) chosen.add(c)
        }
        return chosen
    }

    private fun overlap(a: Candidate, b: Candidate): Double {
        var inter = 0.0; var uni = 0.0
        val all = a.arcs.map { it.edge } + b.arcs.map { it.edge }
        val lens = all.associate { it.id to it.length }
        for (id in a.edgeIds + b.edgeIds) {
            val l = lens[id] ?: 0.0
            uni += l
            if (id in a.edgeIds && id in b.edgeIds) inter += l
        }
        return if (uni == 0.0) 0.0 else inter / uni
    }

    private fun searchFrom(
        g: RoadGraph, start: Long, p: GeneratorParams, rnd: Random, curv: Map<Int, Double>,
        out: MutableMap<Set<Int>, List<Arc>>, maxLoops: Int, maxExpansions: Int, t0: Long, stop: () -> Boolean,
    ) {
        val startPos = g.nodes[start]!!.pos
        val path = ArrayList<Arc>()
        val visited = HashSet<Long>().apply { add(start) }
        val used = HashSet<Int>()
        val stack = ArrayDeque<Iterator<Arc>>()
        var len = 0.0
        var budget = maxExpansions
        var loops = 0
        stack.addLast(order(g, g.outgoing(start), p.type, rnd, curv).iterator())
        while (stack.isNotEmpty() && budget > 0 && loops < maxLoops) {
            if ((budget and 0x3FF) == 0 && (stop() || System.currentTimeMillis() - t0 > p.timeBudgetMs)) return
            val it = stack.last()
            if (!it.hasNext()) {
                stack.removeLast()
                if (path.isNotEmpty()) {
                    val a = path.removeAt(path.size - 1)
                    visited.remove(a.end); used.remove(a.edge.id); len -= a.edge.length
                }
                continue
            }
            val a = it.next(); budget--
            if (a.edge.id in used) continue
            val nl = len + a.edge.length
            if (nl > p.maxLengthM) continue
            if (path.isNotEmpty() && uTurn(path.last(), a)) continue
            if (a.end == start) {
                if (path.isNotEmpty() && nl >= p.minLengthM) {
                    val loop = path + a
                    val key = loop.map { x -> x.edge.id }.toSet()
                    if (key !in out) { out[key] = loop; loops++ }
                }
                continue
            }
            if (a.end in visited) continue
            val back = Geo.distance(g.nodes[a.end]!!.pos, startPos)
            if (nl + back > p.maxLengthM) continue
            path.add(a); visited.add(a.end); used.add(a.edge.id); len = nl
            stack.addLast(order(g, g.outgoing(a.end), p.type, rnd, curv).iterator())
        }
    }

    private fun uTurn(prev: Arc, next: Arc): Boolean {
        val pa = prev.points; val na = next.points
        val h1 = Geo.bearing(pa[pa.size - 2], pa.last())
        val h2 = Geo.bearing(na[0], na[1])
        return abs(Geo.angleDiff(h1, h2)) > 150.0
    }

    private fun order(g: RoadGraph, arcs: List<Arc>, type: CircuitType, rnd: Random, curv: Map<Int, Double>): List<Arc> {
        if (arcs.size <= 1) return arcs
        return arcs.map { a -> a to rnd.nextDouble().pow(1.0 / max(0.05, weight(a.edge, type, curv[a.edge.id] ?: 0.0))) }
            .sortedByDescending { it.second }.map { it.first }
    }

    private fun weight(e: GraphEdge, t: CircuitType, c: Double): Double {
        val cv = c * 100.0 // deg per 100 m
        val rank: Double = when (e.highway.removeSuffix("_link")) {
            "motorway" -> 6.0; "trunk" -> 5.0; "primary" -> 4.0; "secondary" -> 3.0; "tertiary" -> 2.0
            "unclassified" -> 1.5; "residential" -> 1.0; else -> 0.5
        }
        return when (t) {
            CircuitType.TECHNICAL -> 0.3 + cv / 20.0 + if (rank <= 2) 0.5 else 0.0
            CircuitType.WINDING -> 0.3 + cv / 15.0
            CircuitType.MOUNTAIN -> 0.3 + cv / 25.0 + if (rank in 1.0..3.0) 0.3 else 0.0
            CircuitType.FAST -> 0.4 + rank / 3.0 - cv / 80.0
            CircuitType.URBAN -> if (rank in 1.0..3.0) 1.5 else 0.3
            CircuitType.RALLY -> 0.3 + (if (!e.paved || e.highway == "track") 2.0 else 0.0) + cv / 40.0
            CircuitType.MIXED -> 1.0
        }
    }

    /** Sum of absolute heading changes per metre along the edge (deg/m). */
    private fun curviness(e: GraphEdge): Double {
        val g = Geo.resample(e.geometry, 10.0)
        if (g.size < 3) return 0.0
        var s = 0.0
        for (i in 2 until g.size) s += abs(Geo.angleDiff(Geo.bearing(g[i - 2], g[i - 1]), Geo.bearing(g[i - 1], g[i])))
        return s / max(1.0, e.length)
    }

    fun evaluate(arcs: List<Arc>, edgeSet: Set<Int>, p: GeneratorParams, elevations: List<Double?>? = null): Candidate {
        val pts = ArrayList<LatLon>()
        for (a in arcs) { val ap = a.points; if (pts.isEmpty()) pts.addAll(ap) else pts.addAll(ap.drop(1)) }
        if (pts.size > 1 && Geo.distance(pts.first(), pts.last()) < 0.5) pts.removeAt(pts.size - 1)
        val stats = TrackAnalyzer.analyze(pts, true, elevations)
        val (score, br) = score(arcs, stats, p)
        return Candidate(arcs, pts, stats, score, br, edgeSet, stats.elevation != null)
    }

    /** Re-scores a candidate after altitudes were fetched (same geometry, now with elevation). */
    fun rescoreWithElevation(c: Candidate, elevations: List<Double?>, p: GeneratorParams): Candidate {
        val stats = TrackAnalyzer.analyze(c.points, true, elevations)
        val (score, br) = score(c.arcs, stats, p)
        return c.copy(stats = stats, score = score, breakdown = br, elevationKnown = stats.elevation != null, elevations = elevations)
    }

    private fun trap(x: Double, lo: Double, a: Double, b: Double, hi: Double): Double = when {
        x <= lo || x >= hi -> 0.0
        x < a -> (x - lo) / (a - lo)
        x <= b -> 1.0
        else -> (hi - x) / (hi - b)
    }

    private fun score(arcs: List<Arc>, s: TrackStats, p: GeneratorParams): Pair<Double, Map<String, Double>> {
        val km = s.lengthKm
        val cpk = s.cornersPerKm
        val mid = (p.minLengthM + p.maxLengthM) / 2
        val half = (p.maxLengthM - p.minLengthM) / 2
        val length = 1.0 - 0.5 * min(1.0, abs(s.lengthM - mid) / half)
        val density = when (p.type) {
            CircuitType.TECHNICAL -> trap(cpk, 2.0, 7.0, 14.0, 24.0)
            CircuitType.WINDING -> trap(cpk, 2.0, 6.0, 12.0, 22.0)
            CircuitType.FAST -> trap(cpk, -1.0, 0.5, 4.0, 9.0)
            CircuitType.MOUNTAIN -> trap(cpk, 1.0, 5.0, 11.0, 20.0)
            CircuitType.URBAN -> trap(cpk, 2.0, 5.0, 11.0, 20.0)
            CircuitType.RALLY -> trap(cpk, 1.0, 5.0, 12.0, 22.0)
            CircuitType.MIXED -> trap(cpk, 0.5, 3.0, 9.0, 18.0)
        }
        val straight = min(1.0, s.longestStraightM / 800.0)
        val straightScore = if (p.type == CircuitType.FAST) straight else if (p.type == CircuitType.TECHNICAL) 1.0 - 0.5 * straight else 0.5 + 0.25 * straight
        val hairpinPerKm = if (km > 0) s.hairpinCount / km else 0.0
        val tech = min(1.0, hairpinPerKm / 1.0) * 0.5 + (if (s.corners.isEmpty()) 0.0 else 1.0 - min(1.0, s.corners.map { it.minRadius }.average() / 120.0)) * 0.5
        val fastShare = if (s.corners.isEmpty()) 0.0 else s.fastCornerCount.toDouble() / s.corners.size
        val variety = s.curvatureVariety
        var sharp = 0; var sameRoad = 0
        for (i in arcs.indices) {
            val a = arcs[i]; val b = arcs[(i + 1) % arcs.size]
            val ap = a.points; val bp = b.points
            val d = abs(Geo.angleDiff(Geo.bearing(ap[ap.size - 2], ap.last()), Geo.bearing(bp[0], bp[1])))
            if (d > 100) sharp++
            if (a.edge.wayId == b.edge.wayId || (a.edge.name != null && a.edge.name == b.edge.name) || (a.edge.ref != null && a.edge.ref == b.edge.ref)) sameRoad++
        }
        val continuity = (1.0 - sharp.toDouble() / max(1, arcs.size) * 1.2).coerceIn(0.0, 1.0) * 0.7 + (sameRoad.toDouble() / max(1, arcs.size)) * 0.3
        val pavedShare = arcs.filter { it.edge.paved }.sumOf { it.edge.length } / max(1.0, arcs.sumOf { it.edge.length })
        val surface = if (p.type == CircuitType.RALLY) 1.0 - pavedShare * 0.5 else pavedShare
        val urbanShare = arcs.filter { it.edge.highway.removeSuffix("_link") in setOf("residential", "tertiary", "secondary", "unclassified") }.sumOf { it.edge.length } / max(1.0, arcs.sumOf { it.edge.length })

        val elevScore: Double
        val ele = s.elevation
        elevScore = if (ele == null) 0.5 else {
            val gpk = ele.gainM / max(0.5, km)
            val want = p.desiredGainM?.let { it / max(0.5, km) }
            when {
                want != null -> 1.0 - min(1.0, abs(gpk - want) / max(15.0, want))
                p.type == CircuitType.MOUNTAIN -> min(1.0, gpk / 40.0)
                else -> 0.5
            }
        }
        val cornerFit = p.desiredCorners?.let { 1.0 - min(1.0, abs(s.cornerCount - it).toDouble() / max(5, it)) } ?: 0.5
        val diffFit = p.difficulty?.let { 1.0 - min(1.0, abs(s.difficulty - it.target) / 50.0) } ?: 0.5

        val br = linkedMapOf(
            "Longueur" to length, "Densité de virages" to density, "Lignes droites" to straightScore,
            "Intérêt technique" to tech, "Variété des courbures" to variety, "Continuité" to continuity,
            "Revêtement" to surface, "Dénivelé" to elevScore, "Virages souhaités" to cornerFit, "Difficulté" to diffFit,
        )
        val w = when (p.type) {
            CircuitType.TECHNICAL -> mapOf("Intérêt technique" to 3.0, "Densité de virages" to 3.0, "Variété des courbures" to 1.5)
            CircuitType.FAST -> mapOf("Lignes droites" to 3.0, "Densité de virages" to 2.0, "Continuité" to 2.5)
            CircuitType.MOUNTAIN -> mapOf("Dénivelé" to 3.0, "Intérêt technique" to 2.0, "Densité de virages" to 1.5)
            CircuitType.WINDING -> mapOf("Densité de virages" to 3.0, "Variété des courbures" to 2.5, "Continuité" to 1.5)
            CircuitType.URBAN -> mapOf("Densité de virages" to 2.0, "Continuité" to 1.0)
            CircuitType.RALLY -> mapOf("Revêtement" to 3.0, "Densité de virages" to 2.0, "Variété des courbures" to 1.5)
            CircuitType.MIXED -> mapOf("Variété des courbures" to 2.5, "Densité de virages" to 1.5)
        }
        val base = mapOf("Longueur" to 1.5, "Continuité" to 2.0, "Densité de virages" to 1.0, "Lignes droites" to 0.8,
            "Intérêt technique" to 1.0, "Variété des courbures" to 1.0, "Revêtement" to 0.8, "Dénivelé" to 0.6,
            "Virages souhaités" to (if (p.desiredCorners != null) 2.5 else 0.0), "Difficulté" to (if (p.difficulty != null) 2.5 else 0.0))
        var sum = 0.0; var wsum = 0.0
        for ((k, v) in br) { val wk = (w[k] ?: 0.0) + (base[k] ?: 0.0); sum += v * wk; wsum += wk }
        var score = 100.0 * sum / wsum
        if (p.type == CircuitType.URBAN) score *= (0.6 + 0.4 * urbanShare)
        return score to br
    }
}
