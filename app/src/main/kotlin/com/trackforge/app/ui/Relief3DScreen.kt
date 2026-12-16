package com.trackforge.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.model.Circuit
import com.trackforge.core.terrain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private const val FLY_BASE_MS = 25.0

private class ReliefData(val mesh: TerrainMesh, val track: List<Pair<Double, Double>>, val zoom: Int, val resolutionM: Double)

/** Vrai relief 3D : tuiles d'altitude Terrarium (SRTM/…) → maillage, rendu logiciel sur Canvas. Rien n'est inventé. */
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
    var flyPos by remember { mutableDoubleStateOf(0.0) }   // distance along the track (m)

    LaunchedEffect(c.id, attempt) {
        error = null; data = null
        try {
            data = withContext(Dispatchers.IO) {
                val pts = c.orderedPoints()
                val bb = BBox.of(pts)
                val half = max(max(bb.widthMeters, bb.heightMeters) * 0.75, 600.0)
                val area = BBox.around(bb.center, half)
                val field = vm.dem.field(area)
                val z = field.zoom
                val mesh = TerrainMesh.build(field, area, 80)
                val loc = Geo.Local(mesh.origin)
                ReliefData(mesh, pts.map { loc.x(it) to loc.y(it) }, z, field.metersPerPixel(mesh.origin.lat))
            }
            val m = data!!.mesh
            if (dist == 0.0) dist = max(m.sizeX, m.sizeY) * 1.25
        } catch (e: Exception) { error = e.message ?: "Erreur inconnue" }
    }

    // cumulative length of the (closed) track in local metres, for the fly-through
    val cum = remember(data) {
        data?.track?.let { t ->
            val pts = if (c.closed && t.size > 1) t + t.first() else t
            DoubleArray(pts.size).also { a -> for (i in 1 until pts.size) a[i] = a[i - 1] + Math.hypot(pts[i].first - pts[i - 1].first, pts[i].second - pts[i - 1].second) }
        }
    }
    LaunchedEffect(fly, data) {
        if (!fly || cum == null) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) flyPos += (now - last) / 1e9 * FLY_BASE_MS * flySpeed
                last = now
            }
        }
    }

    Box(Modifier.fillMaxSize().background0()) {
        val d = data
        if (d != null) {
            val paint = remember { Paint().apply { isAntiAlias = false } }
            Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (!fly) { az -= pan.x * 0.35; pitch = (pitch + pan.y * 0.25).coerceIn(10.0, 85.0) }
                    dist = (dist / zoom).coerceIn(300.0, 60000.0)
                }
            }) {
                val cam = if (fly && cum != null && cum.last() > 10) {
                    val pts = if (c.closed && d.track.size > 1) d.track + d.track.first() else d.track
                    val sPos = if (c.closed) flyPos % cum.last() else flyPos.coerceAtMost(cum.last() - 1)
                    var k = cum.indexOfFirst { it > sPos }.let { if (it <= 0) 1 else it }
                    k = k.coerceAtMost(pts.size - 1)
                    val f = ((sPos - cum[k - 1]) / (cum[k] - cum[k - 1]).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
                    val x = pts[k - 1].first + (pts[k].first - pts[k - 1].first) * f
                    val y = pts[k - 1].second + (pts[k].second - pts[k - 1].second) * f
                    // look a little ahead so the camera follows the curve smoothly
                    val ahead = minOf(sPos + 40, cum.last()); val j = cum.indexOfFirst { it >= ahead }.let { if (it < 0) pts.size - 1 else it }
                    val hx = pts[j].first - x; val hy = pts[j].second - y
                    val az2 = if (hx * hx + hy * hy < 1e-6) az else Math.toDegrees(Math.atan2(-hx, hy))
                    Camera3D(az2, 14.0, 120.0, 65.0, x, y, 2.0)
                } else Camera3D(az, pitch, dist)
                val sc = SceneBuilder.build(d.mesh, d.track, c.closed, cam, size.width, size.height, exag.toDouble(), trackWidthM = max(14.0, max(d.mesh.sizeX, d.mesh.sizeY) / 120))
                drawIntoCanvas {
                    it.nativeCanvas.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLES, sc.vertexCount * 2, sc.verts, 0, null, 0, sc.colors, 0, null, 0, 0, paint)
                }
            }
        } else if (error == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(); Spacer(Modifier.height(8.dp)); Text("Téléchargement du relief…")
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
        d?.let {
            SheetPanel(Modifier.align(Alignment.BottomCenter)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium)
                Text("Altitude ${it.mesh.minH.roundToInt()}–${it.mesh.maxH.roundToInt()} m · résolution réelle ≈ ${it.resolutionM.roundToInt()} m/px (zoom ${it.zoom})",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
                Text("Exagération verticale ×%.1f (visuelle uniquement)".format(exag), style = MaterialTheme.typography.labelMedium)
                Slider(exag, { exag = it }, valueRange = 1f..5f)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ fly = !fly }) { Text(if (fly) "Arrêter le survol" else "Survol du circuit") }
                    if (fly) listOf(1f, 2f, 4f).forEach { v -> FilterChip(flySpeed == v, { flySpeed = v }, { Text("×${v.toInt()}") }) }
                }
                if (fly) Text("Survol à vitesse constante (≈ 90 km/h × facteur) : animation de repérage, pas un profil de vitesse réel.", style = MaterialTheme.typography.labelSmall, color = Muted)
                if (onSave != null) Button(onSave) { Text("Enregistrer ce circuit") }
                Text("Glisser : orbite · Pincer : zoom. Données SRTM/Terrarium : sur route, le relief du modèle est lissé (pas de remblais ni ponts).",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
    }
}

private fun Modifier.background0(): Modifier = this.then(Modifier.background(Color(0xFF0B0E13)))
