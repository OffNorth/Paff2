package com.trackforge.core.analysis

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import kotlinx.serialization.Serializable
import kotlin.math.*

enum class CornerClass(val label: String) {
    HAIRPIN("Épingle"), TIGHT("Serré"), MEDIUM("Moyen"), FAST("Rapide")
}

@Serializable
data class Corner(
    val index: Int,
    val startDist: Double,
    val endDist: Double,
    val angleDeg: Double,
    val left: Boolean,
    val minRadius: Double,
    val cls: CornerClass,
    /** Indicative max cornering speed from sqrt(mu*g*R), mu=[TrackAnalyzer.FRICTION]. Not a real racing speed. */
    val indicativeSpeedKmh: Double,
    val apex: LatLon,
)

@Serializable
data class Straight(val startDist: Double, val endDist: Double) { val length get() = endDist - startDist }

@Serializable
data class ProfilePoint(val dist: Double, val ele: Double)

@Serializable
data class ElevationStats(
    val gainM: Double,
    val lossM: Double,
    val minM: Double,
    val maxM: Double,
    val maxGradientPct: Double,
    val profile: List<ProfilePoint>,
)

@Serializable
data class TrackStats(
    val lengthM: Double,
    val closed: Boolean,
    val corners: List<Corner>,
    val straights: List<Straight>,
    val elevation: ElevationStats?,
    val difficulty: Int,
    val difficultyLabel: String,
    /** 0..1: diversity of corner classes and radii. */
    val curvatureVariety: Double,
    /** Missing data and hypotheses are reported here, never invented. */
    val warnings: List<String>,
) {
    val lengthKm get() = lengthM / 1000.0
    val cornerCount get() = corners.size
    val hairpinCount get() = corners.count { it.cls == CornerClass.HAIRPIN }
    val fastCornerCount get() = corners.count { it.cls == CornerClass.FAST }
    val straightCount get() = straights.size
    val longestStraightM get() = straights.maxOfOrNull { it.length } ?: 0.0
    val cornersPerKm get() = if (lengthM > 0) corners.size / lengthKm else 0.0
    val meanMinRadius get() = if (corners.isEmpty()) Double.NaN else corners.map { it.minRadius }.average()
}

object TrackAnalyzer {
    const val STEP = 5.0
    const val FRICTION = 0.8
    private const val WINDOW = 3                 // samples each side => ~30 m curvature window
    private const val CORNER_KAPPA = 1.0 / 250.0 // radius under 250 m = in a corner
    private const val STRAIGHT_KAPPA = 1.0 / 600.0
    const val MIN_CORNER_ANGLE = 15.0
    const val MIN_STRAIGHT_M = 100.0
    private const val ELE_STEP = 25.0
    private const val ELE_HYSTERESIS = 3.0

