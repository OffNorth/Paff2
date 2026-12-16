package com.trackforge.app.data

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.osm.Overpass
import com.trackforge.core.osm.RoadClass
import com.trackforge.core.osm.RoadWay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

class NetworkException(message: String, val retryable: Boolean = true) : Exception(message)

object Http {
    /** Hôte local (LAN) : s'il est éteint ou hors de portée, on doit basculer très vite sur les miroirs publics. */
    fun isLocalHost(url: String): Boolean {
        val h = runCatching { URL(url).host }.getOrNull() ?: return false
        return h == "localhost" || h.endsWith(".local") || Regex("""^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|127\.)""").containsMatchIn(h)
    }

    /** Binary GET (map tiles). */
    fun bytes(url: String, timeoutMs: Int = 30_000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", UA)
            val code = c.responseCode
            if (code !in 200..299) throw NetworkException("Tuile d'altitude indisponible (HTTP $code).", retryable = code >= 500)
            return c.inputStream.use { it.readBytes() }
        } catch (e: NetworkException) { throw e }
        catch (e: java.net.UnknownHostException) { throw NetworkException("Pas de connexion réseau.") }
        catch (e: java.io.IOException) { throw NetworkException("Erreur réseau : ${e.message}") }
        finally { c.disconnect() }
    }

    const val UA = "TrackForge/0.1 (Android circuit builder; OpenStreetMap data consumer)"

    fun request(url: String, method: String = "GET", body: String? = null, timeoutMs: Int = 60_000, contentType: String? = null, connectTimeoutMs: Int = 15_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = connectTimeoutMs; c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType ?: "application/x-www-form-urlencoded; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            if (code in 200..299) return c.inputStream.bufferedReader().use { it.readText() }
            val err = runCatching { c.errorStream?.bufferedReader()?.use { it.readText() }?.take(200) }.getOrNull()
            throw NetworkException(
                when (code) {
                    429 -> "Serveur surchargé (429) : réessayez dans un instant ou changez de serveur dans Paramètres."
                    504, 503 -> "Serveur indisponible ($code)."
                    400 -> "Requête refusée (400) : zone trop complexe ? $err"
                    else -> "Erreur HTTP $code. $err"
                }, retryable = code != 400
            )
        } catch (e: NetworkException) { throw e }
        catch (e: java.net.UnknownHostException) { throw NetworkException("Pas de connexion réseau.") }
        catch (e: java.net.SocketTimeoutException) { throw NetworkException("Délai dépassé.") }
        catch (e: java.io.IOException) { throw NetworkException("Erreur réseau : ${e.message}") }
        finally { c.disconnect() }
    }
}

private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

data class RoadsResult(val ways: List<RoadWay>, val fromCache: Boolean, val stale: Boolean, val missingTiles: Int = 0, val totalTiles: Int = 1)

/**
 * Overpass client: big areas are split into tiles of ≤ 10 km² (each cached on its own, so a retry only
 * re-downloads what is missing), several mirrors are tried with back-off, and the real server message is surfaced.
 */
class OverpassRepo(private val cacheDir: File, private val prefs: Prefs) {
    init { cacheDir.mkdirs() }

    fun areaOk(b: BBox) = b.areaKm2 <= Overpass.MAX_AREA_KM2

    private fun key(b: BBox, classes: Set<RoadClass>): String {
        fun s(d: Double) = String.format(Locale.US, "%.4f", d)
        return sha1("${s(b.south)}|${s(b.west)}|${s(b.north)}|${s(b.east)}|${classes.map { it.name }.sorted()}")
    }

    /**
     * Tiles are fetched from the centre outwards. A failing tile does not abort the whole job: after two
     * consecutive failures we stop (to avoid hammering saturated servers) and return what we have, flagged
     * with [RoadsResult.missingTiles]. Only a total failure throws. Downloaded tiles stay cached.
     */
    suspend fun roads(
        bbox: BBox, classes: Set<RoadClass>, forceRefresh: Boolean = false, onProgress: (String) -> Unit = {},
    ): RoadsResult = withContext(Dispatchers.IO) {
        require(areaOk(bbox)) { "Zone trop grande (${"%.1f".format(bbox.areaKm2)} km², max ${Overpass.MAX_AREA_KM2.toInt()} km²). Zoomez." }
        val c = bbox.center
        val tiles = Overpass.tiles(bbox).sortedBy { Geo.distance(c, it.center) }
        val ways = LinkedHashMap<Long, RoadWay>()
        var allCached = true; var anyStale = false
        var ok = 0; var consecutive = 0; var lastError: NetworkException? = null
        for ((i, t) in tiles.withIndex()) {
            onProgress(if (tiles.size > 1) "Routes OSM : zone ${i + 1}/${tiles.size}…" else "Téléchargement des routes…")
            try {
                val r = tile(t, classes, forceRefresh)
                ok++; consecutive = 0
                if (!r.fromCache) allCached = false
                if (r.stale) anyStale = true
                r.ways.forEach { ways.putIfAbsent(it.id, it) }   // ways crossing tile borders come back from both tiles
            } catch (e: NetworkException) {
                lastError = e; consecutive++
                if (!e.retryable || consecutive >= 2) break
            }
        }
        if (ok == 0) throw lastError ?: NetworkException("Échec du téléchargement des routes.")
        RoadsResult(ways.values.toList(), allCached, anyStale, tiles.size - ok, tiles.size)
    }

