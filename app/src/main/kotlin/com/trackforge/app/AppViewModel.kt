package com.trackforge.app

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.location.LocationManager
import androidx.compose.runtime.*
import androidx.core.location.LocationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.trackforge.app.data.*
import com.trackforge.app.map.GeoJsonBuilders
import com.trackforge.app.map.MapController
import com.trackforge.core.analysis.TrackStats
import com.trackforge.core.editor.*
import com.trackforge.core.export.*
import com.trackforge.core.generator.*
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.graph.GraphEdge
import com.trackforge.core.graph.RoadGraph
import com.trackforge.core.io.CircuitStore
import com.trackforge.core.io.Importers
import com.trackforge.core.model.*
import com.trackforge.core.osm.Overpass
import com.trackforge.core.osm.RoadClass
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

enum class Tab(val label: String) { EXPLORER("Explorer"), EDITOR("Éditeur"), GENERATOR("Générateur"), LIBRARY("Circuits"), SETTINGS("Réglages") }
enum class EditorTool(val label: String) {
    ROADS("Routes"), VERTEX("Points"), SET_START("Départ"), ADD_TIMING("Chrono"), PIT_START("Stands ▶"), PIT_END("Stands ■")
}
enum class ExportFormat(val label: String, val ext: String, val mime: String) {
    GPX("GPX", "gpx", "application/gpx+xml"),
    GEOJSON("GeoJSON", "geojson", "application/geo+json"),
    KML("KML", "kml", "application/vnd.google-earth.kml+xml"),
    BEAMNG("BeamNG (intermédiaire)", "zip", "application/zip"),
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val store = CircuitStore(File(app.filesDir, "circuits"))
    // filesDir (not cacheDir): the system may purge caches, and these downloads are what makes offline use possible
    private val overpass = OverpassRepo(File(app.filesDir, "overpass"), prefs)
    val dem = DemRepo(File(app.filesDir, "dem"), prefs)
    val tex = TextureRepo(File(app.filesDir, "tex"))
    private val geocoder = Geocoder(prefs)
    private val elevation = ElevationService(prefs)
    val map = MapController(prefs)
    var themeMode by mutableIntStateOf(prefs.themeMode)

    var tab by mutableStateOf(Tab.EXPLORER)
    var message by mutableStateOf<String?>(null)

    // ---------------------------------------------------------------- roads / explorer
    var graph by mutableStateOf<RoadGraph?>(null)
    var roadStatus by mutableStateOf("Aucune route chargée")
    var roadsLoading by mutableStateOf(false)
    var roadClasses by mutableStateOf(prefs.roadClasses)
    var showRoads by mutableStateOf(true)
    var viewBBox by mutableStateOf<BBox?>(null)
    var zoom by mutableStateOf(prefs.lastZoom.toDouble())
    var selectedEdge by mutableStateOf<GraphEdge?>(null)
    var measuring by mutableStateOf(false)
    val measurePts = mutableStateListOf<LatLon>()
    var myPos by mutableStateOf<LatLon?>(null)
    var searchResults by mutableStateOf<List<Place>>(emptyList())
    var searching by mutableStateOf(false)
    private var roadsJob: Job? = null

    fun toast(s: String) { message = s }

    fun areaLabel(): String {
        val b = viewBBox ?: return ""
        return "%.1f km²".format(b.areaKm2)
    }

    fun canLoadView(): Boolean = viewBBox?.let { it.areaKm2 <= Overpass.MAX_AREA_KM2 } ?: false

    fun toggleClass(c: RoadClass) {
        roadClasses = if (c in roadClasses) roadClasses - c else roadClasses + c
        prefs.roadClasses = roadClasses
    }

    fun loadRoadsForView(force: Boolean = false) {
        val b = viewBBox ?: return toast("Carte non prête")
        loadRoads(b, force, fit = false)
    }

