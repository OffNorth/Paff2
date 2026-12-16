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
        setContent { TrackForgeTheme { App(vm) } }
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
                        label = { Text(if (t == Tab.LIBRARY) "Mes circuits" else t.label, maxLines = 1) },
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
        }
    }
}
