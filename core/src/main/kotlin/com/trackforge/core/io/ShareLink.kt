package com.trackforge.core.io

import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.Circuit
import com.trackforge.core.model.CircuitSource
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToLong

/**
 * Compact circuit link: `trackforge://c/<base64url(deflate(json))>` where the geometry is a polyline (precision 1e-6°, ≈ 0.1 m).
 * Carries name, closed flag and the (possibly simplified) path only: no altitudes, no config. The link always says when the path was simplified.
 */
object ShareLink {
    const val SCHEME = "trackforge"
    private const val PREFIX = "trackforge://c/"

    class Encoded(val link: String, val pointsKept: Int, val pointsTotal: Int, val toleranceM: Double) {
        val simplified get() = pointsKept < pointsTotal
    }

    /** Encodes [c]; if the link would exceed [maxChars] the path is simplified (Douglas-Peucker) with the smallest tolerance that fits. */
    fun encode(c: Circuit, maxChars: Int = 2200): Encoded {
        val pts = c.points
        var tol = 0.0
        var idx = pts.indices.toList()
        var link = build(c, idx.map { pts[it] })
        while (link.length > maxChars && tol < 500) {
            tol = if (tol == 0.0) 0.5 else tol * 1.5
            idx = Geo.simplifyIndices(pts, tol)
            link = build(c, idx.map { pts[it] })
        }
        require(link.length <= maxChars) { "Circuit trop complexe pour un lien (${link.length} caractères)" }
        return Encoded(link, idx.size, pts.size, tol)
    }

    private fun build(c: Circuit, pts: List<LatLon>): String {
        val json = buildJsonObject { put("v", 1); put("n", c.name.take(80)); put("c", c.closed); put("p", polyline(pts)) }.toString()
        val raw = json.toByteArray(Charsets.UTF_8)
        val d = Deflater(9, true); d.setInput(raw); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    fun isLink(text: String) = text.trim().startsWith(PREFIX)

    fun decode(text: String): Circuit {
        val t = text.trim()
        require(t.startsWith(PREFIX)) { "Ce n'est pas un lien TrackForge" }
        val packed = try { Base64.getUrlDecoder().decode(t.removePrefix(PREFIX)) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("Lien corrompu") }
        val inf = Inflater(true); inf.setInput(packed)
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        try {
            while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n); require(out.size() < 2_000_000) { "Lien trop volumineux" } }
        } catch (e: java.util.zip.DataFormatException) { throw IllegalArgumentException("Lien corrompu") } finally { inf.end() }
        val o = Json.parseToJsonElement(out.toString(Charsets.UTF_8)).jsonObject
        require(o["v"]?.jsonPrimitive?.intOrNull == 1) { "Version de lien non gérée" }
        val pts = parsePolyline(o["p"]!!.jsonPrimitive.content)
        require(pts.size >= 2) { "Lien sans tracé" }
        val now = System.currentTimeMillis()
        return Circuit(UUID.randomUUID().toString(), o["n"]?.jsonPrimitive?.contentOrNull ?: "Circuit partagé", now, now, pts,
            o["c"]?.jsonPrimitive?.booleanOrNull ?: false, CircuitSource.IMPORT.name, notes = "Importé depuis un lien de partage (tracé éventuellement simplifié, sans altitude).")
    }

    // Google-style polyline, precision 1e6
    private fun polyline(pts: List<LatLon>): String {
        val sb = StringBuilder(); var pLat = 0L; var pLon = 0L
        fun enc(v: Long) { var x = if (v < 0) (v shl 1).inv() else v shl 1; while (x >= 0x20) { sb.append((((x and 0x1f) or 0x20) + 63).toInt().toChar()); x = x shr 5 }; sb.append((x + 63).toInt().toChar()) }
        for (p in pts) { val la = (p.lat * 1e6).roundToLong(); val lo = (p.lon * 1e6).roundToLong(); enc(la - pLat); enc(lo - pLon); pLat = la; pLon = lo }
        return sb.toString()
    }

    private fun parsePolyline(s: String): List<LatLon> {
        val out = ArrayList<LatLon>(); var i = 0; var lat = 0L; var lon = 0L
        fun dec(): Long { var r = 0L; var sh = 0; while (true) { require(i < s.length) { "Lien corrompu" }; val b = s[i++].code - 63; r = r or ((b and 0x1f).toLong() shl sh); sh += 5; if (b < 0x20) break; require(sh < 60) { "Lien corrompu" } }; return if (r and 1L != 0L) (r shr 1).inv() else r shr 1 }
        while (i < s.length) { lat += dec(); lon += dec(); out.add(LatLon(lat / 1e6, lon / 1e6)) }
        return out
    }
}