    fun loadRoads(b: BBox, force: Boolean, fit: Boolean) {
        if (b.areaKm2 > Overpass.MAX_AREA_KM2) { toast("Zone trop grande (${"%.0f".format(b.areaKm2)} km², max ${Overpass.MAX_AREA_KM2.toInt()}). Zoomez."); return }
        if (roadClasses.isEmpty()) { toast("Sélectionnez au moins une catégorie de route"); return }
        roadsJob?.cancel()
        roadsJob = viewModelScope.launch {
            roadsLoading = true; roadStatus = "Téléchargement des routes…"
            try {
                val res = overpass.roads(b, roadClasses, force) { roadStatus = it }
                val g = withContext(Dispatchers.Default) { RoadGraph.build(res.ways) }
                graph = g
                selectedEdge = null
                roadStatus = "${g.edges.size} tronçons · ${"%.0f".format(g.totalLength / 1000)} km" +
                    (if (res.stale) " · cache périmé (hors ligne)" else if (res.fromCache) " · cache" else "") +
                    (if (res.missingTiles > 0) " · ⚠ ${res.missingTiles}/${res.totalTiles} zones manquantes (serveur saturé) : relancez dans une minute pour compléter" else "")
                if (g.edges.isEmpty()) toast("Aucune route dans cette zone avec ces filtres")
                if (fit) map.fit(b)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { roadStatus = "Échec : ${e.message}"; toast(e.message ?: "Erreur réseau") }
            finally { roadsLoading = false; refreshOverlays() }
        }
    }

    var zoneJob: Job? = null
    var zoneBusy by mutableStateOf(false)

    /** Downloads roads + elevation tiles of the current view and keeps them on the device (offline use). */
    fun downloadZone() {
        val b = viewBBox ?: return toast("Carte non prête")
        if (b.areaKm2 > Overpass.MAX_AREA_KM2) return toast("Zone trop grande : zoomez")
        if (roadClasses.isEmpty()) return toast("Sélectionnez au moins une catégorie de route")
        zoneJob?.cancel()
        zoneJob = viewModelScope.launch {
            zoneBusy = true
            try {
                roadStatus = "Zone hors ligne : routes…"
                val res = overpass.roads(b, roadClasses, forceRefresh = false) { roadStatus = "Zone hors ligne : $it" }
                val n = dem.prefetch(b) { roadStatus = "Zone hors ligne : $it" }
                runCatching { overpass.features(BBox.around(b.center, minOf(1700.0, maxOf(b.widthMeters, b.heightMeters) / 2))) { roadStatus = "Zone hors ligne : $it" } }
                val g = withContext(Dispatchers.Default) { RoadGraph.build(res.ways) }
                graph = g; refreshOverlays()
                roadStatus = "Zone enregistrée hors ligne : ${g.edges.size} tronçons, $n tuiles de relief" +
                    (if (res.missingTiles > 0) " · ⚠ ${res.missingTiles}/${res.totalTiles} zones de routes manquantes (relancez)" else "")
                toast(if (res.missingTiles > 0) "Zone partielle : relancez pour compléter" else "Zone disponible hors ligne")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { roadStatus = "Échec zone hors ligne : ${e.message}"; toast(e.message ?: "Erreur réseau") }
            finally { zoneBusy = false }
        }
    }

    fun search(q: String) {
        if (q.isBlank()) return
        viewModelScope.launch {
            searching = true
            try {
                searchResults = geocoder.search(q.trim())
                if (searchResults.isEmpty()) toast("Aucun résultat")
            } catch (e: Exception) { toast(e.message ?: "Recherche impossible") }
            finally { searching = false }
        }
    }

    fun goTo(p: Place) {
        searchResults = emptyList()
        if (p.bbox != null && p.bbox.areaKm2 < 2000) map.fit(p.bbox) else map.moveTo(p.pos, 14.0)
    }

    @SuppressLint("MissingPermission")
    private var locating = false

    /**
     * Location without Google services: freshest last-known fix from every provider first (instant), then a current fix
     * asked in parallel from fused (Android 12+), network and GPS — the first answer wins. GPS alone can time out indoors.
     * A provider refused for lack of fine permission (user chose "approximate") is skipped instead of failing.
     */
    @android.annotation.SuppressLint("MissingPermission")   // permission asked by ExplorerScreen; SecurityException caught per provider
    fun locate(ctx: Context) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val all = buildList {
            if (android.os.Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER); add(LocationManager.GPS_PROVIDER); add(LocationManager.PASSIVE_PROVIDER)
        }
        val enabled = all.filter { p -> runCatching { lm.allProviders.contains(p) && lm.isProviderEnabled(p) }.getOrDefault(false) }
        if (enabled.isEmpty() || !LocationManagerCompat.isLocationEnabled(lm)) { toast("Localisation désactivée sur l'appareil : active-la dans les réglages rapides"); return }
        val last = enabled.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time }
        val recent = last != null && System.currentTimeMillis() - last.time < 10 * 60_000
        if (last != null) applyLocation(last.latitude, last.longitude)
        if (locating) return
        val live = enabled.filter { it != LocationManager.PASSIVE_PROVIDER }
        if (live.isEmpty()) { if (last == null) toast("Position introuvable"); return }
        locating = true
        if (!recent) toast("Recherche de la position…")
        var done = false; var pending = live.size
        val cancel = androidx.core.os.CancellationSignal()
        for (p in live) {
            val ok = runCatching {
                LocationManagerCompat.getCurrentLocation(lm, p, cancel, ContextCompat.getMainExecutor(ctx), androidx.core.util.Consumer<android.location.Location?> { loc ->
                    pending--
                    if (loc != null && !done) { done = true; locating = false; cancel.cancel(); applyLocation(loc.latitude, loc.longitude) }
                    else if (pending == 0 && !done) {
                        locating = false
                        if (last == null) toast("Position introuvable : sors à découvert ou active le Wi-Fi, puis réessaie")
                    }
                })
            }.isSuccess
            if (!ok) pending--
        }
        if (pending == 0 && !done) { locating = false; if (last == null) toast("Position introuvable") }
    }

