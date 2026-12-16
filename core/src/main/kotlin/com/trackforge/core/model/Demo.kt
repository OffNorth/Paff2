package com.trackforge.core.model

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import kotlin.math.*

/**
 * Demonstration circuits. IMPORTANT: they are synthetic parametric shapes placed at an arbitrary
 * location, NOT OpenStreetMap roads. They have no altitude (reported as unavailable).
 */
object Demo {
    private val ORIGIN = LatLon(45.0, 6.0)

    private fun curve(id: String, name: String, n: Int, f: (Double) -> Pair<Double, Double>): Circuit {
        val loc = Geo.Local(ORIGIN)
        val pts = (0 until n).map { i -> val (x, y) = f(2 * PI * i / n); loc.toLatLon(x, y) }
        return Circuit("demo-$id", "$name [DÉMO synthétique]", 0, 0, pts, true, CircuitSource.DEMO.name,
            notes = "Géométrie synthétique de démonstration, pas une route OpenStreetMap.")
    }

    fun all(): List<Circuit> = listOf(
        curve("oval", "Ovale rapide", 400) { t -> 1100 * cos(t) to 500 * sin(t) },
        curve("tech", "Technique en trèfle", 900) { t ->
            val r = 450 + 160 * cos(3 * t); (r * cos(t)) to (r * sin(t))
        },
        curve("hairpins", "Épingles et enchaînements", 1200) { t ->
            val r = 520 + 110 * cos(5 * t) + 60 * sin(2 * t); (r * 1.4 * cos(t)) to (r * sin(t))
        },
    )
}
