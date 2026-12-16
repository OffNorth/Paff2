package com.trackforge.core.export

import kotlin.math.*

/**
 * A smoothed centre-line in local metres (x=east, y=north, z=up). For a closed road the last point repeats the first.
 * [maxDeviationM] is the largest distance actually moved from the original line; radii are the tightest found
 * (1 / max curvature) before and after smoothing; [maxGradePct] is the steepest slope after smoothing (null without altitude).
 */
class SmoothRoad(
    val xs: DoubleArray, val ys: DoubleArray, val zs: DoubleArray?, val closed: Boolean,
    val spacingM: Double, val maxDeviationM: Double, val minRadiusBeforeM: Double, val minRadiusAfterM: Double,
    val maxGradeBeforePct: Double?, val maxGradePct: Double?,
) {
    val size get() = xs.size
}

/**
 * Turns the OSM polyline (straight segments meeting at sharp vertices) into an evenly spaced, curvature-continuous line
 * a game road spline can follow without kinks:
 *  1. linear resampling every [spacingM] metres (the shape is unchanged at this step);
 *  2. constrained Laplacian smoothing: each point relaxes towards its neighbours but never moves more than
 *     [maxDeviationM] from its original position, so the road stays on the real carriageway;
 *  3. altitude (if known) smoothed with a moving average over [gradeWindowM] metres — removes DEM steps, never adds relief.
 * Open roads keep their two end points fixed.
 */
