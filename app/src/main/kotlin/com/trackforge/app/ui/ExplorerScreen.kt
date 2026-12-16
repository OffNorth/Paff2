package com.trackforge.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel
import com.trackforge.core.osm.Overpass
import com.trackforge.core.osm.RoadClass

@Composable
fun MapFab(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, active: Boolean = false, onClick: () -> Unit) {
    FilledIconButton(onClick = onClick, modifier = Modifier.size(46.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (active) Orange else Panel.copy(alpha = 0.95f),
            contentColor = if (active) androidx.compose.ui.graphics.Color.Black else MaterialTheme.colorScheme.onSurface)) {
        Icon(icon, desc)
    }
}

@Composable
fun SearchField(vm: AppViewModel, modifier: Modifier = Modifier) {
    var q by remember { mutableStateOf("") }
    Column(modifier) {
        Surface(shape = RoundedCornerShape(28.dp), color = Panel.copy(alpha = 0.96f), shadowElevation = 6.dp) {
            TextField(
                value = q, onValueChange = { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Ville, lieu ou lat, lon") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (vm.searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else if (q.isNotEmpty()) IconButton({ q = ""; vm.searchResults = emptyList() }) { Icon(Icons.Default.Close, "Effacer") }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search(q) }),
                colors = TextFieldDefaults.colors(focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        }
        if (vm.searchResults.isNotEmpty()) {
            Surface(Modifier.padding(top = 6.dp), shape = RoundedCornerShape(16.dp), color = Panel.copy(alpha = 0.98f), shadowElevation = 6.dp) {
                Column {
                    vm.searchResults.forEach { r ->
                        Text(r.name, Modifier.fillMaxWidth().clickable { vm.goTo(r) }.padding(14.dp), maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                        HorizontalDivider(color = PanelHigh)
                    }
                }
            }
        }
    }
}

@Composable
fun ExplorerScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var showFilter by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) vm.locate(ctx) else vm.toast("Autorisation de localisation refusée")
    }
    Box(Modifier.fillMaxSize()) {
        SearchField(vm, Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth())

        Column(Modifier.align(Alignment.CenterEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MapFab(Icons.Default.MyLocation, "Ma position") {
                perm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            if (vm.prefs.satelliteUrl.isNotBlank()) MapFab(Icons.Default.Layers, "Satellite", vm.map.satellite) { vm.map.applySatellite(!vm.map.satellite); vm.prefs.useSatellite = vm.map.satellite }
            MapFab(Icons.Default.Straighten, "Mesurer", vm.measuring) { vm.measuring = !vm.measuring; if (!vm.measuring) vm.clearMeasure() }
            MapFab(Icons.Default.FilterAlt, "Catégories", showFilter) { showFilter = true }
            MapFab(if (vm.showRoads) Icons.Default.Visibility else Icons.Default.VisibilityOff, "Routes", vm.showRoads) { vm.showRoads = !vm.showRoads; vm.refreshOverlays() }
        }

        SheetPanel(Modifier.align(Alignment.BottomCenter)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Routes OpenStreetMap", style = MaterialTheme.typography.titleMedium)
                    Text(vm.roadStatus, style = MaterialTheme.typography.bodySmall, color = Muted)
                    Text("Vue : ${vm.areaLabel()} (max ${Overpass.MAX_AREA_KM2.toInt()} km²)", style = MaterialTheme.typography.labelSmall,
                        color = if (vm.canLoadView()) Muted else MaterialTheme.colorScheme.error)
                }
                Button(onClick = { vm.loadRoadsForView() }, enabled = !vm.roadsLoading && vm.canLoadView()) {
                    if (vm.roadsLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = androidx.compose.ui.graphics.Color.Black)
                    else Icon(Icons.Default.Download, null)
                    Spacer(Modifier.width(6.dp)); Text("Charger la vue")
                }
            }
            OutlinedButton({ vm.downloadZone() }, Modifier.fillMaxWidth().padding(top = 6.dp), enabled = !vm.zoneBusy && !vm.roadsLoading && vm.canLoadView()) {
                if (vm.zoneBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Default.CloudDownload, null)
                Spacer(Modifier.width(6.dp)); Text("Enregistrer cette zone hors ligne (routes + relief)")
            }
            vm.selectedEdge?.let { e ->
                Spacer(Modifier.height(8.dp)); HorizontalDivider(color = PanelHigh); Spacer(Modifier.height(8.dp))
                Text((e.name ?: "(sans nom)") + (e.ref?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
                Text("${e.highway} · ${meters(e.length)} · revêtement ${e.surface ?: "inconnu"} · vitesse max ${e.maxspeedKmh?.let { "$it km/h" } ?: "inconnue"} · " +
                    (if (e.canForward && e.canBackward) "double sens" else "sens unique") + (if (e.roundabout) " · rond-point" else ""),
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (vm.measuring) {
                Spacer(Modifier.height(8.dp)); HorizontalDivider(color = PanelHigh); Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Straighten, null, tint = Orange); Spacer(Modifier.width(8.dp))
                    Text(if (vm.measurePts.size < 2) "Touchez la carte pour poser des points" else "Distance : ${km(vm.measureDistance())}", Modifier.weight(1f))
                    TextButton({ vm.clearMeasure() }) { Text("Effacer") }
                }
            }
        }
    }

    if (showFilter) AlertDialog(
        onDismissRequest = { showFilter = false },
        title = { Text("Catégories de routes") },
        text = {
            Column {
                Text("Les routes interdites aux véhicules motorisés, chemins piétons et voies privées sont toujours exclus.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(8.dp))
                RoadClass.entries.forEach { c ->
                    Row(Modifier.fillMaxWidth().clickable { vm.toggleClass(c) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c in vm.roadClasses, { vm.toggleClass(c) }); Text(c.label)
                    }
                }
            }
        },
        confirmButton = { TextButton({ showFilter = false; if (vm.graph != null) vm.loadRoadsForView() }) { Text("Appliquer") } },
    )
}