    fun analyze(points: List<LatLon>, closed: Boolean, elevations: List<Double?>? = null): TrackStats {
        val warnings = ArrayList<String>()
        val length0 = Geo.length(points) + if (closed && points.size > 1) Geo.distance(points.last(), points.first()) else 0.0
        if (points.size < 3 || length0 < 50) {
            return TrackStats(length0, closed, emptyList(), emptyList(), null, 0, "Indéterminée", 0.0,
                listOf("Tracé trop court pour une analyse."))
        }
        val ring = if (closed && Geo.distance(points.first(), points.last()) > 1.0) points + points.first() else points
        var s = Geo.resample(ring, STEP)
        if (closed && s.size > 2 && Geo.distance(s.first(), s.last()) < STEP * 0.6) s = s.dropLast(1)
        val n = s.size
        val k = WINDOW
        if (n < 2 * k + 3) {
            return TrackStats(length0, closed, emptyList(), emptyList(), elevationStats(points, closed, elevations, warnings),
                0, "Indéterminée", 0.0, warnings + "Tracé trop court pour une analyse de virages.")
        }
        // headings h[i]: from s[i] to s[i+1] (wrap for closed)
        val segCount = if (closed) n else n - 1
        val h = DoubleArray(segCount) { Geo.bearing(s[it], s[(it + 1) % n]) }
        // signed curvature kappa[i] at sample i (right turns positive)
        val kappa = DoubleArray(n)
        for (i in 0 until n) {
            val a = i - k; val b = i + k - 1
            if (!closed && (a < 0 || b >= segCount)) { kappa[i] = 0.0; continue }
            val ha = h[((a % segCount) + segCount) % segCount]
            val hb = h[((b % segCount) + segCount) % segCount]
            kappa[i] = Geo.rad(Geo.angleDiff(ha, hb)) / (2.0 * k * STEP)
        }
        // rotate ring so it begins at a straight->corner transition (no split corner)
        var rot = 0
        if (closed) {
            for (i in 0 until n) {
                val prev = abs(kappa[(i - 1 + n) % n]) >= CORNER_KAPPA
                val cur = abs(kappa[i]) >= CORNER_KAPPA
                if (!prev && cur) { rot = i; break }
            }
        }
        fun kap(i: Int) = kappa[(i + rot) % n]
        fun hd(i: Int) = h[Math.floorMod(i + rot, segCount)]
        fun pos(i: Int) = s[(i + rot) % n]

        // corners
        val corners = ArrayList<Corner>()
        var i = 0
        data class Raw(var a: Int, var b: Int)
        val raws = ArrayList<Raw>()
        while (i < n) {
            if (abs(kap(i)) >= CORNER_KAPPA) {
                var j = i
                while (j + 1 < n && abs(kap(j + 1)) >= CORNER_KAPPA) j++
                raws.add(Raw(i, j)); i = j + 1
            } else i++
        }
        // merge same-direction groups split by a short gap (< 15 m)
        val merged = ArrayList<Raw>()
        for (r in raws) {
            val last = merged.lastOrNull()
            if (last != null && (r.a - last.b) * STEP < 15.0 && sign(kap((last.a + last.b) / 2)) == sign(kap((r.a + r.b) / 2))) last.b = r.b
            else merged.add(Raw(r.a, r.b))
        }
        for (r in merged) {
            var signed = 0.0
            val lo = if (closed) r.a - k else max(0, r.a - k)
            val hi = if (closed) r.b + k - 1 else min(segCount - 1, r.b + k - 1)
            for (j in lo until hi) signed += Geo.angleDiff(hd(j), hd(j + 1))
            val angle = abs(signed)
            if (angle < MIN_CORNER_ANGLE) continue
            var kmax = 0.0; var apexIdx = r.a
            for (j in r.a..r.b) if (abs(kap(j)) > kmax) { kmax = abs(kap(j)); apexIdx = j }
            val minR = max(5.0, 1.0 / kmax)
            val cls = when {
                angle >= 120 && minR <= 45 -> CornerClass.HAIRPIN
                minR < 50 -> CornerClass.TIGHT
                minR < 100 -> CornerClass.MEDIUM
                else -> CornerClass.FAST
            }
            val v = min(200.0, sqrt(FRICTION * 9.81 * minR) * 3.6)
            val sd = ((r.a + rot) % n) * STEP
            corners.add(Corner(corners.size + 1, sd, sd + (r.b - r.a + 1) * STEP, angle, signed < 0, minR, cls, v, pos(apexIdx)))
        }
        // straights
        val straights = ArrayList<Straight>()
        i = 0
        while (i < n) {
            if (abs(kap(i)) < STRAIGHT_KAPPA) {
                var j = i
                while (j + 1 < n && abs(kap(j + 1)) < STRAIGHT_KAPPA) j++
                val len = (j - i + 1) * STEP
                if (len >= MIN_STRAIGHT_M) {
                    val sd = ((i + rot) % n) * STEP
                    straights.add(Straight(sd, sd + len))
                }
                i = j + 1
            } else i++
        }
        val ele = elevationStats(points, closed, elevations, warnings)
        val lengthM = length0
        val variety = variety(corners)
        val (diff, label) = difficulty(corners, lengthM, ele)
        warnings.add("Vitesses indicatives : v = √(µ·g·R), µ=$FRICTION, route plane et sèche ; rayons estimés sur la géométrie OSM.")
        return TrackStats(lengthM, closed, corners, straights, ele, diff, label, variety, warnings)
    }

    private fun variety(c: List<Corner>): Double {
        if (c.size < 2) return 0.0
        val counts = CornerClass.entries.map { cl -> c.count { it.cls == cl } }
        val total = c.size.toDouble()
        val entropy = -counts.filter { it > 0 }.sumOf { val p = it / total; p * ln(p) } / ln(CornerClass.entries.size.toDouble())
        val radii = c.map { ln(it.minRadius) }
        val mean = radii.average()
        val sd = sqrt(radii.sumOf { (it - mean).pow(2) } / radii.size)
        return (0.6 * entropy + 0.4 * min(1.0, sd / 1.0)).coerceIn(0.0, 1.0)
    }

