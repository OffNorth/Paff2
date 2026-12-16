package com.trackforge.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.core.generator.CircuitType
import com.trackforge.core.generator.Difficulty
import com.trackforge.core.generator.GeneratorParams
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GeneratorScreen(vm: AppViewModel) {
    var expanded by remember { mutableStateOf(true) }
    var hidden by remember { mutableStateOf(false) }   // panneau réduit : la carte reste visible
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.5f).dp
    Box(Modifier.fillMaxSize()) {
        SheetPanel(Modifier.align(Alignment.BottomCenter).heightIn(max = maxH)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Générateur automatique", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton({ expanded = !expanded; hidden = false }) { Icon(Icons.Default.Tune, "Paramètres") }
                IconButton({ hidden = !hidden }) { Icon(if (hidden) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Réduire / agrandir") }
            }
            if (!hidden) LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (expanded) item {
                    Text("Centre de recherche : le centre de la carte", style = MaterialTheme.typography.labelMedium, color = Muted)
                    Text("Rayon : ${vm.genRadius.roundToInt()} m", style = MaterialTheme.typography.labelMedium)
                    Slider(vm.genRadius, { vm.genRadius = it }, valueRange = 500f..3800f)
                    Text("Longueur : ${"%.1f".format(vm.genMin / 1000)} – ${"%.1f".format(vm.genMax / 1000)} km", style = MaterialTheme.typography.labelMedium)
                    RangeSlider(vm.genMin..vm.genMax, { vm.genMin = it.start; vm.genMax = it.endInclusive }, valueRange = 500f..30000f)
                    Text("Type de circuit", style = MaterialTheme.typography.labelMedium, color = Muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircuitType.entries.forEach { t -> FilterChip(vm.genType == t, { vm.genType = t }, { Text(t.label.removePrefix("Circuit ")) }) }
                    }
                    Text("Difficulté", style = MaterialTheme.typography.labelMedium, color = Muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(vm.genDifficulty == null, { vm.genDifficulty = null }, { Text("Indifférente") })
                        Difficulty.entries.forEach { d -> FilterChip(vm.genDifficulty == d, { vm.genDifficulty = d }, { Text(d.label) }) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(vm.genCorners, { vm.genCorners = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), singleLine = true, label = { Text("Virages souhaités") })
                        OutlinedTextField(vm.genGain, { vm.genGain = it.filter { c -> c.isDigit() }.take(5) }, Modifier.weight(1f), singleLine = true, label = { Text("Dénivelé + (m)") })
                    }
                    Text("Filtres", style = MaterialTheme.typography.labelMedium, color = Muted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(vm.genAvoidResidential, { vm.genAvoidResidential = it }); Spacer(Modifier.width(8.dp))
                        Text("Éviter les rues résidentielles / de service", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(vm.genMinSpeed, { vm.genMinSpeed = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), singleLine = true, label = { Text("Exclure ≤ (km/h)") })
                        OutlinedTextField(vm.genMaxGradient, { vm.genMaxGradient = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), singleLine = true, label = { Text("Pente max (%)") })
                    }
                    OutlinedTextField(vm.genExcludeNames, { vm.genExcludeNames = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Rues à exclure (séparées par des virgules)") })
                    Text("Catégories de routes : ${vm.roadClasses.joinToString { it.label }} (modifiables dans Explorer).", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (vm.genRunning) {
                            OutlinedButton({ vm.cancelGenerate() }) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(4.dp)); Text("Arrêter et garder") }
                            Spacer(Modifier.width(10.dp)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else Button({ vm.generate(); expanded = false }) { Icon(Icons.Default.AutoAwesome, null); Spacer(Modifier.width(6.dp)); Text("Générer") }
                        Spacer(Modifier.width(10.dp))
                        Text(vm.genProgress, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                    }
                }
                itemsIndexed(vm.candidates) { i, c ->
                    val sel = i == vm.selectedCandidate
                    Card(Modifier.fillMaxWidth().clickable { vm.selectCandidate(i) },
                        colors = CardDefaults.cardColors(containerColor = if (sel) PanelHigh else Panel),
                        border = if (sel) androidx.compose.foundation.BorderStroke(1.5.dp, Cyan) else null) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("#${i + 1} · ${km(c.lengthM)}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text("${c.score.roundToInt()}/100", color = Orange, style = MaterialTheme.typography.titleSmall)
                            }
                            Text("${c.stats.cornerCount} virages · ${c.stats.hairpinCount} épingles · ligne droite max ${c.stats.longestStraightM.toInt()} m · difficulté ${c.stats.difficultyLabel}" +
                                (c.stats.elevation?.let { " · +${it.gainM.roundToInt()} m" } ?: " · altitude n/d"),
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            if (sel) {
                                Spacer(Modifier.height(6.dp))
                                c.breakdown.entries.chunked(2).forEach { row ->
                                    Row { row.forEach { (k, v) -> Text("$k ${(v * 100).roundToInt()}%", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = Muted) } }
                                }
                                Text("Boucle routière candidate : ce n'est pas un circuit homologué ; vérifiez la législation locale avant tout usage.",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                Row {
                                    TextButton({ vm.previewCandidate3d(i) }) { Icon(Icons.Default.ViewInAr, null); Spacer(Modifier.width(4.dp)); Text("Simuler 3D") }
                                    TextButton({ vm.saveCandidate(i) }) { Icon(Icons.Default.Save, null); Spacer(Modifier.width(4.dp)); Text("Enregistrer") }
                                    TextButton({ vm.loadIntoEditor(vm.candidateToCircuit(c, "${vm.genType.label} ${i + 1}")) }) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(4.dp)); Text("Éditer") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
