package com.trackforge.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.trackforge.app.AppViewModel
import com.trackforge.app.ExportFormat
import com.trackforge.core.analysis.TrackStats
import com.trackforge.core.model.Circuit
import com.trackforge.core.model.CircuitSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

fun shareFile(ctx: Context, f: File, mime: String) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    val i = Intent(Intent.ACTION_SEND).apply {
        type = mime; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, f.nameWithoutExtension)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(i, "Partager ${f.name}"))
}

@Composable
fun ExportDialog(vm: AppViewModel, c: Circuit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var pendingSave by remember { mutableStateOf<ExportFormat?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val fmt = pendingSave
        if (uri != null && fmt != null) vm.exportAsync(c, fmt) { f ->
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                vm.toast("Exporté : ${f.name}")
            }.onFailure { vm.toast("Enregistrement impossible : ${it.message}") }
        }
        pendingSave = null
    }
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("Fermer") } },
        title = { Text("Exporter « ${c.name} »") },
        text = {
            Column {
                if (vm.exportBusy) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Préparation de l'export…", style = MaterialTheme.typography.bodySmall)
                }
                ExportFormat.entries.forEach { fmt ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(fmt.label, Modifier.weight(1f))
                        IconButton({ vm.exportAsync(c, fmt) { f -> runCatching { shareFile(ctx, f, fmt.mime) }.onFailure { vm.toast("Partage impossible : ${it.message}") } } }, enabled = !vm.exportBusy) { Icon(Icons.Default.Share, "Partager") }
                        IconButton({ pendingSave = fmt; saver.launch(vm.exportName(c, fmt)) }, enabled = !vm.exportBusy) { Icon(Icons.Default.SaveAlt, "Enregistrer") }
                    }
                }
                val haveTerrain = vm.beamTerrain?.first == c.id
                OutlinedButton({ vm.fetchBeamTerrain(c) }, enabled = !vm.beamBusy && !haveTerrain) {
                    if (vm.beamBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Terrain, null)
                    Spacer(Modifier.width(6.dp)); Text(if (haveTerrain) "Relief + bâtiments inclus dans BeamNG ✓" else "BeamNG : inclure relief + bâtiments OSM (réseau)")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(vm.beamFakeScenery, { vm.beamFakeScenery = it })
                    Text("BeamNG : décor fictif si OSM n'en a pas (stands, tribune, arbres, lampadaires, maisons — marqué FICTIF)", style = MaterialTheme.typography.bodySmall)
                }
                Text("BeamNG : avec « inclure relief », l'archive contient un niveau complet (terrain .ter, route lissée posée sur le terrain, décor, ciel, point de départ) — expérimental, jamais testé dans le jeu par TrackForge. Sans relief : pas de sol, donc pas jouable. Route, arbres, lampadaires et bâtiments = modèles 3D et textures générés par TrackForge et inclus dans l'archive (aucun asset du jeu requis). Installation : README_BEAMNG.txt dans l'archive.",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        })
}

