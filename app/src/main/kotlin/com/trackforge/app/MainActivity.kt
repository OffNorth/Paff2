package com.trackforge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.trackforge.app.map.MapHost
import com.trackforge.app.map.MapLifecycle
import com.trackforge.app.ui.*

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = CrashReport.pending(this)
        if (report != null) { showReport(report); return }
        handleLink(intent)
        setContent { TrackForgeTheme(vm.themeMode) { App(vm) } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** `trackforge://c/…` opened from a QR scan or a message: imports the circuit into the library. */
    private fun handleLink(intent: android.content.Intent?) {
        val link = intent?.data?.takeIf { it.scheme == com.trackforge.core.io.ShareLink.SCHEME }?.toString() ?: return
        vm.importText(link, "Lien")
        intent.data = null
    }

    /** Plain views on purpose: must work even if Compose or the map is what crashed. */
    private fun showReport(report: String) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = android.widget.TextView(this).apply {
            setTextIsSelectable(true); textSize = 11f; setTextColor(0xFFE6EAF0.toInt()); typeface = android.graphics.Typeface.MONOSPACE
            this.text = report
        }
        fun button(label: String, onClick: () -> Unit) = android.widget.Button(this).apply { this.text = label; setOnClickListener { onClick() } }
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad); setBackgroundColor(0xFF0E1013.toInt())
            addView(android.widget.TextView(this@MainActivity).apply { this.text = "TrackForge a planté au dernier lancement"; textSize = 18f; setTextColor(0xFFFF7A1A.toInt()) })
            addView(android.widget.TextView(this@MainActivity).apply { this.text = "Copiez ce rapport et envoyez-le pour correction."; setTextColor(0xFF8B96A5.toInt()) })
            addView(button("Copier") {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("crash", report))
                android.widget.Toast.makeText(this@MainActivity, "Copié", android.widget.Toast.LENGTH_SHORT).show()
            })
            addView(button("Partager") {
                startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, report), "Rapport"))
            })
            addView(button("Ignorer et relancer l'application") { CrashReport.clear(this@MainActivity); recreate() })
        }
        val scroll = android.widget.ScrollView(this).apply { setBackgroundColor(0xFF0E1013.toInt()); addView(col.also { it.addView(text) }) }
        setContentView(scroll)
    }
}

@Composable
fun App(vm: AppViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) { vm.message?.let { snackbar.showSnackbar(it); vm.message = null } }
    MapLifecycle(vm.map)
    BackHandler(vm.detail != null) { vm.openDetail(null) }

    val showMap = vm.tab == Tab.EXPLORER || vm.tab == Tab.EDITOR || vm.tab == Tab.GENERATOR || (vm.tab == Tab.LIBRARY && vm.detail != null)
    Scaffold(
        containerColor = Anthracite,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                val items = listOf(
                    Tab.EXPLORER to Icons.Default.Explore, Tab.EDITOR to Icons.Default.Route, Tab.GENERATOR to Icons.Default.AutoAwesome,
                    Tab.LIBRARY to Icons.Default.Flag, Tab.SETTINGS to Icons.Default.Settings)
                items.forEach { (t, icon) ->
                    NavigationBarItem(selected = vm.tab == t, onClick = { vm.selectTab(t) }, icon = { Icon(icon, t.label) },
                        label = { Text(when (t) { Tab.LIBRARY -> "Circuits"; Tab.GENERATOR -> "Générer"; else -> t.label }, maxLines = 1, softWrap = false,
                            style = MaterialTheme.typography.labelSmall) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = androidx.compose.ui.graphics.Color.Black, indicatorColor = Orange))
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (showMap) MapHost(vm.map, Modifier.fillMaxSize())
            when (vm.tab) {
                Tab.EXPLORER -> ExplorerScreen(vm)
                Tab.EDITOR -> EditorScreen(vm)
                Tab.GENERATOR -> GeneratorScreen(vm)
                Tab.LIBRARY -> if (vm.detail != null) DetailScreen(vm) else LibraryScreen(vm)
                Tab.SETTINGS -> SettingsScreen(vm)
            }
            vm.preview3d?.let { p ->
                Relief3DScreen(vm, p, onClose = { vm.preview3d = null }, onSave = if (vm.tab == Tab.GENERATOR) ({ vm.saveCandidate(vm.selectedCandidate); vm.preview3d = null }) else null)
            }
        }
    }
}