    private fun applyLocation(lat: Double, lon: Double) {
        val p = LatLon(lat, lon)
        val first = myPos == null
        myPos = p
        map.setGeoJson("me", GeoJsonBuilders.me(p))
        if (first || zoom < 12) map.moveTo(p, 15.0) else map.moveTo(p)
    }

    private fun onMapTap(p: LatLon, mpp: Double) {
        val tol = (mpp * 28).coerceIn(4.0, 80.0)
        when (tab) {
            Tab.EXPLORER -> {
                if (measuring) { measurePts.add(p); refreshOverlays(); return }
                val g = graph ?: return toast("Chargez d'abord les routes")
                selectedEdge = g.nearestEdge(p, tol)?.first
                refreshOverlays()
            }
            Tab.EDITOR -> editorTap(p, tol)
            Tab.GENERATOR -> pickCandidateAt(p, tol)
            else -> {}
        }
    }

    fun measureDistance() = Geo.length(measurePts.toList())
    fun clearMeasure() { measurePts.clear(); refreshOverlays() }

    // ---------------------------------------------------------------- editor
    var builder by mutableStateOf<CircuitBuilder?>(null)
    var polyEditor by mutableStateOf<PolylineEditor?>(null)
    var editorVersion by mutableIntStateOf(0)
    var editorTool by mutableStateOf(EditorTool.ROADS)
    var selectedVertex by mutableIntStateOf(-1)
    var draftConfig by mutableStateOf(TrackConfig())
    var draftName by mutableStateOf("Nouveau circuit")
    var editingId by mutableStateOf<String?>(null)
    private var editingElevations: List<Double?>? = null
    private var editingSource: String = CircuitSource.EDITOR.name
    private var editingWays: List<Long> = emptyList()
    private var pitStartDist: Double? = null

    private fun bump() { editorVersion++; refreshOverlays() }

    fun draftPoints(): List<LatLon> = polyEditor?.points ?: builder?.points() ?: emptyList()
    fun draftClosed(): Boolean = polyEditor?.closed ?: builder?.isClosed ?: false
    val manual get() = polyEditor != null
    val canUndo get() = polyEditor?.canUndo ?: builder?.canUndo ?: false
    val canRedo get() = polyEditor?.canRedo ?: builder?.canRedo ?: false

    fun draftCircuit(): Circuit? {
        val pts = draftPoints()
        if (pts.size < 3) return null
        val now = System.currentTimeMillis()
        val elev = editingElevations?.takeIf { it.size == pts.size }
        return Circuit(editingId ?: "draft", draftName, now, now, pts, draftClosed(), editingSource, draftConfig, elev, manualEdited, editingWays)
    }

    private var manualEdited = false

    /** Dense OSM geometry is reduced to control points (≤ 1.5 m deviation) so it stays editable. */
    private fun controlIndices(pts: List<LatLon>): List<Int> =
        if (pts.size <= 250) pts.indices.toList() else Geo.simplifyIndices(pts + pts.first(), 1.5).filter { it < pts.size }

    private fun ensureBuilder(): CircuitBuilder? {
        builder?.let { if (it.arcs.isNotEmpty() || it.graph === graph) return it }
        val g = graph ?: run { toast("Chargez d'abord les routes (onglet Explorer)"); return null }
        return CircuitBuilder(g).also { builder = it }
    }

    private fun editorTap(p: LatLon, tol: Double) {
        val pe = polyEditor
        if (pe != null) { manualTap(pe, p, tol); return }
        val b = ensureBuilder() ?: return
        if (editorTool != EditorTool.ROADS) { toolOnTrack(p, tol); return }
        val r = b.tap(p, tol)
        toast(r.text); bump()
    }

