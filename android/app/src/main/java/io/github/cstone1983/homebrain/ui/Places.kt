@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Address
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Location
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.s
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

fun radiusText(m: Int): String = if (m < 1000) "$m m" else String.format(Locale.US, "%.1f km", m / 1000.0)

/** Settings > Places: the saved places that arrive and leave reminders use. */
@Composable
fun PlacesScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.refreshPlaces() }
    LoadedList(vm, vm.places, onRefresh = { vm.refreshPlaces() }) { data ->
        item { LocationAccess(vm) }
        item {
            Button(onClick = { vm.open(Screen.PlaceEdit("")) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Add a place", modifier = Modifier.padding(start = 6.dp))
            }
        }
        val rows = data.list("items")
        if (rows.isEmpty()) item {
            Note("Save places like Home or Work, then open any item and add a reminder for when you arrive or leave.")
        }
        items(rows.size, key = { "p" + rows[it].s("id") }) { i ->
            val p = rows[i]
            Surface(
                onClick = { vm.open(Screen.PlaceEdit(p.s("id"))) },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                    Surface(color = hb.place.soft, shape = MaterialTheme.shapes.small, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Place, contentDescription = null, tint = hb.place.ink, modifier = Modifier.padding(8.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(p.s("name"), style = MaterialTheme.typography.titleSmall)
                        Text(listOf(p.s("address"), "within " + radiusText(p.optInt("radius_m", 150))).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** Adding or changing a place: name, an address or the phone's spot, and how close counts. */
@Composable
fun PlaceEditScreen(vm: AppViewModel, screen: Screen.PlaceEdit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val existing = remember(screen.id) { vm.places.data?.list("items")?.firstOrNull { it.s("id") == screen.id } }
    var name by rememberSaveable { mutableStateOf(existing?.s("name") ?: "") }
    var address by rememberSaveable { mutableStateOf(existing?.s("address") ?: "") }
    var lat by rememberSaveable { mutableStateOf(existing?.optDouble("latitude")?.takeIf { !it.isNaN() }) }
    var lon by rememberSaveable { mutableStateOf(existing?.optDouble("longitude")?.takeIf { !it.isNaN() }) }
    var radius by rememberSaveable { mutableFloatStateOf((existing?.optInt("radius_m", 150) ?: 150).toFloat()) }
    var busy by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var choices by remember { mutableStateOf<List<Address>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun useHere() {
        busy = "Finding where you are..."
        note = ""
        scope.launch {
            val spot = Location.here(ctx)
            if (spot == null) {
                note = "The phone couldn't tell where it is. Check that location is on, then try again."
            } else {
                lat = spot.first
                lon = spot.second
                val a = Location.addressAt(ctx, spot.first, spot.second)
                if (a.isNotEmpty()) address = a
                note = "Using where you are now."
            }
            busy = ""
        }
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true) useHere()
        else note = "Home Brain needs location to use where you are. You can still find the place by address."
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 48.dp)) {
        RadiusPreview(lat, lon, radius.roundToInt(), Modifier.fillMaxWidth().height(190.dp).padding(horizontal = 14.dp, vertical = 8.dp))

        OutlinedTextField(name, { name = it.take(200) }, label = { Text("Name, like Home or Work") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))

        SectionHeader("Where")
        val find = {
            busy = "Looking it up..."
            note = ""
            scope.launch {
                val found = Location.lookUp(ctx, address)
                when {
                    found.isEmpty() -> note = "No match for that address. Try adding the town, or use where you are now."
                    found.size == 1 -> {
                        lat = found[0].latitude
                        lon = found[0].longitude
                        address = Location.line(found[0]).ifEmpty { address }
                        note = "Found it."
                    }
                    else -> choices = found
                }
                busy = ""
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(address, { address = it.take(500) }, label = { Text("Find by address") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find() }),
                modifier = Modifier.weight(1f))
            FilledTonalIconButton(onClick = { find() }, enabled = address.isNotBlank() && busy.isEmpty(), modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.Filled.Search, contentDescription = "Find address")
            }
        }
        OutlinedButton(onClick = {
            if (Location.hasFine(ctx)) useHere()
            else askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }, enabled = busy.isEmpty(), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Use where I am now", modifier = Modifier.padding(start = 6.dp))
        }
        if (busy.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(busy, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
        }
        if (note.isNotEmpty()) Note(note)

        SectionHeader("How close counts")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Within", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(radiusText(radius.roundToInt()), style = MaterialTheme.typography.titleMedium, color = hb.accentInk)
        }
        Slider(
            value = radius, onValueChange = { radius = (it / 50f).roundToInt() * 50f }, valueRange = 100f..2000f, steps = 37,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Note("Smaller is more exact. Phones can be off by 50 to 100 m, so 150 m or more works best.")

        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Button(
                enabled = name.isNotBlank() && lat != null && lon != null,
                onClick = {
                    vm.savePlace(screen.id, name, address, lat ?: 0.0, lon ?: 0.0, radius.roundToInt()) { vm.back() }
                },
                modifier = Modifier.padding(4.dp),
            ) { Text("Save place") }
            if (lat != null && lon != null) OutlinedButton(onClick = {
                val label = Uri.encode(name.ifBlank { "Place" })
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($label)")))
                } catch (e: ActivityNotFoundException) {
                    vm.say("No maps app to show it")
                }
            }, modifier = Modifier.padding(4.dp)) { Text("Show on map") }
        }
        if (lat == null) Note("Find the address or use where you are now before saving.")
        if (screen.id.isNotEmpty()) TextButton(onClick = { confirmDelete = true }, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text("Remove this place", color = MaterialTheme.colorScheme.error)
        }
    }

    if (choices.isNotEmpty()) AlertDialog(
        onDismissRequest = { choices = emptyList() },
        title = { Text("Which one?") },
        text = {
            Column {
                for (a in choices) Text(Location.line(a), modifier = Modifier.fillMaxWidth().clickable {
                    lat = a.latitude
                    lon = a.longitude
                    address = Location.line(a).ifEmpty { address }
                    choices = emptyList()
                    note = "Found it."
                }.padding(vertical = 10.dp))
            }
        },
        confirmButton = { TextButton(onClick = { choices = emptyList() }) { Text("Cancel") } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Remove ${name.ifBlank { "this place" }}?") },
        text = { Text("Reminders set for arriving or leaving here stop. You can undo this right after.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                vm.deletePlace(screen.id) { vm.back() }
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** A drawn stand-in for a map: the spot, with the circle that counts as being there. */
@Composable
private fun RadiusPreview(lat: Double?, lon: Double?, radius: Int, modifier: Modifier) {
    val c = hb
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier, contentAlignment = Alignment.BottomStart) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(c.mapBg, cornerRadius = CornerRadius(24.dp.toPx()))
            // a few streets, a park and some water, just for the feel of a map
            drawRoundRect(c.park, Offset(size.width * 0.06f, size.height * 0.12f), Size(size.width * 0.22f, size.height * 0.3f), CornerRadius(16f))
            drawRoundRect(c.water, Offset(size.width * 0.74f, size.height * 0.58f), Size(size.width * 0.22f, size.height * 0.32f), CornerRadius(30f))
            for (f in listOf(0.33f, 0.7f)) drawLine(c.road, Offset(0f, size.height * f), Offset(size.width, size.height * f), strokeWidth = 10f)
            for (f in listOf(0.38f, 0.66f)) drawLine(c.road, Offset(size.width * f, 0f), Offset(size.width * f, size.height), strokeWidth = 10f)
            if (lat != null && lon != null) {
                val center = Offset(size.width / 2, size.height / 2)
                // 2 km fills most of the height; 100 m is still a visible ring
                val r = (size.height * 0.46f) * (radius / 2000f).coerceIn(0.12f, 1f)
                drawCircle(c.accent.copy(alpha = 0.18f), r, center)
                drawCircle(c.accent, r, center, style = Stroke(width = 3.dp.toPx()))
                drawCircle(c.accent, 9.dp.toPx(), center)
                drawCircle(c.heroInk, 4.dp.toPx(), center)
            }
        }
        Text(
            if (lat != null && lon != null) String.format(Locale.US, "%.5f, %.5f · %s", lat, lon, radiusText(radius)) else "No spot yet",
            style = MaterialTheme.typography.labelSmall, color = ink, modifier = Modifier.padding(12.dp),
        )
    }
}

/** Whether the phone lets Home Brain watch places, with buttons to fix what's off. */
@Composable
fun LocationAccess(vm: AppViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        vm.readPlaceAlerts()
        onPauseOrDispose { }
    }
    val fine = remember(tick) { Location.hasFine(ctx) }
    val always = remember(tick) { Location.hasBackground(ctx) }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        tick++
        if (ok) vm.rewatchPlaces() else openAppSettings(ctx)
    }
    val askFine = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        tick++
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.rewatchPlaces()
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        when {
            !fine -> {
                Text("Place reminders need location.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    askFine.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }, modifier = Modifier.padding(top = 4.dp)) { Text("Allow location") }
            }
            !always -> {
                Text("To remind you when you arrive or leave with the app closed, choose \"Allow all the time\" for location.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= 29) askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else vm.rewatchPlaces()
                }, modifier = Modifier.padding(top = 4.dp)) { Text("Allow all the time") }
            }
            else -> Text(when (vm.watchingPlaces) {
                0 -> "Location is allowed all the time. No reminders use a place yet."
                1 -> "Watching 1 place for reminders."
                else -> "Watching ${vm.watchingPlaces} places for reminders."
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Settings > Battery: ask Android to leave Home Brain out of battery optimization so it never sleeps. */
@Composable
fun BatterySettings() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val awake = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    SectionHeader("Battery")
    Surface(
        color = if (awake) hb.ok.soft else hb.warn.soft, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(if (awake) "Home Brain stays awake" else "Keep Home Brain awake", style = MaterialTheme.typography.titleSmall,
                color = if (awake) hb.ok.ink else hb.warn.ink)
            Text(
                if (awake) "Android leaves it out of battery saving, so alarms and place reminders aren't held back."
                else "Android may put the app to sleep and delay alarms and place reminders. Allow it to ignore battery optimization.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.padding(top = 8.dp)) {
                if (!awake) Button(onClick = {
                    launchSettings(ctx, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
                }, modifier = Modifier.padding(end = 8.dp)) { Text("Allow") }
                OutlinedButton(onClick = { launchSettings(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) {
                    Text("Open battery settings")
                }
            }
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) Text(
                "On Samsung phones, also add Home Brain to \"Never sleeping apps\": Settings, Battery, Background usage limits.",
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

private fun openAppSettings(ctx: Context) =
    launchSettings(ctx, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