    private fun difficulty(c: List<Corner>, lengthM: Double, ele: ElevationStats?): Pair<Int, String> {
        val km = max(0.5, lengthM / 1000.0)
        val density = min(1.0, c.size / km / 12.0)
        val hairpins = min(1.0, c.count { it.cls == CornerClass.HAIRPIN } / km / 1.5)
        val tight = if (c.isEmpty()) 0.0 else 1.0 - min(1.0, c.map { it.minRadius }.sorted()[c.size / 2] / 150.0)
        val slope = if (ele == null) 0.0 else min(1.0, ele.gainM / km / 40.0)
        val grad = if (ele == null) 0.0 else min(1.0, ele.maxGradientPct / 15.0)
        val score = (30 * density + 25 * hairpins + 25 * tight + 12 * slope + 8 * grad).roundToInt().coerceIn(0, 100)
        val label = when { score < 25 -> "Facile"; score < 50 -> "Moyenne"; score < 75 -> "Difficile"; else -> "Extrême" }
        return score to label
    }

    private fun elevationStats(points: List<LatLon>, closed: Boolean, ele: List<Double?>?, warnings: MutableList<String>): ElevationStats? {
        if (ele == null) { warnings.add("Altitude indisponible : dénivelé, altitudes et pentes non calculés."); return null }
        if (ele.size != points.size) { warnings.add("Altitudes incohérentes avec le tracé : ignorées."); return null }
        val known = ele.count { it != null }
        if (known < max(2, points.size / 2)) { warnings.add("Altitudes insuffisantes (${known}/${points.size} points) : dénivelé non calculé."); return null }
        val cum = Geo.cumulative(points)
        // fill gaps by linear interpolation on distance; leading/trailing gaps take the nearest known value
        val filled = DoubleArray(points.size)
        val idx = ele.indices.filter { ele[it] != null }
        for (p in points.indices) {
            val v = ele[p]
            if (v != null) { filled[p] = v; continue }
            val before = idx.lastOrNull { it < p }; val after = idx.firstOrNull { it > p }
            filled[p] = when {
                before != null && after != null -> {
                    val t = (cum[p] - cum[before]) / (cum[after] - cum[before]).coerceAtLeast(1e-9)
                    ele[before]!! + t * (ele[after]!! - ele[before]!!)
                }
                before != null -> ele[before]!!
                else -> ele[after!!]!!
            }
        }
        val total = cum.last()
        val m = max(2, (total / ELE_STEP).roundToInt())
        val raw = DoubleArray(m + 1) { q ->
            val d = total * q / m
            var lo = 0; var hi = cum.size - 1
            while (hi - lo > 1) { val mid = (lo + hi) / 2; if (cum[mid] <= d) lo = mid else hi = mid }
            val seg = cum[hi] - cum[lo]
            if (seg < 1e-9) filled[lo] else filled[lo] + (filled[hi] - filled[lo]) * (d - cum[lo]) / seg
        }
        val sm = DoubleArray(raw.size) { q ->
            var sum = 0.0; var c = 0
            for (w in -2..2) { val j = q + w; if (j in raw.indices) { sum += raw[j]; c++ } }
            sum / c
        }
        var gain = 0.0; var loss = 0.0
        var ref = sm[0]
        for (v in sm) {
            if (v - ref >= ELE_HYSTERESIS) { gain += v - ref; ref = v }
            else if (ref - v >= ELE_HYSTERESIS) { loss += ref - v; ref = v }
        }
        var maxGrad = 0.0
        val win = 2 // ~50 m
        for (q in win until sm.size) {
            val g = abs(sm[q] - sm[q - win]) / (win * total / m) * 100.0
            if (g > maxGrad) maxGrad = g
        }
        if (closed) { /* loop: gain≈loss up to noise */ }
        val prof = sm.mapIndexed { q, v -> ProfilePoint(total * q / m, v) }
        return ElevationStats(gain, loss, sm.min(), sm.max(), maxGrad, prof)
    }
}