    private class Raw(val text: String, val fromCache: Boolean, val stale: Boolean)

    /** One Overpass query with disk cache, mirror rotation and two rounds; a stale cache beats nothing. */
    private suspend fun raw(b: BBox, cacheFile: File, query: String, force: Boolean): Raw {
        val ttl = prefs.cacheDays * 86_400_000L
        val fresh = cacheFile.exists() && System.currentTimeMillis() - cacheFile.lastModified() < ttl
        if (fresh && !force) return Raw(cacheFile.readText(), true, false)
        val endpoints = prefs.overpassEndpoints
        var lastError: NetworkException? = null
        delay(400)
        // start from a different mirror on each tile (spreads the load), two rounds with a pause in between
        val start = (b.center.lat * 1000 + b.center.lon * 1000).toInt().let { Math.floorMod(it, endpoints.size) }
        val ordered = endpoints.drop(start) + endpoints.take(start)
        for (round in 0 until 2) {
            if (round > 0) delay(3000)
            for (endpoint in ordered) {
                try {
                    val text = Http.request(endpoint, "POST", "data=" + URLEncoder.encode(query, "UTF-8"), timeoutMs = 60_000, connectTimeoutMs = if (Http.isLocalHost(endpoint)) 3_000 else 15_000)
                    Overpass.describeError(text)?.let { throw NetworkException(it) }
                    cacheFile.writeText(text)
                    return Raw(text, false, false)
                } catch (e: NetworkException) {
                    lastError = e
                    if (!e.retryable) throw e
                    delay(800)
                }
            }
        }
        if (cacheFile.exists()) return Raw(cacheFile.readText(), true, true)
        throw NetworkException("${lastError?.message ?: "échec du téléchargement"} (${endpoints.size} serveurs, 2 passes). Les zones déjà chargées restent en cache : réessayez dans une minute.")
    }

    private suspend fun tile(b: BBox, classes: Set<RoadClass>, force: Boolean): RoadsResult {
        val r = raw(b, File(cacheDir, key(b, classes) + ".json"), Overpass.buildQuery(b, classes, timeoutS = 45), force)
        return RoadsResult(Overpass.parse(r.text, classes), r.fromCache, r.stale)
    }

    class FeaturesResult(val features: com.trackforge.core.osm.OsmFeatures, val missingTiles: Int, val totalTiles: Int, val fromCache: Boolean)

    /** Buildings, woods and water of [bbox] (tiled like roads). A failing tile is reported, never fatal unless all fail. */
    suspend fun features(bbox: BBox, onProgress: (String) -> Unit = {}): FeaturesResult = withContext(Dispatchers.IO) {
        val c = bbox.center
        val tiles = Overpass.tiles(bbox).sortedBy { Geo.distance(c, it.center) }
        val parts = ArrayList<com.trackforge.core.osm.OsmFeatures>()
        var ok = 0; var consecutive = 0; var last: NetworkException? = null; var allCached = true
        for ((i, t) in tiles.withIndex()) {
            onProgress("Bâtiments : zone ${i + 1}/${tiles.size}…")
            try {
                val r = raw(t, File(cacheDir, "feat2_" + key(t, emptySet()) + ".json"), com.trackforge.core.osm.Features.buildQuery(t), false)
                parts.add(com.trackforge.core.osm.Features.parse(r.text)); ok++; consecutive = 0
                if (!r.fromCache) allCached = false
            } catch (e: NetworkException) { last = e; consecutive++; if (!e.retryable || consecutive >= 2) break }
        }
        if (ok == 0) throw last ?: NetworkException("Échec du téléchargement des bâtiments.")
        FeaturesResult(com.trackforge.core.osm.Features.merge(parts), tiles.size - ok, tiles.size, allCached)
    }

    fun cacheSizeBytes() = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L
    fun clear() { cacheDir.listFiles()?.forEach { it.delete() } }
}

data class Place(val name: String, val pos: LatLon, val bbox: BBox?)

class Geocoder(private val prefs: Prefs) {
    private var last = 0L

    /** Accepts "lat, lon" coordinates (no network) or a place name (Nominatim, ≤1 req/s). */
    suspend fun search(q: String): List<Place> = withContext(Dispatchers.IO) {
        parseCoordinates(q)?.let { return@withContext listOf(Place("Coordonnées %.5f, %.5f".format(it.lat, it.lon), it, null)) }
        val wait = 1100 - (System.currentTimeMillis() - last)
        if (wait > 0) delay(wait)
        last = System.currentTimeMillis()
        val url = prefs.nominatimUrl + "?format=jsonv2&limit=6&q=" + URLEncoder.encode(q, "UTF-8")
        val arr = Json.parseToJsonElement(Http.request(url)).jsonArray
        arr.mapNotNull { e ->
            val o = e.jsonObject
            val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val bb = o["boundingbox"]?.jsonArray?.mapNotNull { it.jsonPrimitive.doubleOrNull }
            Place(o["display_name"]?.jsonPrimitive?.content ?: q, LatLon(lat, lon),
                bb?.takeIf { it.size == 4 }?.let { BBox(it[0], it[2], it[1], it[3]) })
        }
    }

