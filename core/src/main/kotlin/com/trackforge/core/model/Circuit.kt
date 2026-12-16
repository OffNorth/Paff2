package com.trackforge.core.model

import com.trackforge.core.analysis.TrackAnalyzer
import com.trackforge.core.analysis.TrackStats
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import kotlinx.serialization.Serializable

@Serializable enum class BarrierType(val label: String) { NONE("Aucune"), ARMCO("Glissière"), TYRES("Pneus"), WALL("Mur") }
@Serializable enum class KerbType(val label: String) { NONE("Aucune"), FLAT("Plate"), RAISED("Surélevée") }
@Serializable enum class Direction(val label: String) { AS_DRAWN("Sens du tracé"), REVERSED("Sens inverse") }

@Serializable
data class PitZone(val startDist: Double, val endDist: Double, val rightSide: Boolean = true, val laneWidth: Double = 3.5)

@Serializable
data class TrackConfig(
    val trackWidth: Double = 8.0,
    val shoulderWidth: Double = 1.5,
    val kerbs: KerbType = KerbType.FLAT,
    val kerbWidth: Double = 1.0,
    val runoffWidth: Double = 10.0,
    val barriers: BarrierType = BarrierType.ARMCO,
    /** Distance along the track (m) of the start/finish line. */
    val startFinishDist: Double = 0.0,
    val direction: Direction = Direction.AS_DRAWN,
    /** Distances (m) from the start line of timing points (sectors). */
    val timingPoints: List<Double> = emptyList(),
    val pit: PitZone? = null,
)

enum class CircuitSource(val label: String) {
    EDITOR("Éditeur"), GENERATOR("Générateur"), IMPORT("Import"), DEMO("Démo (géométrie synthétique)")
}

@Serializable
data class Circuit(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val points: List<LatLon>,
    val closed: Boolean,
    val source: String,
    val config: TrackConfig = TrackConfig(),
    /** Altitudes parallel to [points]; null entries or null list = unknown. */
    val elevations: List<Double?>? = null,
    val manuallyEdited: Boolean = false,
    val wayIds: List<Long> = emptyList(),
    val notes: String = "",
) {
    val lengthM: Double get() = Geo.length(points) + if (closed && points.size > 1) Geo.distance(points.last(), points.first()) else 0.0

    /** Points in driving direction, as configured. */
    fun orderedPoints(): List<LatLon> = if (config.direction == Direction.REVERSED) points.asReversed() else points
    fun orderedElevations(): List<Double?>? = elevations?.let { if (config.direction == Direction.REVERSED) it.asReversed() else it }

    fun stats(): TrackStats = TrackAnalyzer.analyze(orderedPoints(), closed, orderedElevations())

    /** Closed circuits are exported with the first point repeated at the end. */
    fun pathForExport(): List<LatLon> = orderedPoints().let { if (closed && it.size > 1) it + it.first() else it }
    fun elevationsForExport(): List<Double?>? = orderedElevations()?.let { if (closed && it.size > 1) it + it.first() else it }
}