    private fun manualTap(pe: PolylineEditor, p: LatLon, tol: Double) {
        when (editorTool) {
            EditorTool.VERTEX, EditorTool.ROADS -> {
                if (selectedVertex >= 0) {
                    pe.move(selectedVertex, p); selectedVertex = -1; manualEdited = true; editingElevations = null
                    toast("Point déplacé (tracé modifié manuellement)")
                } else {
                    val i = pe.nearestVertex(p, tol * 1.4)
                    if (i >= 0) { selectedVertex = i; toast("Point sélectionné : touchez la nouvelle position") }
                    else {
                        val k = pe.insertNear(p, tol * 1.2)
                        if (k >= 0) { selectedVertex = k; manualEdited = true; editingElevations = null; toast("Point ajouté : touchez sa position") }
                        else toast("Touchez le tracé pour ajouter un point")
                    }
                }
                bump()
            }
            else -> toolOnTrack(p, tol)
        }
    }

    /** Start / timing / pit tools: positions are snapped to the track itself. */
    private fun toolOnTrack(p: LatLon, tol: Double) {
        val c = draftCircuit() ?: return toast("Tracez d'abord un circuit")
        val pts = c.orderedPoints()
        val ring = if (c.closed) pts + pts.first() else pts
        val cum = Geo.cumulative(ring)
        val (d, off) = Geo.project(ring, cum, p)
        if (off > tol * 2) return toast("Touchez le tracé")
        val total = cum.last()
        when (editorTool) {
            EditorTool.SET_START -> { draftConfig = draftConfig.copy(startFinishDist = d); toast("Ligne de départ placée") }
            EditorTool.ADD_TIMING -> {
                val rel = ((d - draftConfig.startFinishDist) % total + total) % total
                draftConfig = draftConfig.copy(timingPoints = (draftConfig.timingPoints + rel).sorted()); toast("Point de chronométrage ajouté")
            }
            EditorTool.PIT_START -> { pitStartDist = d; toast("Début des stands : touchez la fin") ; editorTool = EditorTool.PIT_END }
            EditorTool.PIT_END -> {
                val s = pitStartDist ?: return toast("Placez d'abord le début des stands")
                draftConfig = draftConfig.copy(pit = PitZone(s, d)); toast("Zone de stands définie"); editorTool = EditorTool.ROADS
            }
            else -> {}
        }
        bump()
    }

    fun editorUndo() { (polyEditor?.undo() ?: builder?.undo()?.ok) ; selectedVertex = -1; bump() }
    fun editorRedo() { (polyEditor?.redo() ?: builder?.redo()?.ok) ; selectedVertex = -1; bump() }
    fun editorRemoveLast() {
        if (manual) { val pe = polyEditor!!; if (selectedVertex >= 0 && pe.delete(selectedVertex)) { manualEdited = true; editingElevations = null; selectedVertex = -1 } else toast("Sélectionnez un point à supprimer") }
        else builder?.removeLast()?.let { toast(it.text) }
        bump()
    }
    fun editorClose() { builder?.close()?.let { toast(it.text) } ?: toast("Mode points : le circuit est déjà figé"); bump() }
    fun editorReverse() {
        if (manual) { polyEditor!!.reverse(); editingElevations = editingElevations?.asReversed() }
        else builder?.reverse()?.let { toast(it.text) }
        bump()
    }
    fun editorClear() {
        builder = null; polyEditor = null; editingId = null; editingElevations = null; manualEdited = false; selectedVertex = -1
        draftConfig = TrackConfig(); draftName = "Nouveau circuit"; editingSource = CircuitSource.EDITOR.name; editingWays = emptyList(); editorTool = EditorTool.ROADS
        bump()
    }

    /** Freezes the road-snapped track into free points to allow manual edits. */
    fun enterManualMode() {
        val c = draftCircuit() ?: return toast("Tracez d'abord un circuit")
        editingWays = builder?.arcs?.map { it.edge.wayId }?.distinct() ?: editingWays
        val keep = controlIndices(c.points)
        editingElevations = c.elevations?.takeIf { it.size == c.points.size }?.let { e -> keep.map { e[it] } }
        polyEditor = PolylineEditor(keep.map { c.points[it] }, c.closed); builder = null; editorTool = EditorTool.VERTEX
        toast("Mode points : les modifications ne suivent plus forcément les routes OSM"); bump()
    }

