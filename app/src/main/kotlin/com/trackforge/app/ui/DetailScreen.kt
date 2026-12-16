package com.trackforge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.core.model.CircuitSource
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(vm: AppViewModel) {
    val c = vm.detail ?: return
    val s = vm.detailStats
    var showExport by remember { mutableStateOf(false) }
    var showConfig by remember { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var autoRotate by remember { mutableStateOf(false) }
    val demo = c.id.startsWith("demo-")
    // 0 = réduit (carte visible), 1 = moitié, 2 = grand
    var level by rememberSaveable { mutableIntStateOf(1) }
    val screenH = LocalConfiguration.current.screenHeightDp
    val maxH = when (level) { 0 -> 118.dp; 1 -> (screenH * 0.42f).dp; else -> (screenH * 0.78f).dp }

    LaunchedEffect(vm.view3d, autoRotate) {
        while (vm.view3d && autoRotate) { vm.map.rotateBy(0.8); delay(33) }
    }

    var showRelief by rememberSaveable { mutableStateOf(false) }
    if (showRelief) { Relief3DScreen(vm, c, onClose = { showRelief = false }); return }

    Box(Modifier.fillMaxSize()) {
        FilledIconButton({ vm.openDetail(null) }, Modifier.padding(12.dp).align(Alignment.TopStart),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Panel.copy(alpha = 0.95f), contentColor = MaterialTheme.colorScheme.onSurface)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
        }
        Column(Modifier.align(Alignment.TopEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MapFab(Icons.Default.ViewInAr, "Vue 3D", vm.view3d) {
                vm.view3d = !vm.view3d
                if (vm.view3d) { vm.map.tilt(65.0, 20.0); if (vm.prefs.demUrl.isNotBlank()) vm.map.applyTerrain(true) }
                else { vm.map.tilt(0.0, 0.0); autoRotate = false; vm.map.applyTerrain(false) }
            }
            MapFab(Icons.Default.Terrain, "Relief 3D réel", false) { showRelief = true }
            if (vm.view3d) MapFab(Icons.Default.Autorenew, "Rotation", autoRotate) { autoRotate = !autoRotate }
        }

        SheetPanel(Modifier.align(Alignment.BottomCenter).heightIn(max = maxH)) {
            // poignée : glisser vers le bas pour réduire, vers le haut pour agrandir (ou toucher)
            var drag by remember { mutableFloatStateOf(0f) }
            Box(Modifier.fillMaxWidth().height(30.dp)
                .clickable { level = (level + 1) % 3 }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { drag = 0f },
                        onVerticalDrag = { ch, amount -> drag += amount; ch.consume() },
                        onDragEnd = { if (drag > 50f) level = maxOf(0, level - 1) else if (drag < -50f) level = minOf(2, level + 1) },
                    )
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.width(48.dp).height(5.dp).background(Muted, RoundedCornerShape(3.dp)))
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(c.name, style = MaterialTheme.typography.titleLarge)
                Text(CircuitSource.entries.firstOrNull { it.name == c.source }?.label ?: c.source, style = MaterialTheme.typography.labelMedium, color = Cyan)
                if (c.notes.isNotBlank()) Text(c.notes, style = MaterialTheme.typography.bodySmall, color = Muted)
                if (c.manuallyEdited) Text("Tracé modifié manuellement : peut s'écarter des routes OSM.", style = MaterialTheme.typography.labelSmall, color = Orange)
                Spacer(Modifier.height(8.dp))

                if (s == null) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Stat("Longueur", km(s.lengthM), accent = Orange)
                        Stat("Virages", "${s.cornerCount}")
                        Stat("Épingles", "${s.hairpinCount}")
                        Stat("Virages rapides", "${s.fastCornerCount}")
                        Stat("Lignes droites", "${s.straightCount}")
                        Stat("Plus longue droite", meters(s.longestStraightM))
                        Stat("Difficulté", "${s.difficultyLabel} (${s.difficulty})", accent = Cyan)
                        Stat("Variété", "${(s.curvatureVariety * 100).roundToInt()} %")
                        s.elevation?.let {
                            Stat("Dénivelé +", "${it.gainM.roundToInt()} m"); Stat("Dénivelé −", "${it.lossM.roundToInt()} m")
                            Stat("Altitude min", "${it.minM.roundToInt()} m"); Stat("Altitude max", "${it.maxM.roundToInt()} m")
                            Stat("Pente max", "%.1f %%".format(it.maxGradientPct))
                        }
                        if (s.corners.isNotEmpty()) {
                            Stat("Rayon min", "${s.corners.minOf { it.minRadius }.roundToInt()} m")
                            Stat("Rayon moyen (min/virage)", "${s.meanMinRadius.roundToInt()} m")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Profil d'altitude", style = MaterialTheme.typography.titleSmall)
                    val e = s.elevation
                    if (e != null) ElevationChart(e)
                    else {
                        Text("Altitude indisponible pour ce circuit : rien n'est inventé.", style = MaterialTheme.typography.bodySmall, color = Muted)
                        OutlinedButton({ vm.fetchDetailElevation() }) { Icon(Icons.Default.Terrain, null); Spacer(Modifier.width(6.dp)); Text("Récupérer les altitudes (réseau)") }
                    }
                    if (vm.view3d) Text(if (vm.prefs.demUrl.isBlank()) "Vue 3D inclinée avec rotation. Pour le relief réel, renseignez une source de tuiles d'altitude dans Réglages." else "Relief 3D actif (source d'altitude configurée).",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                    Spacer(Modifier.height(10.dp))
                    val lap = remember(c.id, c.updatedAt, c.config.direction) { com.trackforge.core.analysis.LapEstimator.estimate(c.orderedPoints(), c.closed) }
                    if (lap != null) {
                        Text("Tour estimé (indicatif)", style = MaterialTheme.typography.titleSmall)
                        val t = lap.lapTimeS.roundToInt()
                        Text("%d:%02d · moyenne %d km/h · vmax %d · vmin %d km/h".format(t / 60, t % 60, lap.avgSpeedKmh.roundToInt(), lap.topSpeedKmh.roundToInt(), lap.minSpeedKmh.roundToInt()), style = MaterialTheme.typography.bodyMedium)
                        lap.sectors.forEach { sc ->
                            val st = sc.timeS.roundToInt()
                            Text("Secteur ${sc.index} : ${st / 60}:%02d · ${sc.avgKmh.roundToInt()} km/h moy. · ${sc.minKmh.roundToInt()} km/h mini".format(st % 60), style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        Text("Modèle simple (adhérence µ=0,8, 160 km/h max, accélération 4,5 m/s², freinage 8 m/s²) : ni pente, ni revêtement, ni pilote. Sert à comparer des tracés, pas à prédire un chrono.", style = MaterialTheme.typography.labelSmall, color = Muted)
                        Spacer(Modifier.height(10.dp))
                    }
                    Text("Virages (${s.cornerCount})", style = MaterialTheme.typography.titleSmall)
                    if (s.corners.isEmpty()) Text("Aucun virage significatif détecté.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    s.corners.forEach { CornerRow(it) }
                    Spacer(Modifier.height(8.dp))
                    s.warnings.forEach { Text("• $it", style = MaterialTheme.typography.labelSmall, color = Muted) }
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ vm.loadIntoEditor(c) }) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(4.dp)); Text("Modifier") }
                    FilledTonalButton({ showExport = true }) { Icon(Icons.Default.IosShare, null); Spacer(Modifier.width(4.dp)); Text("Exporter") }
                    FilledTonalButton({ showShare = true }) { Icon(Icons.Default.QrCode2, null); Spacer(Modifier.width(4.dp)); Text("Lien / QR") }
                    FilledTonalButton({ showConfig = true }) { Icon(Icons.Default.Tune, null); Spacer(Modifier.width(4.dp)); Text("Piste") }
                    if (demo) OutlinedButton({ vm.saveDemoCopy(c) }) { Text("Copier") }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
    if (showExport) ExportDialog(vm, c) { showExport = false }
    if (showShare) ShareLinkDialog(vm, c) { showShare = false }
    if (showConfig) ConfigDialog(c.config, { vm.updateDetailConfig(it) }, { showConfig = false })
}
