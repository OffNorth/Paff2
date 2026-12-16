package com.trackforge.core.editor

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.Arc
import com.trackforge.core.graph.RoadGraph
import com.trackforge.core.model.Circuit
import com.trackforge.core.model.CircuitSource
import com.trackforge.core.model.TrackConfig

sealed class EditResult {
    data class Ok(val message: String) : EditResult()
    data class Error(val message: String) : EditResult()
    val ok get() = this is Ok
    val text get() = when (this) { is Ok -> message; is Error -> message }
}

/**
 * Builds a circuit by chaining real road sections. Two roads are only ever joined through the
 * actual OSM graph (shared nodes): there is no artificial straight link between unconnected roads.
 */
class CircuitBuilder(val graph: RoadGraph) {
    var arcs: List<Arc> = emptyList()
        private set
    private val undoStack = ArrayDeque<List<Arc>>()
    private val redoStack = ArrayDeque<List<Arc>>()

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val startNode: Long? get() = arcs.firstOrNull()?.start
    val endNode: Long? get() = arcs.lastOrNull()?.end
    val isClosed get() = arcs.size >= 2 && arcs.last().end == arcs.first().start ||
        (arcs.size == 1 && arcs[0].start == arcs[0].end)
    val lengthM get() = arcs.sumOf { it.edge.length }
    private val usedEdges get() = arcs.map { it.edge.id }.toSet()

    private fun commit(next: List<Arc>) {
        undoStack.addLast(arcs); redoStack.clear(); arcs = next
    }

    fun clear(): EditResult { if (arcs.isEmpty()) return EditResult.Error("Rien à effacer"); commit(emptyList()); return EditResult.Ok("Tracé effacé") }

    fun undo(): EditResult {
        if (undoStack.isEmpty()) return EditResult.Error("Rien à annuler")
        redoStack.addLast(arcs); arcs = undoStack.removeLast(); return EditResult.Ok("Annulé")
    }

    fun redo(): EditResult {
        if (redoStack.isEmpty()) return EditResult.Error("Rien à rétablir")
        undoStack.addLast(arcs); arcs = redoStack.removeLast(); return EditResult.Ok("Rétabli")
    }

    fun removeLast(): EditResult {
        if (arcs.isEmpty()) return EditResult.Error("Aucun segment")
        commit(arcs.dropLast(1)); return EditResult.Ok("Segment supprimé")
    }

    /** Handles a tap: starts the track, extends it with an adjacent road, or routes over real roads. */
    fun tap(p: LatLon, toleranceM: Double): EditResult {
        val (edge, _) = graph.nearestEdge(p, toleranceM) ?: return EditResult.Error("Aucune route à cet endroit (zoomez ou chargez les routes)")
        if (arcs.isEmpty()) {
            val a = when {
                edge.canForward -> Arc(edge, true)
                edge.canBackward -> Arc(edge, false)
                else -> return EditResult.Error("Route non praticable")
            }
            commit(listOf(a))
            return EditResult.Ok("Départ : ${edge.name ?: edge.highway}")
        }
        if (isClosed) return EditResult.Error("Circuit fermé : supprimez le dernier segment pour continuer")
        if (edge.id in usedEdges) return EditResult.Error("Tronçon déjà utilisé")
        val end = arcs.last().end
        graph.outgoing(end).firstOrNull { it.edge.id == edge.id }?.let {
            commit(arcs + it)
            return EditResult.Ok("+ ${edge.name ?: edge.highway} (${edge.length.toInt()} m)")
        }
        if (edge.from == end || edge.to == end) return EditResult.Error("Sens interdit sur ce tronçon")
        return routeTo(edge.id)
    }

    /** Joins the track to [edgeId] through the shortest sequence of real, connected road sections. */
    fun routeTo(edgeId: Int): EditResult {
        val edge = graph.edgeById[edgeId] ?: return EditResult.Error("Tronçon inconnu")
        val end = arcs.last().end
        val used = usedEdges
        var best: List<Arc>? = null
        var bestLen = Double.MAX_VALUE
        for (target in listOf(Arc(edge, true), Arc(edge, false)).filter { it.legal }) {
            val path = graph.shortestPath(end, target.start, used) ?: continue
            val total = path.sumOf { it.edge.length } + edge.length
            if (path.any { it.edge.id == edge.id }) continue
            if (total < bestLen) { bestLen = total; best = path + target }
        }
        val route = best ?: return EditResult.Error("Cette route n'est pas connectée à la fin du tracé")
        commit(arcs + route)
        return EditResult.Ok("Connecté via ${route.size - 1} tronçon(s) réel(s)")
    }

