package com.trackforge.app.ui

import android.graphics.BitmapFactory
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
import com.trackforge.app.data.Http
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.model.Circuit
import com.trackforge.core.terrain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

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

    LaunchedEffect(c.id, attempt) {
        error = null; data = null
        try {
            data = withContext(Dispatchers.IO) {
                val pts = c.orderedPoints()
                val bb = BBox.of(pts)
                val half = max(max(bb.widthMeters, bb.heightMeters) * 0.75, 600.0)
                val area = BBox.around(bb.center, half)
                val z = Terrarium.chooseZoom(area)
                val tpl = vm.prefs.demUrl.ifBlank { Terrarium.URL }
                val tiles = HashMap<Pair<Int, Int>, IntArray>()
                var failed = 0
                for ((x, y) in Terrarium.tilesFor(area, z)) {
                    try {
                        val bytes = Http.bytes(tpl.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"))
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("tuile illisible")
                        val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height); bmp.recycle()
                        if (px.size == Terrarium.TILE * Terrarium.TILE) tiles[x to y] = px else failed++
                    } catch (e: Exception) { failed++ }
                }
                if (tiles.isEmpty()) throw IllegalStateException("Aucune tuile d'altitude téléchargée. Vérifiez la connexion (source : ${tpl.substringAfter("//").substringBefore('/')}).")
                if (failed > 0) throw IllegalStateException("$failed tuile(s) d'altitude sur ${failed + tiles.size} manquantes : relief incomplet refusé plutôt qu'inventé. Réessayez.")
                val field = HeightField.fromTiles(z, tiles)
                val mesh = TerrainMesh.build(field, area, 80)
                val loc = Geo.Local(mesh.origin)
                ReliefData(mesh, pts.map { loc.x(it) to loc.y(it) }, z, field.metersPerPixel(mesh.origin.lat))
            }
            val m = data!!.mesh
            if (dist == 0.0) dist = max(m.sizeX, m.sizeY) * 1.25
        } catch (e: Exception) { error = e.message ?: "Erreur inconnue" }
    }

    Box(Modifier.fillMaxSize().background0()) {
        val d = data
        if (d != null) {
            val paint = remember { Paint().apply { isAntiAlias = false } }
            Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    az -= pan.x * 0.35; pitch = (pitch + pan.y * 0.25).coerceIn(10.0, 85.0)
                    dist = (dist / zoom).coerceIn(300.0, 60000.0)
                }
            }) {
                val cam = Camera3D(az, pitch, dist)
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
                if (onSave != null) Button(onSave) { Text("Enregistrer ce circuit") }
                Text("Glisser : orbite · Pincer : zoom. Données SRTM/Terrarium : sur route, le relief du modèle est lissé (pas de remblais ni ponts).",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
    }
}

private fun Modifier.background0(): Modifier = this.then(Modifier.background(Color(0xFF0B0E13)))