    fun loadIntoEditor(c: Circuit) {
        editorClear()
        draftName = c.name; draftConfig = c.config; editingId = c.id.takeIf { !it.startsWith("demo-") }
        editingElevations = c.elevations; editingSource = if (c.source == CircuitSource.DEMO.name) CircuitSource.EDITOR.name else c.source
        manualEdited = c.manuallyEdited; editingWays = c.wayIds
        val keep = controlIndices(c.points)
        editingElevations = c.elevations?.takeIf { it.size == c.points.size }?.let { e -> keep.map { e[it] } }
        polyEditor = PolylineEditor(keep.map { c.points[it] }, c.closed); editorTool = EditorTool.VERTEX
        selectTab(Tab.EDITOR); map.fit(c.points); bump()
    }

    fun saveDraft(onSaved: (Circuit) -> Unit = {}) {
        val c = draftCircuit() ?: return toast("Circuit trop court")
        if (!c.closed && !confirmOpen) { confirmOpen = true; toast("Circuit non fermé : touchez Enregistrer à nouveau pour sauvegarder un tracé ouvert"); return }
        confirmOpen = false
        viewModelScope.launch {
            val id = editingId ?: UUID.randomUUID().toString()
            var elev = c.elevations
            if (elev == null && prefs.fetchElevation) {
                toast("Récupération des altitudes…")
                elev = elevation.forPoints(c.points)
                if (elev == null) toast("Altitudes indisponibles (${elevation.lastError}) : circuit enregistré sans dénivelé")
            }
            val existing = store.load(id)
            val saved = c.copy(id = id, createdAt = existing?.createdAt ?: c.createdAt, updatedAt = System.currentTimeMillis(), elevations = elev)
            store.save(saved); editingId = id; editingElevations = elev; refreshCircuits()
            toast("Enregistré : ${saved.name}"); onSaved(saved)
        }
    }
    private var confirmOpen = false

    // ---------------------------------------------------------------- generator
    var genRadius by mutableFloatStateOf(1500f)
    var genMin by mutableFloatStateOf(2000f)
    var genMax by mutableFloatStateOf(6000f)
    var genType by mutableStateOf(CircuitType.MIXED)
    var genDifficulty by mutableStateOf<Difficulty?>(null)
    var genCorners by mutableStateOf("")
    var genGain by mutableStateOf("")
    var genAvoidResidential by mutableStateOf(false)
    var genMinSpeed by mutableStateOf("")        // km/h : exclut les routes limitées à cette vitesse ou moins
    var genExcludeNames by mutableStateOf("")    // noms de rues séparés par des virgules
    var genMaxGradient by mutableStateOf("")     // % : écarte les circuits dont la pente max dépasse (une fois les altitudes connues)
    var genRunning by mutableStateOf(false)
    var genProgress by mutableStateOf("")
    var candidates by mutableStateOf<List<Candidate>>(emptyList())
    var selectedCandidate by mutableIntStateOf(-1)
    private var genJob: Job? = null
    @Volatile private var genCancel = false
    private var lastGenParams: GeneratorParams? = null
    private var lastGenerator: Generator? = null