    /** Closes the loop using the shortest real road path from the end back to the start. */
    fun close(): EditResult {
        if (arcs.isEmpty()) return EditResult.Error("Tracez d'abord un segment")
        if (isClosed) return EditResult.Ok("Déjà fermé")
        val start = arcs.first().start; val end = arcs.last().end
        val path = graph.shortestPath(end, start, usedEdges)
            ?: return EditResult.Error("Aucun chemin routier ne ramène au départ (sans réutiliser un tronçon)")
        commit(arcs + path)
        return EditResult.Ok("Circuit fermé (+${path.size} tronçon(s), ${path.sumOf { it.edge.length }.toInt()} m)")
    }

    fun reverse(): EditResult {
        if (arcs.isEmpty()) return EditResult.Error("Aucun tracé")
        val rev = arcs.asReversed().map { it.reversed }
        if (rev.any { !it.legal }) return EditResult.Error("Impossible : sens unique sur ce circuit")
        commit(rev); return EditResult.Ok("Sens inversé")
    }

    fun points(): List<LatLon> {
        val pts = ArrayList<LatLon>()
        for (a in arcs) { val ap = a.points; if (pts.isEmpty()) pts.addAll(ap) else pts.addAll(ap.drop(1)) }
        if (isClosed && pts.size > 1 && Geo.distance(pts.first(), pts.last()) < 0.5) pts.removeAt(pts.size - 1)
        return pts
    }

    fun toCircuit(id: String, name: String, config: TrackConfig = TrackConfig(), now: Long = System.currentTimeMillis()): Circuit =
        Circuit(id, name, now, now, points(), isClosed, CircuitSource.EDITOR.name, config,
            wayIds = arcs.map { it.edge.wayId }.distinct())
}

/** Free-form vertex editing once a circuit has been "frozen" into points (manual modification). */
class PolylineEditor(points: List<LatLon>, val closed: Boolean) {
    var points: List<LatLon> = points
        private set
    private val undoStack = ArrayDeque<List<LatLon>>()
    private val redoStack = ArrayDeque<List<LatLon>>()
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    private fun commit(n: List<LatLon>) { undoStack.addLast(points); redoStack.clear(); points = n }
    fun undo(): Boolean { if (undoStack.isEmpty()) return false; redoStack.addLast(points); points = undoStack.removeLast(); return true }
    fun redo(): Boolean { if (redoStack.isEmpty()) return false; undoStack.addLast(points); points = redoStack.removeLast(); return true }

    /** Index of the vertex nearest to [p] within [maxM], or -1. */
    fun nearestVertex(p: LatLon, maxM: Double): Int {
        var best = -1; var bd = maxM
        for (i in points.indices) { val d = Geo.distance(p, points[i]); if (d < bd) { bd = d; best = i } }
        return best
    }

    fun move(index: Int, to: LatLon) { require(index in points.indices); commit(points.toMutableList().also { it[index] = to }) }
    fun delete(index: Int): Boolean {
        if (points.size <= 3) return false
        commit(points.toMutableList().also { it.removeAt(index) }); return true
    }

    /** Inserts a vertex at the projection of [p] onto the nearest segment. Returns the new index. */
    fun insertNear(p: LatLon, maxM: Double): Int {
        var best = -1; var bd = maxM; var hit: LatLon? = null
        val n = if (closed) points.size else points.size - 1
        for (i in 0 until n) {
            val h = Geo.pointToSegment(p, points[i], points[(i + 1) % points.size])
            if (h.distance < bd) { bd = h.distance; best = i; hit = h.point }
        }
        if (best < 0) return -1
        commit(points.toMutableList().also { it.add(best + 1, hit!!) })
        return best + 1
    }

    fun reverse() = commit(points.asReversed().toList())
}

object CircuitMerger {
    /** Joins two circuits end-to-end when their endpoints coincide (within [tolM]). */
    fun merge(a: Circuit, b: Circuit, name: String, id: String, tolM: Double = 5.0): Result<Circuit> {
        if (a.closed || b.closed) return Result.failure(IllegalArgumentException("Les circuits fermés ne peuvent pas être fusionnés"))
        val pa = a.orderedPoints(); val pb = b.orderedPoints()
        val combos = listOf(
            Triple(pa, pb, Geo.distance(pa.last(), pb.first())),
            Triple(pa, pb.asReversed(), Geo.distance(pa.last(), pb.last())),
            Triple(pa.asReversed(), pb, Geo.distance(pa.first(), pb.first())),
            Triple(pa.asReversed(), pb.asReversed(), Geo.distance(pa.first(), pb.last())),
        )
        val (first, second, d) = combos.minBy { it.third }
        if (d > tolM) return Result.failure(IllegalArgumentException("Les extrémités ne se rejoignent pas (écart ${d.toInt()} m)"))
        val joined = first + second.drop(1)
        val closes = Geo.distance(joined.first(), joined.last()) <= tolM && joined.size > 3
        val pts = if (closes) joined.dropLast(1) else joined
        val now = System.currentTimeMillis()
        return Result.success(Circuit(id, name, now, now, pts, closes, a.source, a.config, null, true, a.wayIds + b.wayIds))
    }
}
