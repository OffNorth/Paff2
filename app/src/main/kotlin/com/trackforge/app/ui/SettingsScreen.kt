package com.trackforge.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackforge.app.AppViewModel

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val p = vm.prefs
    var overpass by remember { mutableStateOf(p.overpassEndpoints.joinToString("\n")) }
    var nominatim by remember { mutableStateOf(p.nominatimUrl) }
    var tiles by remember { mutableStateOf(p.tileUrl) }
    var sat by remember { mutableStateOf(p.satelliteUrl) }
    var dem by remember { mutableStateOf(p.demUrl) }
    var elevUrl by remember { mutableStateOf(p.elevationUrl) }
    var fetchEle by remember { mutableStateOf(p.fetchElevation) }
    var days by remember { mutableFloatStateOf(p.cacheDays.toFloat()) }
    var cache by remember { mutableLongStateOf(vm.cacheSize()) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Réglages", style = MaterialTheme.typography.titleLarge)
        Text("Tous les services sont remplaçables. Les serveurs publics d'OpenStreetMap ne sont pas faits pour un usage intensif : renseignez vos propres instances (Overpass, tuiles, Nominatim) en production.", style = MaterialTheme.typography.bodySmall, color = Muted)
        OutlinedTextField(overpass, { overpass = it }, Modifier.fillMaxWidth(), label = { Text("Serveurs Overpass (un par ligne)") }, minLines = 2)
        OutlinedTextField(nominatim, { nominatim = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Recherche de lieux (Nominatim)") })
        OutlinedTextField(tiles, { tiles = it }, Modifier.fillMaxWidth(), label = { Text("Tuiles de carte {z}/{x}/{y}") }, minLines = 1)
        OutlinedTextField(sat, { sat = it }, Modifier.fillMaxWidth(), label = { Text("Tuiles satellite (optionnel, source licenciée)") }, minLines = 1)
        OutlinedTextField(dem, { dem = it }, Modifier.fillMaxWidth(), label = { Text("Tuiles d'altitude terrarium pour la 3D (optionnel)") }, minLines = 1)
        OutlinedTextField(elevUrl, { elevUrl = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("API d'altitude (compatible Open-Meteo)") })
        Row { Switch(fetchEle, { fetchEle = it }); Spacer(Modifier.width(10.dp)); Text("Récupérer les altitudes à l'enregistrement et à la génération") }
        Text("Durée du cache routes : ${days.toInt()} jours", style = MaterialTheme.typography.labelMedium)
        Slider(days, { days = it }, valueRange = 1f..60f)
        Button({
            p.overpassEndpoints = overpass.lines().map { it.trim() }.filter { it.isNotEmpty() }; p.nominatimUrl = nominatim.trim()
            p.tileUrl = tiles.trim(); p.satelliteUrl = sat.trim(); p.demUrl = dem.trim(); p.elevationUrl = elevUrl.trim()
            p.fetchElevation = fetchEle; p.cacheDays = days.toInt(); vm.reloadMapStyle(); vm.toast("Réglages enregistrés")
        }) { Text("Enregistrer") }
        HorizontalDivider()
        Text("Thème", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "Sombre", 2 to "Clair", 0 to "Système").forEach { (m, label) ->
                FilterChip(vm.themeMode == m, { vm.themeMode = m; vm.prefs.themeMode = m; vm.reloadMapStyle() }, { Text(label) })
            }
        }
        HorizontalDivider()
        Text("Données hors ligne (routes + relief) : ${cache / 1024} Ko (utilisable hors connexion)", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton({ vm.clearCache(); cache = vm.cacheSize() }) { Text("Vider le cache") }
        Text("Données © contributeurs OpenStreetMap (ODbL). Altitudes : Copernicus DEM via l'API configurée (≈ 90 m de résolution : précision limitée).", style = MaterialTheme.typography.labelSmall, color = Muted)
        Text("TrackForge " + LocalContext.current.let { c -> runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "" }, style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}
