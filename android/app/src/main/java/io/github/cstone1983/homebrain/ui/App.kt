@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Prefs
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.Tab

@Composable
fun HomeBrainApp(vm: AppViewModel) {
    HomeBrainTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root(vm) }
    }
}

private fun homeTitle(layout: String) = when (layout) {
    Prefs.LAYOUT_TIMELINE -> "Timeline"
    Prefs.LAYOUT_SPACES -> "Spaces"
    else -> "Today"
}

@Composable
private fun Root(vm: AppViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    SetupOfferDialog(vm)
    var capturing by rememberSaveable { mutableStateOf(false) }

    val top = vm.stack.lastOrNull()
    val ready = vm.configured && vm.signedIn
    BackHandler(enabled = top != null) { vm.back() }
    BackHandler(enabled = top == null && ready && vm.tab != Tab.HOME) { vm.selectTab(Tab.HOME) }

    val title = when (top) {
        is Screen.Item -> ""
        is Screen.Filtered -> top.title
        is Screen.Photo -> top.title
        Screen.Settings -> "Settings"
        Screen.Setup -> "Find Home Brain"
        null -> when {
            !vm.configured -> "Set up Home Brain"
            !vm.signedIn -> ""
            vm.tab == Tab.BROWSE -> "Browse"
            vm.tab == Tab.SEARCH -> "Search"
            else -> homeTitle(vm.layout)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (top != null) IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (top == null && ready) {
                        if (vm.tab != Tab.SEARCH) IconButton(onClick = {
                            if (vm.tab == Tab.BROWSE) vm.refreshSpaces() else vm.refreshHome()
                        }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
                        IconButton(onClick = { vm.open(Screen.Settings) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                    }
                },
            )
        },
        bottomBar = {
            if (ready && top == null) NavigationBar {
                NavigationBarItem(selected = vm.tab == Tab.HOME, onClick = { vm.selectTab(Tab.HOME) },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) }, label = { Text(homeTitle(vm.layout)) })
                NavigationBarItem(selected = vm.tab == Tab.BROWSE, onClick = { vm.selectTab(Tab.BROWSE) },
                    icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) }, label = { Text("Browse") })
                NavigationBarItem(selected = vm.tab == Tab.SEARCH, onClick = { vm.selectTab(Tab.SEARCH) },
                    icon = { Icon(Icons.Filled.Search, contentDescription = null) }, label = { Text("Search") })
            }
        },
        floatingActionButton = {
            if (ready && (top == null || top is Screen.Filtered)) {
                FloatingActionButton(onClick = { capturing = true }) { Icon(Icons.Filled.Add, contentDescription = "Capture") }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                top is Screen.Settings -> SettingsScreen(vm)
                top is Screen.Setup -> SetupScreen(vm)
                !vm.configured -> SetupScreen(vm)
                !vm.signedIn -> SignInScreen(vm)
                top is Screen.Item -> ItemScreen(vm, top)
                top is Screen.Filtered -> FilteredScreen(vm, top)
                top is Screen.Photo -> PhotoScreen(vm, top)
                vm.tab == Tab.BROWSE -> SpacesList(vm)
                vm.tab == Tab.SEARCH -> SearchScreen(vm)
                vm.layout == Prefs.LAYOUT_TIMELINE -> TimelineScreen(vm)
                vm.layout == Prefs.LAYOUT_SPACES -> SpacesList(vm)
                else -> TodayScreen(vm)
            }
        }
    }

    val shared = vm.shared
    if (ready && (capturing || shared != null)) {
        CaptureDialog(vm, shared, onClose = {
            capturing = false
            vm.shared = null
        })
    }
}
