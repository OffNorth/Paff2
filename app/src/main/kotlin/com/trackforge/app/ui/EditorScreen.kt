package com.trackforge.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.app.EditorTool
import com.trackforge.core.analysis.TrackStats
import com.trackforge.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, desc) }
}

@Composable
fun EditorScreen(vm: AppViewModel) {
    var showConfig by remember { mutableStateOf(false) }
    val version = vm.editorVersion
    @Suppress("ProduceStateDoesNotAssignValue")  // faux positif : value est assigné ci-dessous
    val stats by produceState<TrackStats?>(null, version, vm.draftConfig) {
        val c = vm.draftCircuit()
        value = if (c == null) null else withContext(Dispatchers.Default) { c.stats() }
    }
    val pts = vm.draftPoints()
    Box(Modifier.fillMaxSize()) {
        SheetPanel(Modifier.align(Alignment.BottomCenter)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(vm.draftName, { vm.draftName = it }, Modifier.weight(1f), singleLine = true, label = { Text("Nom du circuit") })
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.saveDraft() }, enabled = pts.size >= 3) { Icon(Icons.Default.Save, null); Spacer(Modifier.width(4.dp)); Text("Enregistrer") }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val tools = if (vm.manual) EditorTool.entries.filter { it != EditorTool.ROADS } else EditorTool.entries.filter { it != EditorTool.VERTEX }
                tools.forEach { t -> FilterChip(vm.editorTool == t, { vm.editorTool = t }, { Text(t.label) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                ToolButton(Icons.AutoMirrored.Filled.Undo, "Annuler", vm.canUndo) { vm.editorUndo() }
                ToolButton(Icons.AutoMirrored.Filled.Redo, "Rétablir", vm.canRedo) { vm.editorRedo() }
                ToolButton(Icons.Default.Backspace, if (vm.manual) "Supprimer le point" else "Retirer le dernier segment", pts.isNotEmpty()) { vm.editorRemoveLast() }
                ToolButton(Icons.Default.Loop, "Fermer le circuit", !vm.manual && pts.size >= 2 && !vm.draftClosed()) { vm.editorClose() }
                ToolButton(Icons.Default.SwapHoriz, "Inverser le sens", pts.size >= 2) { vm.editorReverse() }
                ToolButton(Icons.Default.EditLocationAlt, "Modifier le tracé (points)", !vm.manual && pts.size >= 3) { vm.enterManualMode() }
                ToolButton(Icons.Default.Tune, "Piste et équipements", pts.size >= 3) { showConfig = true }
                ToolButton(Icons.Default.DeleteSweep, "Tout effacer", pts.isNotEmpty() || vm.editingId != null) { vm.editorClear() }
            }
            val s = stats
            Text(
                when {
                    pts.isEmpty() -> if (vm.graph == null) "1. Onglet Explorer : chargez les routes. 2. Touchez une route ici pour démarrer." else "Touchez une route pour démarrer le tracé, puis les suivantes."
                    s == null -> "…"
                    else -> "${km(s.lengthM)} · ${s.cornerCount} virages (${s.hairpinCount} épingles) · difficulté ${s.difficultyLabel}" +
                        (if (vm.draftClosed()) " · fermé" else " · ouvert") + (if (vm.manual) " · points libres" else "")
                },
                style = MaterialTheme.typography.bodySmall, color = Muted)
            if (vm.manual) Text(
                when { vm.selectedVertex >= 0 -> "Point sélectionné : touchez sa nouvelle position."; vm.editorTool == EditorTool.VERTEX -> "Touchez un point pour le déplacer, ou le tracé pour en ajouter un."; else -> "Touchez le tracé." },
                style = MaterialTheme.typography.labelSmall, color = Cyan)
        }
    }
    if (showConfig) ConfigDialog(vm.draftConfig, { vm.draftConfig = it; vm.editorVersion++; vm.refreshOverlays() }, { showConfig = false })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConfigDialog(cfg: TrackConfig, onChange: (TrackConfig) -> Unit, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("OK") } },
        title = { Text("Piste et équipements") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LabeledSlider("Largeur de piste", cfg.trackWidth, 4f..20f, "m") { onChange(cfg.copy(trackWidth = it.toDouble())) }
                LabeledSlider("Accotements", cfg.shoulderWidth, 0f..6f, "m") { onChange(cfg.copy(shoulderWidth = it.toDouble())) }
                LabeledSlider("Zone de dégagement", cfg.runoffWidth, 0f..40f, "m") { onChange(cfg.copy(runoffWidth = it.toDouble())) }
                Text("Bordures", style = MaterialTheme.typography.labelMedium, color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { KerbType.entries.forEach { k -> FilterChip(cfg.kerbs == k, { onChange(cfg.copy(kerbs = k)) }, { Text(k.label) }) } }
                Text("Barrières", style = MaterialTheme.typography.labelMedium, color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { BarrierType.entries.forEach { b -> FilterChip(cfg.barriers == b, { onChange(cfg.copy(barriers = b)) }, { Text(b.label) }) } }
                Text("Sens de circulation", style = MaterialTheme.typography.labelMedium, color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Direction.entries.forEach { d -> FilterChip(cfg.direction == d, { onChange(cfg.copy(direction = d)) }, { Text(d.label) }) } }
                Spacer(Modifier.height(8.dp))
                Text("Départ à ${cfg.startFinishDist.toInt()} m · ${cfg.timingPoints.size} point(s) de chrono · stands : ${if (cfg.pit != null) "définis" else "aucun"}", style = MaterialTheme.typography.bodySmall)
                Row {
                    TextButton({ onChange(cfg.copy(timingPoints = emptyList())) }, enabled = cfg.timingPoints.isNotEmpty()) { Text("Effacer chronos") }
                    TextButton({ onChange(cfg.copy(pit = null)) }, enabled = cfg.pit != null) { Text("Effacer stands") }
                }
                Text("Les outils Départ / Chrono / Stands de l'éditeur placent ces éléments sur le tracé.", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        })
}

@Composable
fun LabeledSlider(label: String, value: Double, range: ClosedFloatingPointRange<Float>, unit: String, onChange: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Text("$label : ${"%.1f".format(v)} $unit", style = MaterialTheme.typography.labelMedium)
    Slider(v, { v = it; onChange(it) }, valueRange = range)
}
