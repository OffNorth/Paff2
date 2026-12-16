package com.trackforge.app.ui

import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.geo.LatLon
import com.trackforge.core.model.Circuit
import com.trackforge.core.model.Direction
import com.trackforge.core.terrain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private const val FLY_BASE_MS = 25.0

private class ReliefData(val mesh: TerrainMesh, val area: BBox, val zoom: Int, val resolutionM: Double)

/**
 * Vrai relief 3D : tuiles d'altitude Terrarium → maillage 128×128, rendu GPU via drawVertices.
 * Texture optionnelle (carte OSM ou satellite configuré), survol animé, déplacement de points du tracé directement sur le relief.
 * Rien n'est inventé : si des données manquent, la vue le dit au lieu de combler.
 */
@Composable
fun Relief3DScreen(vm: AppViewModel, c: Circuit, onClose: () -> Unit, onSave: (() -> Unit)? = null) {
    var data by remember { mutableStateOf<ReliefData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var az by remember { mutableDoubleStateOf(30.0) }
    var pitch by remember { mutableDoubleStateOf(50.0) }
    var dist by remember { mutableDoubleStateOf(0.0) }
    var exag by remember { mutableFloatStateOf(2f) }
    var fly by remember { mutableStateOf(false) }
    var flySpeed by remember { mutableFloatStateOf(1f) }
    var flyPos by remember { mutableDoubleStateOf(0.0) }

    // texture
    var texMode by remember { mutableIntStateOf(0) }            // 0 altitude colours, 1 OSM map, 2 satellite
    var texture by remember { mutableStateOf<com.trackforge.app.data.StitchedTexture?>(null) }
    var texBusy by remember { mutableStateOf(false) }
    var texError by remember { mutableStateOf<String?>(null) }

    // buildings, woods, water (OSM)
    var showFeatures by remember { mutableStateOf(true) }
    var realRoad by remember { mutableStateOf(true) }
    var features by remember { mutableStateOf<com.trackforge.core.osm.OsmFeatures?>(null) }
    var featBusy by remember { mutableStateOf(false) }
    var featError by remember { mutableStateOf<String?>(null) }
    var featNote by remember { mutableStateOf("") }

    // editable path (points in driving direction)
    val pts = remember(c.id) { mutableStateListOf<LatLon>().also { it.addAll(c.orderedPoints()) } }
    val history = remember(c.id) { mutableStateListOf<List<LatLon>>() }
    var editMode by remember { mutableStateOf(false) }
    var sel by remember { mutableIntStateOf(-1) }
    var edited by remember { mutableStateOf(false) }

    LaunchedEffect(c.id, attempt) {
        error = null; data = null
        try {
            data = withContext(Dispatchers.IO) {
                val bb = BBox.of(c.orderedPoints())
                val half = max(max(bb.widthMeters, bb.heightMeters) * 0.75, 600.0)
                val area = BBox.around(bb.center, half)
                val field = vm.dem.field(area)
                val mesh = TerrainMesh.build(field, area, 128)
                ReliefData(mesh, area, field.zoom, field.metersPerPixel(mesh.origin.lat))
            }
            val m = data!!.mesh
            if (dist == 0.0) dist = max(m.sizeX, m.sizeY) * 1.25
        } catch (e: Exception) { error = e.message ?: "Erreur inconnue" }
    }

    LaunchedEffect(data, showFeatures, attempt) {
        val d = data ?: return@LaunchedEffect
        if (!showFeatures || features != null) return@LaunchedEffect
        featBusy = true; featError = null
        try {
            // keep the request reasonable in dense cities: at most ~12 km² around the circuit
            val area = if (d.area.areaKm2 > 12.0) BBox.around(d.area.center, 1730.0) else d.area
            val r = vm.loadFeatures(area) { featNote = it }
            features = r.features
            featNote = (if (r.missingTiles > 0) "⚠ ${r.missingTiles}/${r.totalTiles} zones manquantes (serveur saturé) · " else "") +
                "${r.features.buildings.size} bâtiments (${r.features.knownHeightCount} avec hauteur OSM, les autres estimés à ${com.trackforge.core.osm.Features.DEFAULT_HEIGHT_M.toInt()} m) · ${r.features.trees.size} arbres · ${r.features.lamps.size} lampadaires" +
                (if (d.area.areaKm2 > 12.0) " · limité au centre de la zone" else "")
        } catch (e: Exception) { featError = e.message ?: "Erreur réseau" }
        finally { featBusy = false }
    }

    LaunchedEffect(texMode, data) {
        val d = data ?: return@LaunchedEffect
        texError = null
        if (texMode == 0) { texture = null; return@LaunchedEffect }
        texBusy = true
        try {
            val url = if (texMode == 2) vm.prefs.satelliteUrl else vm.prefs.tileUrl
            texture = vm.tex.stitch(d.area, url, d.mesh.origin)
        } catch (e: Exception) { texture = null; texMode = 0; texError = e.message }
        finally { texBusy = false }
    }

    val loc = remember(data) { data?.let { Geo.Local(it.mesh.origin) } }
    val local = remember(data, pts.toList()) { loc?.let { l -> pts.map { l.x(it) to l.y(it) } } ?: emptyList() }
    val localFeatures = remember(data, features, showFeatures) {
        val d = data; val f = features
        if (d != null && f != null && showFeatures) FeatureLocalizer.localizeAll(f, d.mesh) else LocalScene(emptyList(), emptyList(), emptyList(), emptyList())
    }
    val renderer = remember(data, local, texture, localFeatures) { data?.let { SceneRenderer(it.mesh, local, c.closed, texture?.map, localFeatures.buildings, localFeatures.areas, localFeatures.trees, localFeatures.lamps) } }
    val cum = remember(local) {
        val t = if (c.closed && local.size > 1) local + local.first() else local
        DoubleArray(t.size).also { a -> for (i in 1 until t.size) a[i] = a[i - 1] + hypot(t[i].first - t[i - 1].first, t[i].second - t[i - 1].second) }
    }
    LaunchedEffect(fly, data) {
        if (!fly) return@LaunchedEffect
        var last = 0L
        while (true) withFrameNanos { now -> if (last != 0L) flyPos += (now - last) / 1e9 * FLY_BASE_MS * flySpeed; last = now }
    }

    fun camera(): Camera3D {
        val t = if (c.closed && local.size > 1) local + local.first() else local
        if (fly && t.size > 1 && cum.last() > 10) {
            val sPos = if (c.closed) flyPos % cum.last() else flyPos.coerceAtMost(cum.last() - 1)
            val k = (cum.indexOfFirst { it > sPos }.let { if (it <= 0) 1 else it }).coerceAtMost(t.size - 1)
            val f = ((sPos - cum[k - 1]) / (cum[k] - cum[k - 1]).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
            val x = t[k - 1].first + (t[k].first - t[k - 1].first) * f; val y = t[k - 1].second + (t[k].second - t[k - 1].second) * f
            val ahead = minOf(sPos + 40, cum.last()); val j = cum.indexOfFirst { it >= ahead }.let { if (it < 0) t.size - 1 else it }
            val hx = t[j].first - x; val hy = t[j].second - y
            val az2 = if (hx * hx + hy * hy < 1e-6) az else Math.toDegrees(Math.atan2(-hx, hy))
            return Camera3D(az2, 14.0, 120.0, 65.0, x, y, 2.0)
        }
        return Camera3D(az, pitch, dist)
    }

    val paint = remember { Paint().apply { isAntiAlias = false; isFilterBitmap = true } }
    val shader = remember(texture) { texture?.let { BitmapShader(it.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) } }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0E13))) {
        val d = data
        if (d != null && renderer != null) {
            Canvas(Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (!fly) { az -= pan.x * 0.35; pitch = (pitch + pan.y * 0.25).coerceIn(10.0, 85.0) }
                        dist = (dist / zoom).coerceIn(300.0, 60000.0)
                    }
                }
                .pointerInput(editMode, sel, local, data) {
                    detectTapGestures { tap ->
                        if (!editMode || fly || loc == null) return@detectTapGestures
                        val cam = camera(); val w = size.width.toFloat(); val h = size.height.toFloat()
                        if (sel < 0) {
                            var best = -1; var bd = 56f * density
                            local.forEachIndexed { i, (x, y) ->
                                renderer.project(cam, w, h, exag.toDouble(), x, y)?.let { p -> val dd = hypot(p.first - tap.x, p.second - tap.y); if (dd < bd) { bd = dd; best = i } }
                            }
                            if (best >= 0) sel = best
                        } else {
                            val g = renderer.pickGround(cam, w, h, exag.toDouble(), tap.x, tap.y)
                            if (g != null) {
                                history.add(pts.toList()); pts[sel] = loc.toLatLon(g.first, g.second); sel = -1; edited = true
                            }
                        }
                    }
                }
            ) {
                val sc = renderer.render(camera(), size.width, size.height, exag.toDouble(), trackWidthM = if (realRoad) max(c.config.trackWidth, camera().distance / 250.0) else max(14.0, max(d.mesh.sizeX, d.mesh.sizeY) / 120),
                    road = if (realRoad) RoadStyle.REALISTIC else RoadStyle.HIGHLIGHT)
                drawIntoCanvas {
                    paint.shader = shader
                    it.nativeCanvas.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLES, sc.vertexCount * 2, sc.verts, 0,
                        if (shader != null) sc.texs else null, 0, sc.colors, 0, null, 0, 0, paint)
                }
                if (editMode && !fly) {
                    val cam = camera()
                    local.forEachIndexed { i, (x, y) ->
                        renderer.project(cam, size.width, size.height, exag.toDouble(), x, y)?.let { p ->
                            val selected = i == sel
                            drawCircle(if (selected) Color(0xFF22D3EE) else Color.White, if (selected) 14f else 6f, Offset(p.first, p.second), style = if (selected) Stroke(5f) else androidx.compose.ui.graphics.drawscope.Fill)
                        }
                    }
                }
            }
        } else if (error == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(); Spacer(Modifier.height(8.dp)); Text("Téléchargement du relief…", color = Color.White)
            }
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error!!, color = Orange); Spacer(Modifier.height(8.dp))
                Button({ attempt++ }) { Text("Réessayer") }
            }
        }
        FilledIconButton({ onClose() }, Modifier.padding(12.dp).align(Alignment.TopStart),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Panel.copy(alpha = 0.95f), contentColor = MaterialTheme.colorScheme.onSurface)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
        }
        if (texBusy || featBusy) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(16.dp).size(28.dp), strokeWidth = 3.dp)
        d?.let {
            val maxH = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
            SheetPanel(Modifier.align(Alignment.BottomCenter).heightIn(max = maxH)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                    Text("Altitude ${it.mesh.minH.roundToInt()}–${it.mesh.maxH.roundToInt()} m · résolution réelle ≈ ${it.resolutionM.roundToInt()} m/px (zoom ${it.zoom})",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                    Text("Exagération verticale ×%.1f (visuelle uniquement)".format(exag), style = MaterialTheme.typography.labelMedium)
                    Slider(exag, { exag = it }, valueRange = 1f..5f)
                    Text("Fond", style = MaterialTheme.typography.labelMedium, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(texMode == 0, { texMode = 0 }, { Text("Altitude") })
                        FilterChip(texMode == 1, { texMode = 1 }, { Text("Carte") })
                        if (vm.prefs.satelliteUrl.isNotBlank()) FilterChip(texMode == 2, { texMode = 2 }, { Text("Satellite") })
                    }
                    texError?.let { e -> Text("Texture indisponible : $e", style = MaterialTheme.typography.labelSmall, color = Orange) }
                    texture?.let { t -> Text("Texture : ${t.tileCount} tuiles, zoom ${t.zoom}. Respectez les conditions d'usage du fournisseur de tuiles.", style = MaterialTheme.typography.labelSmall, color = Muted) }
                    if (vm.prefs.satelliteUrl.isBlank()) Text("Satellite : renseignez une URL de tuiles dans Réglages.", style = MaterialTheme.typography.labelSmall, color = Muted)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(showFeatures, { showFeatures = !showFeatures }, { Text("Bâtiments, arbres, lampadaires, eau") })
                        FilterChip(realRoad, { realRoad = !realRoad }, { Text("Route réaliste") })
                    }
                    if (showFeatures) {
                        if (featError != null) { Text("Bâtiments indisponibles : $featError", style = MaterialTheme.typography.labelSmall, color = Orange); OutlinedButton({ attempt++ }) { Text("Réessayer les bâtiments") } }
                        else Text(featNote, style = MaterialTheme.typography.labelSmall, color = Muted)
                        Text("Éléments cartographiés dans OSM uniquement : volumes extrudés (toits plats), arbres isolés (tronc + couronne, 8 m si hauteur non indiquée), lampadaires (5 m par défaut ; visibles de près, en survol). Les arbres des forêts/parcs non cartographiés un par un ne sont pas générés ; grands lacs/forêts en relation OSM absents. Hauteurs estimées de bâtiments en gris-bleu.", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton({ fly = !fly; if (fly) editMode = false }) { Text(if (fly) "Arrêter le survol" else "Survol") }
                        if (fly) listOf(1f, 2f, 4f).forEach { v -> FilterChip(flySpeed == v, { flySpeed = v }, { Text("×${v.toInt()}") }) }
                        else FilterChip(editMode, { editMode = !editMode; sel = -1 }, { Text("Déplacer des points") })
                    }
                    if (fly) Text("Survol à vitesse constante (≈ 90 km/h × facteur) : repérage, pas un profil de vitesse réel.", style = MaterialTheme.typography.labelSmall, color = Muted)
                    if (editMode) {
                        Text(if (sel < 0) "Touchez un point blanc, puis l'endroit du relief où le placer." else "Point ${sel + 1} sélectionné : touchez sa nouvelle position sur le terrain.",
                            style = MaterialTheme.typography.labelMedium, color = Cyan)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (history.isNotEmpty()) OutlinedButton({ val prev = history.removeAt(history.lastIndex); pts.clear(); pts.addAll(prev); sel = -1; edited = history.isNotEmpty() }) { Text("Annuler") }
                            if (sel >= 0) OutlinedButton({ sel = -1 }) { Text("Désélectionner") }
                        }
                    }
                    if (edited) {
                        Text("Points déplacés : le tracé n'est plus forcément sur des routes OSM.", style = MaterialTheme.typography.labelSmall, color = Orange)
                        Button({
                            vm.loadIntoEditor(c.copy(points = pts.toList(), elevations = null, manuallyEdited = true, config = c.config.copy(direction = Direction.AS_DRAWN)))
                            vm.preview3d = null; onClose()
                        }) { Text("Ouvrir dans l'éditeur") }
                    } else if (onSave != null) Button(onSave) { Text("Enregistrer ce circuit") }
                    Text("Glisser : orbite · Pincer : zoom. Données SRTM/Terrarium : relief lissé (ni remblais ni ponts).", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
}