@Composable
private fun CircuitRow(vm: AppViewModel, c: Circuit, onMenu: () -> Unit) {
    @Suppress("ProduceStateDoesNotAssignValue")
    val stats by produceState<TrackStats?>(null, c.id, c.updatedAt) { value = withContext(Dispatchers.Default) { c.stats() } }
    Card(Modifier.fillMaxWidth().clickable { vm.openDetail(c) }, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(CircuitSource.entries.firstOrNull { it.name == c.source }?.label ?: c.source, style = MaterialTheme.typography.labelSmall, color = Cyan)
                Text("${km(c.lengthM)} · " + (if (c.closed) "fermé" else "ouvert") + (stats?.let { " · ${it.cornerCount} virages · ${it.difficultyLabel}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            IconButton(onMenu) { Icon(Icons.Default.MoreVert, "Actions") }
        }
    }
}

@Composable
fun LibraryScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var menuFor by remember { mutableStateOf<Circuit?>(null) }
    var renameFor by remember { mutableStateOf<Circuit?>(null) }
    var exportFor by remember { mutableStateOf<Circuit?>(null) }
    var mergeFor by remember { mutableStateOf<Circuit?>(null) }
    var deleteFor by remember { mutableStateOf<Circuit?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Import"
            vm.importText(text, name)
        }.onFailure { vm.toast("Lecture impossible : ${it.message}") }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Mes circuits", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            FilledTonalButton({ importer.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Importer GPX / GeoJSON") }
            OutlinedButton({
                val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (com.trackforge.core.io.ShareLink.isLink(clip)) vm.importText(clip, "Lien") else vm.toast("Copiez d'abord un lien trackforge://… dans le presse-papiers")
            }) { Icon(Icons.Default.Link, null); Spacer(Modifier.width(6.dp)); Text("Importer un lien") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (vm.circuits.isEmpty()) item {
                Text("Aucun circuit pour l'instant. Créez-en un avec l'éditeur ou le générateur, importez un fichier, ou copiez un exemple ci-dessous.", color = Muted)
            }
            items(vm.circuits, key = { it.id }) { c -> CircuitRow(vm, c) { menuFor = c } }
            item { Spacer(Modifier.height(10.dp)); Text("Exemples (géométrie synthétique, pas des routes OSM)", style = MaterialTheme.typography.titleSmall, color = Muted) }
            items(vm.demoCircuits(), key = { it.id }) { c -> CircuitRow(vm, c) { menuFor = c } }
        }
    }

    menuFor?.let { c ->
        val demo = c.id.startsWith("demo-")
        AlertDialog(onDismissRequest = { menuFor = null }, confirmButton = {}, title = { Text(c.name, maxLines = 2) }, text = {
            Column {
                @Composable fun Item(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
                    Row(Modifier.fillMaxWidth().clickable { menuFor = null; onClick() }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, tint = Orange); Spacer(Modifier.width(14.dp)); Text(label)
                    }
                }
                Item(Icons.Default.Visibility, "Voir / analyser") { vm.openDetail(c) }
                Item(Icons.Default.Edit, "Modifier dans l'éditeur") { vm.loadIntoEditor(c) }
                Item(Icons.Default.IosShare, "Exporter / partager") { exportFor = c }
                if (demo) Item(Icons.Default.ContentCopy, "Copier dans Mes circuits") { vm.saveDemoCopy(c) }
                else {
                    Item(Icons.Default.DriveFileRenameOutline, "Renommer") { renameFor = c }
                    Item(Icons.Default.ContentCopy, "Dupliquer") { vm.duplicate(c.id) }
                    if (!c.closed) Item(Icons.Default.CallMerge, "Fusionner avec un autre tracé") { mergeFor = c }
                    Item(Icons.Default.Delete, "Supprimer") { deleteFor = c }
                }
            }
        })
    }
    renameFor?.let { c ->
        var name by remember(c.id) { mutableStateOf(c.name) }
        AlertDialog(onDismissRequest = { renameFor = null }, title = { Text("Renommer") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ vm.rename(c.id, name); renameFor = null }) { Text("OK") } },
            dismissButton = { TextButton({ renameFor = null }) { Text("Annuler") } })
    }
    exportFor?.let { ExportDialog(vm, it) { exportFor = null } }
    deleteFor?.let { c ->
        AlertDialog(onDismissRequest = { deleteFor = null }, title = { Text("Supprimer « ${c.name} » ?") },
            text = { Text("Cette action est définitive.") },
            confirmButton = { TextButton({ vm.delete(c.id); deleteFor = null }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleteFor = null }) { Text("Annuler") } })
    }
    mergeFor?.let { a ->
        val others = vm.circuits.filter { it.id != a.id && !it.closed }
        AlertDialog(onDismissRequest = { mergeFor = null }, confirmButton = {}, title = { Text("Fusionner « ${a.name} » avec…") }, text = {
            Column {
                if (others.isEmpty()) Text("Aucun autre tracé ouvert. La fusion exige que les extrémités se rejoignent (≤ 5 m).")
                others.forEach { b -> TextButton({ vm.merge(a, b); mergeFor = null }) { Text(b.name) } }
            }
        })
    }
}
