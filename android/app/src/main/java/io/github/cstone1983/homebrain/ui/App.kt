@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Prefs
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.Tab

@Composable
fun HomeBrainApp(vm: AppViewModel) {
    HomeBrainTheme(vm.look) {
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
    LaunchedEffect(Unit) {
        vm.messages.collect { m ->
            val r = snackbar.showSnackbar(m.text, actionLabel = m.action.ifEmpty { null },
                duration = if (m.action.isEmpty()) SnackbarDuration.Short else SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) m.onAction()
        }
    }
    SetupOfferDialog(vm)
    var capturing by rememberSaveable { mutableStateOf(false) }
    var addingIdea by rememberSaveable { mutableStateOf(false) }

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
        Screen.Places -> "Places"
        is Screen.PlaceEdit -> if (top.id.isEmpty()) "Add a place" else "Change place"
        Screen.Plans -> "Maintenance plans"
        Screen.AppIdeas -> "App ideas"
        is Screen.AssetEdit -> if (top.id.isEmpty()) "Add an appliance" else "Change appliance"
        null -> when {
            !vm.configured -> "Set up Home Brain"
            !vm.signedIn -> ""
            vm.tab == Tab.TASKS -> "Tasks"
            vm.tab == Tab.BROWSE -> "Browse"
            vm.tab == Tab.SEARCH -> "Search"
            else -> homeTitle(vm.layout)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text(title, fontWeight = FontWeight.ExtraBold) },
                navigationIcon = {
                    if (top != null) IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (top == null && ready) {
                        if (vm.tab != Tab.SEARCH) IconButton(onClick = {
                            when (vm.tab) {
                                Tab.BROWSE -> vm.refreshSpaces()
                                Tab.TASKS -> vm.refreshTasks()
                                else -> vm.refreshHome()
                            }
                        }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
                        IconButton(onClick = { vm.open(Screen.Settings) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                    }
                },
            )
        },
        bottomBar = {
            if (ready && top == null) NavigationBar(containerColor = hb.navBg, tonalElevation = 0.dp) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = hb.navActive, selectedTextColor = hb.navActive, indicatorColor = hb.navActiveBg,
                    unselectedIconColor = hb.navIdle, unselectedTextColor = hb.navIdle,
                )
                NavigationBarItem(selected = vm.tab == Tab.HOME, onClick = { vm.selectTab(Tab.HOME) }, colors = colors,
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) }, label = { Text(homeTitle(vm.layout)) })
                NavigationBarItem(selected = vm.tab == Tab.TASKS, onClick = { vm.selectTab(Tab.TASKS) }, colors = colors,
                    icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) }, label = { Text("Tasks") })
                NavigationBarItem(selected = vm.tab == Tab.BROWSE, onClick = { vm.selectTab(Tab.BROWSE) }, colors = colors,
                    icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) }, label = { Text("Browse") })
                NavigationBarItem(selected = vm.tab == Tab.SEARCH, onClick = { vm.selectTab(Tab.SEARCH) }, colors = colors,
                    icon = { Icon(Icons.Filled.Search, contentDescription = null) }, label = { Text("Search") })
            }
        },
        floatingActionButton = {
            if (ready && top is Screen.AppIdeas) {
                FloatingActionButton(onClick = { addingIdea = true }, containerColor = hb.accent, contentColor = MaterialTheme.colorScheme.onPrimary) { Icon(Icons.Filled.Add, contentDescription = "Add an app idea") }
            } else if (ready && (top == null || top is Screen.Filtered)) {
                FloatingActionButton(onClick = { capturing = true }, containerColor = hb.accent, contentColor = MaterialTheme.colorScheme.onPrimary) { Icon(Icons.Filled.Add, contentDescription = "Capture") }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                top is Screen.Settings -> SettingsScreen(vm)
                top is Screen.Setup -> SetupScreen(vm)
                top is Screen.Places -> PlacesScreen(vm)
                top is Screen.PlaceEdit -> PlaceEditScreen(vm, top)
                !vm.configured -> SetupScreen(vm)
                !vm.signedIn -> SignInScreen(vm)
                top is Screen.Item -> ItemScreen(vm, top)
                top is Screen.Filtered -> FilteredScreen(vm, top)
                top is Screen.Photo -> PhotoScreen(vm, top)
                top is Screen.Plans -> PlansScreen(vm)
                top is Screen.AppIdeas -> AppIdeasScreen(vm)
                top is Screen.AssetEdit -> AssetEditScreen(vm, top)
                vm.tab == Tab.TASKS -> TasksScreen(vm)
                vm.tab == Tab.BROWSE -> SpacesList(vm)
                vm.tab == Tab.SEARCH -> SearchScreen(vm)
                vm.layout == Prefs.LAYOUT_TIMELINE -> TimelineScreen(vm)
                vm.layout == Prefs.LAYOUT_SPACES -> SpacesList(vm)
                else -> TodayScreen(vm)
            }
        }
    }

    if (ready && addingIdea && top is Screen.AppIdeas) {
        AddIdeaDialog(appsIn(vm.ideas), onClose = { addingIdea = false }) { text, slug, onResult -> vm.addIdea(text, slug, onResult) }
    }

    val shared = vm.shared
    if (ready && (capturing || shared != null)) {
        CaptureDialog(vm, shared, onClose = {
            capturing = false
            vm.shared = null
        })
    }
}