object RoadSmoother {
    fun smooth(
        x: List<Double>, y: List<Double>, z: List<Double>?, closed: Boolean,
        spacingM: Double = 5.0, maxDeviationM: Double = 2.5, iterations: Int = 80, fairingIterations: Int = 600, gradeWindowM: Double = 40.0,
    ): SmoothRoad {
        require(x.size == y.size && x.size >= 2) { "Tracé trop court" }
        // 1. clean: drop the repeated closing point and near-duplicates
        val px = ArrayList<Double>(); val py = ArrayList<Double>(); val pz = ArrayList<Double>()
        for (i in x.indices) {
            if (px.isNotEmpty() && hypot(x[i] - px.last(), y[i] - py.last()) < 0.3) continue
            px.add(x[i]); py.add(y[i]); pz.add(z?.get(i) ?: 0.0)
        }
        if (closed && px.size > 2 && hypot(px.first() - px.last(), py.first() - py.last()) < 0.3) { px.removeAt(px.size - 1); py.removeAt(py.size - 1); pz.removeAt(pz.size - 1) }
        require(px.size >= 2) { "Tracé trop court" }
        val m = px.size
        val segCount = if (closed) m else m - 1
        val cum = DoubleArray(segCount + 1)
        for (k in 0 until segCount) { val k1 = (k + 1) % m; cum[k + 1] = cum[k] + hypot(px[k1] - px[k], py[k1] - py[k]) }
        val total = cum[segCount]
        val n = max(if (closed) 8 else 2, (total / spacingM).roundToInt() + (if (closed) 0 else 1))
        val step = if (closed) total / n else total / (n - 1)
        val ax = DoubleArray(n); val ay = DoubleArray(n); val az = DoubleArray(n)
        var seg = 0
        for (i in 0 until n) {
            val s = min(i * step, total)
            while (seg < segCount - 1 && cum[seg + 1] < s) seg++
            val k1 = (seg + 1) % m
            val len = cum[seg + 1] - cum[seg]
            val t = if (len > 1e-9) ((s - cum[seg]) / len).coerceIn(0.0, 1.0) else 0.0
            ax[i] = px[seg] + (px[k1] - px[seg]) * t; ay[i] = py[seg] + (py[k1] - py[seg]) * t; az[i] = pz[seg] + (pz[k1] - pz[seg]) * t
        }
        val before = minRadius(ax, ay, closed)

        // 2. constrained relaxation (Jacobi iterations, so the result does not depend on the walking direction)
        val sx = ax.copyOf(); val sy = ay.copyOf()
        val tx = DoubleArray(n); val ty = DoubleArray(n)
        repeat(iterations) {
            for (i in 0 until n) {
                if (!closed && (i == 0 || i == n - 1)) { tx[i] = sx[i]; ty[i] = sy[i]; continue }
                val a = if (i == 0) n - 1 else i - 1; val b = if (i == n - 1) 0 else i + 1
                var nx = sx[i] + 0.5 * ((sx[a] + sx[b]) / 2 - sx[i]); var ny = sy[i] + 0.5 * ((sy[a] + sy[b]) / 2 - sy[i])
                val dx = nx - ax[i]; val dy = ny - ay[i]; val d = hypot(dx, dy)
                if (d > maxDeviationM) { nx = ax[i] + dx / d * maxDeviationM; ny = ay[i] + dy / d * maxDeviationM }
                tx[i] = nx; ty[i] = ny
            }
            System.arraycopy(tx, 0, sx, 0, n); System.arraycopy(ty, 0, sy, 0, n)
        }
        // fairing (bi-Laplacian) under the same constraint: removes the kink left where a point touches its deviation limit,
        // so curvature varies continuously instead of concentrating on one node
        val lx = DoubleArray(n); val ly = DoubleArray(n)
        repeat(fairingIterations) {
            for (i in 0 until n) {
                val a = if (i == 0) (if (closed) n - 1 else 0) else i - 1; val b = if (i == n - 1) (if (closed) 0 else n - 1) else i + 1
                lx[i] = (sx[a] + sx[b]) / 2 - sx[i]; ly[i] = (sy[a] + sy[b]) / 2 - sy[i]
            }
            for (i in 0 until n) {
                if (!closed && (i <= 1 || i >= n - 2)) { tx[i] = sx[i]; ty[i] = sy[i]; continue }
                val a = if (i == 0) n - 1 else i - 1; val b = if (i == n - 1) 0 else i + 1
                var nx = sx[i] - 0.25 * ((lx[a] + lx[b]) / 2 - lx[i]); var ny = sy[i] - 0.25 * ((ly[a] + ly[b]) / 2 - ly[i])
                val dx = nx - ax[i]; val dy = ny - ay[i]; val d = hypot(dx, dy)
                if (d > maxDeviationM) { nx = ax[i] + dx / d * maxDeviationM; ny = ay[i] + dy / d * maxDeviationM }
                tx[i] = nx; ty[i] = ny
            }
            System.arraycopy(tx, 0, sx, 0, n); System.arraycopy(ty, 0, sy, 0, n)
        }
        var dev = 0.0
        for (i in 0 until n) dev = max(dev, hypot(sx[i] - ax[i], sy[i] - ay[i]))
        val after = minRadius(sx, sy, closed)

        // 3. altitude
        var sz: DoubleArray? = null; var gradeBefore: Double? = null; var grade: Double? = null
        if (z != null) {
            gradeBefore = maxGrade(ax, ay, az, closed)
            val w = max(1, (gradeWindowM / step / 2).roundToInt())
            var cur = az
            repeat(2) {
                val out = DoubleArray(n)
                for (i in 0 until n) {
                    var sum = 0.0; var cnt = 0
                    for (k in -w..w) {
                        val j = if (closed) ((i + k) % n + n) % n else (i + k).coerceIn(0, n - 1)
                        sum += cur[j]; cnt++
                    }
                    out[i] = sum / cnt
                }
                cur = out
            }
            sz = cur; grade = maxGrade(sx, sy, cur, closed)
        }
        fun close(a: DoubleArray) = if (closed) a + a[0] else a
        return SmoothRoad(close(sx), close(sy), sz?.let { close(it) }, closed, step, dev, before, after, gradeBefore, grade)
    }

    /** Tightest radius (m) along the line, from the turning angle at each point over the mean adjacent segment length. */
    fun minRadius(x: DoubleArray, y: DoubleArray, closed: Boolean): Double {
        val n = x.size; var best = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            if (!closed && (i == 0 || i == n - 1)) continue
            val a = if (i == 0) n - 1 else i - 1; val b = if (i == n - 1) 0 else i + 1
            val ux = x[i] - x[a]; val uy = y[i] - y[a]; val vx = x[b] - x[i]; val vy = y[b] - y[i]
            val lu = hypot(ux, uy); val lv = hypot(vx, vy)
            if (lu < 1e-9 || lv < 1e-9) continue
            val ang = abs(atan2(ux * vy - uy * vx, ux * vx + uy * vy))
            if (ang < 1e-9) continue
            best = min(best, (lu + lv) / 2 / ang)
        }
        return best
    }

    private fun maxGrade(x: DoubleArray, y: DoubleArray, z: DoubleArray, closed: Boolean): Double {
        val n = x.size; var g = 0.0
        for (i in 0 until (if (closed) n else n - 1)) {
            val j = (i + 1) % n; val d = hypot(x[j] - x[i], y[j] - y[i])
            if (d > 0.5) g = max(g, abs(z[j] - z[i]) / d * 100)
        }
        return g
    }
}