    companion object {
        fun parseCoordinates(q: String): LatLon? {
            val m = Regex("""^\s*(-?\d{1,2}(?:[.,]\d+)?)\s*[,; ]\s*(-?\d{1,3}(?:[.,]\d+)?)\s*$""").find(q) ?: return null
            val a = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            val b = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: return null
            return if (a in -90.0..90.0 && b in -180.0..180.0) LatLon(a, b) else null
        }
    }
}

/**
 * Altitudes from an Open-Meteo-compatible endpoint (Copernicus DEM, ~90 m), with OpenTopoData (SRTM 30 m)
 * as fallback. Returns null on failure (never invented); [lastError] says why.
 *
 * The DEM is ~90 m wide, so sampling finer than that adds nothing: at most [MAX_SAMPLES] points are
 * requested (one single request), then interpolated along the track.
 */
class ElevationService(private val prefs: Prefs) {
    var lastError: String = ""
        private set

    suspend fun forPoints(points: List<LatLon>): List<Double?>? = withContext(Dispatchers.IO) {
        lastError = ""
        if (points.size < 2) { lastError = "tracé trop court"; return@withContext null }
        val cum = Geo.cumulative(points)
        val spacing = maxOf(60.0, cum.last() / (MAX_SAMPLES - 5))
        val sampleIdx = ArrayList<Int>().apply {
            add(0); var next = spacing
            for (i in 1 until points.size) if (cum[i] >= next) { add(i); next = cum[i] + spacing }
            if (last() != points.size - 1) add(points.size - 1)
        }
        while (sampleIdx.size > MAX_SAMPLES) sampleIdx.removeAt(sampleIdx.size / 2)
        val sample = sampleIdx.map { points[it] }
        val values = primary(sample) ?: fallback(sample) ?: return@withContext null
        // linear interpolation between sampled points (distance based)
        val out = ArrayList<Double?>(points.size)
        var s = 0
        for (i in points.indices) {
            while (s < sampleIdx.size - 2 && sampleIdx[s + 1] < i) s++
            val a = sampleIdx[s]; val b = sampleIdx[s + 1]
            val t = if (cum[b] - cum[a] < 1e-6) 0.0 else ((cum[i] - cum[a]) / (cum[b] - cum[a])).coerceIn(0.0, 1.0)
            out.add(values[s] + t * (values[s + 1] - values[s]))
        }
        out
    }

    /** Runs [block] up to 3 times, backing off on throttling/server errors. */
    private suspend fun <T> retrying(block: () -> T): T? {
        var wait = 1500L
        for (attempt in 1..3) {
            try { return block() }
            catch (e: NetworkException) {
                lastError = e.message ?: "erreur réseau"
                if (!e.retryable || attempt == 3) return null
                delay(wait); wait *= 2
            } catch (e: Exception) { lastError = "réponse illisible (${e.javaClass.simpleName})"; return null }
        }
        return null
    }

    private suspend fun primary(pts: List<LatLon>): List<Double>? = retrying {
        val lat = pts.joinToString(",") { "%.5f".format(Locale.US, it.lat) }
        val lon = pts.joinToString(",") { "%.5f".format(Locale.US, it.lon) }
        val text = Http.request("${prefs.elevationUrl}?latitude=$lat&longitude=$lon", timeoutMs = 30_000)
        val arr = Json.parseToJsonElement(text).jsonObject["elevation"]?.jsonArray ?: throw NetworkException("réponse sans altitude", false)
        if (arr.size != pts.size) throw NetworkException("réponse incomplète", false)
        arr.map { it.jsonPrimitive.doubleOrNull ?: throw NetworkException("altitude manquante", false) }
    }

    private suspend fun fallback(pts: List<LatLon>): List<Double>? = retrying {
        val loc = pts.joinToString("|") { "%.5f,%.5f".format(Locale.US, it.lat, it.lon) }
        val text = Http.request("https://api.opentopodata.org/v1/srtm30m?locations=$loc", timeoutMs = 30_000)
        val res = Json.parseToJsonElement(text).jsonObject["results"]?.jsonArray ?: throw NetworkException("réponse sans résultat", false)
        if (res.size != pts.size) throw NetworkException("réponse incomplète", false)
        res.map { it.jsonObject["elevation"]?.jsonPrimitive?.doubleOrNull ?: throw NetworkException("altitude manquante (hors couverture SRTM ?)", false) }
    }

    companion object { const val MAX_SAMPLES = 100 }
}