    fun generate() {
        val center = map.center ?: return toast("Carte non prête")
        val params = try {
            GeneratorParams(center, genRadius.toDouble(), genMin.toDouble(), genMax.toDouble(), genType,
                genCorners.toIntOrNull(), genDifficulty, genGain.toDoubleOrNull(), maxResults = 10, seed = System.nanoTime() % 100000,
                avoidResidential = genAvoidResidential, minSpeedLimitKmh = genMinSpeed.toIntOrNull(),
                excludedNames = genExcludeNames.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        } catch (e: IllegalArgumentException) { return toast(e.message ?: "Paramètres invalides") }
        genCancel = false
        genJob?.cancel()
        genJob = viewModelScope.launch {
            genRunning = true; candidates = emptyList(); selectedCandidate = -1; refreshOverlays()
            try {
                val bbox = BBox.around(center, params.radiusM)
                if (bbox.areaKm2 > Overpass.MAX_AREA_KM2) throw IllegalStateException("Rayon trop grand pour Overpass (${"%.0f".format(bbox.areaKm2)} km²)")
                genProgress = "Téléchargement du réseau routier…"
                val classes = if (genType == CircuitType.RALLY) roadClasses + RoadClass.TRACK else roadClasses
                val res = overpass.roads(bbox, classes) { genProgress = it }
                genProgress = if (res.missingTiles > 0) "⚠ ${res.missingTiles}/${res.totalTiles} zones manquantes (serveur saturé) : recherche sur la partie disponible…" else "Construction du graphe…"
                if (res.missingTiles > 0) toast("Serveurs Overpass saturés : ${res.missingTiles}/${res.totalTiles} zones manquantes. Relancez plus tard pour compléter.")
                val g = withContext(Dispatchers.Default) { RoadGraph.build(res.ways) }
                val gen = Generator(g)
                val list = withContext(Dispatchers.Default) {
                    gen.generate(params, shouldStop = { genCancel }, progress = { genProgress = it }, onPartial = { part ->
                        // live preview: show the best loops found so far while the search continues
                        viewModelScope.launch { if (genRunning) { candidates = part; if (selectedCandidate !in part.indices) selectedCandidate = 0; refreshOverlays() } }
                    })
                }
                var out = list
                if (out.isNotEmpty() && prefs.fetchElevation && !genCancel) {
                    genProgress = "Altitudes des meilleurs circuits…"
                    out = out.mapIndexed { i, c ->
                        if (i >= 4) c else elevation.forPoints(c.points)?.let { gen.rescoreWithElevation(c, it, params) } ?: c
                    }.sortedByDescending { it.score }
                }
                genMaxGradient.toDoubleOrNull()?.let { lim ->
                    val before = out.size
                    out = out.filter { (it.stats.elevation?.maxGradientPct ?: 0.0) <= lim }
                    if (out.size < before) genProgress = "${before - out.size} circuit(s) écarté(s) : pente max > ${lim.toInt()} %"
                }
                lastGenParams = params; lastGenerator = gen
                candidates = out
                selectedCandidate = if (out.isEmpty()) -1 else 0
                genProgress = if (out.isEmpty()) "Aucune boucle trouvée : élargissez le rayon, la plage de longueur ou les catégories de routes." else "${out.size} circuit(s) trouvé(s)"
                if (out.isNotEmpty()) map.fit(out[0].points, bottomPaddingPx = 560)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { genProgress = "Échec : ${e.message}"; toast(e.message ?: "Erreur") }
            finally { genRunning = false; refreshOverlays() }
        }
    }

    fun cancelGenerate() { genCancel = true }

    fun selectCandidate(i: Int) { selectedCandidate = i; refreshOverlays(); candidates.getOrNull(i)?.let { map.fit(it.points, bottomPaddingPx = 560) } }

    private fun pickCandidateAt(p: LatLon, tol: Double) {
        var best = -1; var bd = tol * 1.5
        candidates.forEachIndexed { i, c ->
            val ring = c.points + c.points.first()
            for (k in 1 until ring.size) { val h = Geo.pointToSegment(p, ring[k - 1], ring[k]); if (h.distance < bd) { bd = h.distance; best = i } }
        }
        if (best >= 0) { selectedCandidate = best; refreshOverlays() }
    }

    fun candidateToCircuit(c: Candidate, name: String): Circuit {
        val now = System.currentTimeMillis()
        return Circuit(UUID.randomUUID().toString(), name, now, now, c.points, true, CircuitSource.GENERATOR.name,
            elevations = null, wayIds = c.wayIds, notes = "Boucle routière candidate (non homologuée). Score ${"%.0f".format(c.score)}/100.")
    }

    /** Circuit being previewed in 3D (simulation) before being saved. */
    var preview3d by mutableStateOf<Circuit?>(null)

    fun previewCandidate3d(i: Int) {
        val c = candidates.getOrNull(i) ?: return
        selectedCandidate = i
        preview3d = candidateToCircuit(c, "${genType.label} ${i + 1}").copy(elevations = c.elevations)
    }

    fun saveCandidate(i: Int) {
        val c = candidates.getOrNull(i) ?: return
        viewModelScope.launch {
            val base = candidateToCircuit(c, "${genType.label} ${store.list().size + 1}")
            val elev = c.elevations ?: if (prefs.fetchElevation) elevation.forPoints(c.points) else null
            store.save(base.copy(elevations = elev)); refreshCircuits()
            toast(if (elev == null && prefs.fetchElevation) "Enregistré sans altitude : ${elevation.lastError}" else "Circuit enregistré dans Mes circuits")
        }
    }

    // ---------------------------------------------------------------- library / detail / export
    var circuits by mutableStateOf<List<Circuit>>(emptyList())
    var detail by mutableStateOf<Circuit?>(null)
    var detailStats by mutableStateOf<TrackStats?>(null)
    var view3d by mutableStateOf(false)

    fun refreshCircuits() { circuits = store.list() }
    fun demoCircuits() = Demo.all()

    fun openDetail(c: Circuit?) {
        detail = c; view3d = false
        detailStats = null
        if (c != null) viewModelScope.launch { detailStats = withContext(Dispatchers.Default) { c.stats() } }
        refreshOverlays()
        if (c != null) map.fit(c.points, bottomPaddingPx = 620) else map.tilt(0.0, 0.0)
    }

    fun fetchDetailElevation() {
        val c = detail ?: return
        viewModelScope.launch {
            toast("Récupération des altitudes…")
            val e = elevation.forPoints(c.points)
            if (e == null) { toast("Altitudes indisponibles : ${elevation.lastError}. Réessayez dans un instant."); return@launch }
            val upd = c.copy(elevations = e, updatedAt = System.currentTimeMillis())
            if (!c.id.startsWith("demo-")) { store.save(upd); refreshCircuits() }
            detail = upd; detailStats = withContext(Dispatchers.Default) { upd.stats() }
        }
    }

    fun updateDetailConfig(cfg: TrackConfig) {
        val c = detail ?: return
        val upd = c.copy(config = cfg, updatedAt = System.currentTimeMillis())
        detail = upd
        if (!c.id.startsWith("demo-")) { store.save(upd); refreshCircuits() }
        viewModelScope.launch { detailStats = withContext(Dispatchers.Default) { upd.stats() } }
        refreshOverlays()
    }

    fun saveDemoCopy(c: Circuit) {
        val now = System.currentTimeMillis()
        store.save(c.copy(id = UUID.randomUUID().toString(), createdAt = now, updatedAt = now)); refreshCircuits(); toast("Copie ajoutée à Mes circuits")
    }

    fun rename(id: String, name: String) { store.rename(id, name.ifBlank { "Sans nom" }); refreshCircuits(); if (detail?.id == id) detail = store.load(id) }
    fun duplicate(id: String) { store.duplicate(id); refreshCircuits() }
    fun delete(id: String) { store.delete(id); refreshCircuits(); if (detail?.id == id) openDetail(null) }

    fun merge(a: Circuit, b: Circuit) {
        CircuitMerger.merge(a, b, "${a.name} + ${b.name}", UUID.randomUUID().toString())
            .onSuccess { store.save(it); refreshCircuits(); toast("Circuits fusionnés") }
            .onFailure { toast(it.message ?: "Fusion impossible") }
    }

    fun importText(text: String, fallbackName: String) {
        try { val c = if (com.trackforge.core.io.ShareLink.isLink(text)) com.trackforge.core.io.ShareLink.decode(text) else Importers.auto(text, fallbackName); store.save(c); refreshCircuits(); toast("Importé : ${c.name} (${"%.1f".format(c.lengthM / 1000)} km)") }
        catch (e: Exception) { toast("Import impossible : ${e.message}") }
    }

    /** Real elevation data fetched for the BeamNG heightmap (circuit id → field). */
    var beamTerrain by mutableStateOf<Pair<String, com.trackforge.core.terrain.HeightField>?>(null)
    var beamFeatures by mutableStateOf<Pair<String, com.trackforge.core.osm.OsmFeatures>?>(null)
    var beamBusy by mutableStateOf(false)
    /** BeamNG: add a clearly labelled fictional scenery when OSM has none (or wasn't fetched). */
    var beamFakeScenery by mutableStateOf(true)

    fun fetchBeamTerrain(c: Circuit) {
        viewModelScope.launch {
            beamBusy = true
            try {
                val bb = BBox.of(c.points)
                val tb = BBox.around(bb.center, maxOf(bb.widthMeters, bb.heightMeters) / 2 + 300.0)
                beamTerrain = c.id to dem.field(tb, maxTiles = 12)
                val feat = runCatching { overpass.features(if (tb.areaKm2 > 12.0) BBox.around(tb.center, 1730.0) else tb).features }.getOrNull()
                beamFeatures = feat?.let { c.id to it }
                toast("Relief réel prêt : heightmap 16 bits" + (feat?.let { " + ${it.buildings.size} bâtiments OSM" } ?: " (bâtiments indisponibles : réseau Overpass)") + " dans le zip BeamNG")
            } catch (e: Exception) { toast("Relief indisponible : ${e.message}") }
            finally { beamBusy = false }
        }
    }

    var exportBusy by mutableStateOf(false)
    fun exportName(c: Circuit, fmt: ExportFormat) = "${BeamNgExporter.slug(c.name)}.${fmt.ext}"

    /** Builds the export off the main thread (a BeamNG level with terrain takes seconds), then calls [then] on the main thread. */
    fun exportAsync(c: Circuit, fmt: ExportFormat, then: (File) -> Unit) {
        if (exportBusy) return
        exportBusy = true
        viewModelScope.launch {
            try { then(withContext(Dispatchers.Default) { exportToFile(c, fmt) }) }
            catch (e: Exception) { toast("Export impossible : ${e.message}") }
            catch (e: OutOfMemoryError) { toast("Export trop gros pour la mémoire du téléphone") }
            finally { exportBusy = false }
        }
    }

    /** Renders the circuit in [fmt] to a cache file. BeamNG yields a zip of an intermediate project. */
    fun exportToFile(c: Circuit, fmt: ExportFormat): File {
        val dir = File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
        val base = BeamNgExporter.slug(c.name)
        val f = File(dir, "$base.${fmt.ext}")
        when (fmt) {
            ExportFormat.GPX -> f.writeText(GpxExporter.export(c))
            ExportFormat.GEOJSON -> f.writeText(GeoJsonExporter.export(c))
            ExportFormat.KML -> f.writeText(KmlExporter.export(c))
            ExportFormat.BEAMNG -> f.writeBytes(BeamNgExporter.zip(BeamNgExporter.export(c, beamTerrain?.takeIf { it.first == c.id }?.second, features = beamFeatures?.takeIf { it.first == c.id }?.second, fakeSceneryIfMissing = beamFakeScenery)))
        }
        return f
    }

    // ---------------------------------------------------------------- overlays
    fun refreshOverlays() {
        val roadsVisible = showRoads && detail == null && (tab == Tab.EXPLORER || tab == Tab.EDITOR)
        map.setGeoJson("roads", if (roadsVisible) graph?.let { GeoJsonBuilders.roads(it) } ?: GeoJsonBuilders.EMPTY else GeoJsonBuilders.EMPTY)
        var track = GeoJsonBuilders.EMPTY; var vertex = GeoJsonBuilders.EMPTY; var marks = GeoJsonBuilders.EMPTY
        var cands = GeoJsonBuilders.EMPTY; var measure = GeoJsonBuilders.EMPTY
        val d = detail
        if (d != null) {
            track = GeoJsonBuilders.track(d.orderedPoints(), d.closed)
            marks = marksOf(d)
        } else when (tab) {
            Tab.EXPLORER -> {
                selectedEdge?.let { track = GeoJsonBuilders.track(it.geometry, false) }
                if (measurePts.isNotEmpty()) measure = GeoJsonBuilders.measure(measurePts.toList())
            }
            Tab.EDITOR -> {
                val pts = draftPoints()
                track = GeoJsonBuilders.track(pts, draftClosed())
                polyEditor?.let { if (editorTool == EditorTool.VERTEX) vertex = GeoJsonBuilders.vertices(sparse(it.points), selectedVertex) }
                draftCircuit()?.let { marks = marksOf(it) }
            }
            Tab.GENERATOR -> cands = GeoJsonBuilders.candidates(candidates, selectedCandidate)
            else -> {}
        }
        map.setGeoJson("track", track); map.setGeoJson("vertex", vertex); map.setGeoJson("marks", marks)
        map.setGeoJson("cands", cands); map.setGeoJson("measure", measure)
    }

    /** Showing every vertex is unreadable; keep the selected one and thin the rest (every ~25 m). */
    private fun sparse(pts: List<LatLon>): List<LatLon> = pts
    private fun marksOf(c: Circuit): String {
        val items = TrackGeometry.markers(c).map { Triple(it.kind, it.pos, it.label) }.toMutableList()
        TrackGeometry.pitLane(c)?.let { lane -> if (lane.isNotEmpty()) { items.add(Triple("pit", lane.first(), "Stands")); items.add(Triple("pit", lane.last(), "Stands")) } }
        return GeoJsonBuilders.marks(items)
    }

    fun selectTab(t: Tab) {
        if (t != Tab.LIBRARY && t != Tab.SETTINGS) { /* keep map-based tabs */ }
        tab = t; preview3d = null; if (t != Tab.LIBRARY) { detail = null; view3d = false; map.tilt(0.0, 0.0, 300) }
        selectedEdge = null; refreshOverlays()
    }

    fun clearCache() { overpass.clear(); dem.clear(); tex.clear() }
    suspend fun loadFeatures(b: BBox, onProgress: (String) -> Unit = {}) = overpass.features(b, onProgress)

    fun cacheSize() = overpass.cacheSizeBytes() + dem.sizeBytes() + tex.sizeBytes()
    fun reloadMapStyle() { map.loadStyle() }

    // Must stay LAST: Kotlin runs initializers in declaration order, and these calls use every property above.
    init {
        map.onTap = { p, mpp -> onMapTap(p, mpp) }
        map.onCameraIdle = { _, z, bb -> zoom = z; viewBBox = bb }
        refreshCircuits()
        refreshOverlays()
    }
}
