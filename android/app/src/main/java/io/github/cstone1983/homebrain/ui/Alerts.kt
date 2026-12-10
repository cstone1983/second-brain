@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.cstone1983.homebrain.AlertRules
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.GeofenceManager
import io.github.cstone1983.homebrain.PhoneAlert
import io.github.cstone1983.homebrain.PlaceAlert
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.objects
import io.github.cstone1983.homebrain.s
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** The "Alerts" part of an entry: what it will do, and a button to change it. */
@Composable
fun AlertsSection(vm: AppViewModel, item: JSONObject, onSaved: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val rules = if (item.isNull("alerts") || !item.has("alerts")) null else item.optJSONArray("alerts").objects()
    LaunchedEffect(Unit) { if (vm.places.data == null) vm.refreshPlaces() }
    val places = placeChoices(vm)
    val names = places.toMap()
    val dated = AlertRules.hasDate(item)
    SectionHeader("Alerts")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        when {
            rules == null && !dated -> Text("No date on this item. Add an alert for tomorrow, in 2 days or a day you pick, or for arriving at or leaving a place.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            rules == null -> Text("Default: " + AlertRules.defaultText(item), style = MaterialTheme.typography.bodyLarge)
            rules.isEmpty() -> Text("Off", style = MaterialTheme.typography.bodyLarge)
            else -> rules.forEach { r ->
                val t = if (AlertRules.isPlace(r)) hb.place else if (r.s("kind") == PhoneAlert.KIND_ALARM) hb.event else hb.task
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                    Box(Modifier.size(10.dp).background(t.ink, CircleShape))
                    Text(AlertRules.describe(r, names), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
        if (!dated && rules != null && rules.any { !AlertRules.isPlace(it) && !AlertRules.isSetDay(it) })
            Text("Alerts counted in days before need a date on the item. Change them to a set day instead.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { editing = true }, modifier = Modifier.padding(top = 4.dp)) { Text("Change alerts") }
    }
    if (editing) AlertsDialog(vm, rules, places, dated, onClose = { editing = false }) { value ->
        editing = false
        vm.act("Alerts saved", { onSaved() }) {
            vm.api.patch("/entries/${item.s("id")}", JSONObject().put("alerts", value))
        }
    }
}

/** Saved places to pick from: the server's list when it has loaded, else the phone's copy. */
@Composable
private fun placeChoices(vm: AppViewModel): List<Pair<String, String>> {
    val fromServer = vm.places.data?.list("items")?.map { it.s("id") to it.s("name") }
    return fromServer ?: remember { GeofenceManager(vm.getApplication()).places.map { it.id to it.name } }
}

private const val AT_TIME = "time"

private class RuleRow(kind: String, days: String, time: String, whenType: String = AT_TIME, place: String = "", on: String = "") {
    var kind by mutableStateOf(kind)
    /** A set day (YYYY-MM-DD) in place of days before; used when the item has no date. */
    var on by mutableStateOf(on)
    var days by mutableStateOf(days)
    var time by mutableStateOf(time)
    /** time, arrive or leave */
    var whenType by mutableStateOf(whenType)
    var place by mutableStateOf(place)
}

/** Default, off, or a list of notifications and alarms, each some days before at a time. */
@Composable
private fun AlertsDialog(
    vm: AppViewModel, current: List<JSONObject>?, places: List<Pair<String, String>>, dated: Boolean,
    onClose: () -> Unit, onSave: (Any) -> Unit,
) {
    var mode by remember { mutableStateOf(when { current == null -> "default"; current.isEmpty() -> "off"; else -> "custom" }) }
    val rows = remember {
        mutableStateListOf<RuleRow>().apply {
            for (r in current ?: emptyList()) {
                val t = r.s("time")
                add(RuleRow(if (r.s("kind") == PhoneAlert.KIND_ALARM) PhoneAlert.KIND_ALARM else PhoneAlert.KIND_NOTIFY,
                    r.optInt("days_before", 0).toString(), if (t.isEmpty()) "" else Dates.clock(t),
                    if (AlertRules.isPlace(r)) r.s("when") else AT_TIME, r.s("place"), r.s("on")))
            }
            if (isEmpty()) {
                add(RuleRow(PhoneAlert.KIND_NOTIFY, "0", "", on = if (dated) "" else tomorrow()))
            }
        }
    }
    var error by remember { mutableStateOf("") }
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Alerts") },
        text = {
            LazyColumn {
                item {
                    for ((value, label) in listOf(
                        "default" to (if (dated) "Default (a notification on the day)" else "Default (none without a date)"),
                        "off" to "No alerts", "custom" to "Choose my own",
                    )) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { mode = value }) {
                            RadioButton(selected = mode == value, onClick = { mode = value })
                            Text(label)
                        }
                    }
                }
                if (mode == "custom") {
                    items(rows.size) { i ->
                        val r = rows[i]
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(selected = r.kind == PhoneAlert.KIND_NOTIFY, onClick = { r.kind = PhoneAlert.KIND_NOTIFY },
                                    label = { Text("Notification") }, modifier = Modifier.padding(end = 8.dp))
                                FilterChip(selected = r.kind == PhoneAlert.KIND_ALARM, onClick = { r.kind = PhoneAlert.KIND_ALARM },
                                    label = { Text("Alarm") })
                                Spacer(Modifier.weight(1f))
                                if (rows.size > 1) TextButton(onClick = { rows.removeAt(i) }) { Text("Remove") }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                for ((value, label) in listOf(AT_TIME to "At a time", PlaceAlert.ARRIVE to "Arrive", PlaceAlert.LEAVE to "Leave")) {
                                    FilterChip(selected = r.whenType == value, onClick = {
                                        r.whenType = value
                                        if (value != AT_TIME && r.place.isEmpty()) r.place = places.firstOrNull()?.first ?: ""
                                    }, label = { Text(label) }, modifier = Modifier.padding(end = 6.dp))
                                }
                            }
                            if (r.whenType == AT_TIME && (!dated || r.on.isNotEmpty())) {
                                DayChoice(r)
                                TimeChoice(r)
                            } else if (r.whenType == AT_TIME) Row {
                                OutlinedTextField(r.days, { r.days = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Days before") },
                                    singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f).padding(end = 8.dp))
                                OutlinedTextField(r.time, { r.time = it.take(10) }, label = { Text("Time") }, placeholder = { Text("usual") },
                                    singleLine = true, modifier = Modifier.weight(1f))
                            } else if (places.isEmpty()) {
                                Note("No saved places yet. Add Home or Work in Settings, Places.", Modifier)
                            } else Row(Modifier.horizontalScroll(rememberScrollState())) {
                                for ((id, name) in places) FilterChip(selected = r.place == id, onClick = { r.place = id },
                                    label = { Text(name) }, modifier = Modifier.padding(end = 6.dp),
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = hb.place.soft, selectedLabelColor = hb.place.ink))
                            }
                        }
                    }
                    item {
                        Row {
                            TextButton(onClick = {
                                if (rows.size < 10) rows.add(RuleRow(PhoneAlert.KIND_ALARM, "0", "", on = if (dated) "" else tomorrow()))
                            }) { Text("Add a time") }
                            if (places.isNotEmpty()) TextButton(onClick = {
                                if (rows.size < 10) rows.add(RuleRow(PhoneAlert.KIND_NOTIFY, "0", "", PlaceAlert.ARRIVE, places.first().first))
                            }) { Text("Add a place") }
                        }
                        Note((if (dated) "0 days before is the day itself. Leave the time empty for the usual morning time. "
                              else "With no time picked, it goes off at the usual morning time. ") +
                            "A place reminder goes off the next time you arrive or leave, from the item's date on (any time if it has none).", Modifier)
                        if (rows.any { it.kind == PhoneAlert.KIND_ALARM } && !vm.alerts.canBeExact)
                            Note("Alarms ring on the minute only once \"Alarms & reminders\" is allowed for Home Brain (Settings, Alerts).", Modifier)
                    }
                }
                if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (mode) {
                    "default" -> onSave(JSONObject.NULL)
                    "off" -> onSave(JSONArray())
                    else -> {
                        val out = JSONArray()
                        for (r in rows) {
                            if (r.whenType != AT_TIME) {
                                if (r.place.isEmpty()) {
                                    error = "Pick a place for each arrive or leave reminder"
                                    return@TextButton
                                }
                                out.put(JSONObject().put("kind", r.kind).put("when", r.whenType).put("place", r.place))
                                continue
                            }
                            val t = if (r.time.isBlank()) null else Dates.parseTime(r.time)
                            if (r.time.isNotBlank() && t == null) {
                                error = "\"${r.time}\" isn't a time. Try 7:30 AM or 17:15."
                                return@TextButton
                            }
                            if (r.on.isNotEmpty()) {
                                out.put(JSONObject().put("kind", r.kind).put("on", r.on).put("time", t ?: JSONObject.NULL))
                                continue
                            }
                            if (!dated) {
                                error = "Pick a day for each timed alert"
                                return@TextButton
                            }
                            val days = r.days.toIntOrNull()
                            if (days == null || days > 3650) {
                                error = "Days before must be a number from 0 to 3650"
                                return@TextButton
                            }
                            out.put(JSONObject().put("kind", r.kind).put("days_before", days).put("time", t ?: JSONObject.NULL))
                        }
                        onSave(out)
                    }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

private fun tomorrow(): String = LocalDate.now().plusDays(1).toString()

/** Which day a set-day alert goes off: tomorrow, in 2 days, or a day picked on the calendar. */
@Composable
private fun DayChoice(r: RuleRow) {
    var picking by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val t1 = today.plusDays(1).toString()
    val t2 = today.plusDays(2).toString()
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp)) {
        FilterChip(selected = r.on == t1, onClick = { r.on = t1 }, label = { Text("Tomorrow") }, modifier = Modifier.padding(end = 6.dp))
        FilterChip(selected = r.on == t2, onClick = { r.on = t2 }, label = { Text("In 2 days") }, modifier = Modifier.padding(end = 6.dp))
        val picked = r.on.isNotEmpty() && r.on != t1 && r.on != t2
        FilterChip(selected = picked, onClick = { picking = true }, label = { Text(if (picked) Dates.show(r.on) else "Pick a day") })
    }
    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (Dates.parse(r.on) ?: today.plusDays(1)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { r.on = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = false
                }) { Text("Set day") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** The time of day for a set-day alert: the usual morning time, or one picked on a clock. */
@Composable
private fun TimeChoice(r: RuleRow) {
    var picking by remember { mutableStateOf(false) }
    val hhmm = if (r.time.isBlank()) null else Dates.parseTime(r.time)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp)) {
        FilterChip(selected = hhmm == null, onClick = { r.time = "" }, label = { Text("Usual time") }, modifier = Modifier.padding(end = 6.dp))
        FilterChip(selected = hhmm != null, onClick = { picking = true },
            label = { Text(if (hhmm != null) Dates.clock(hhmm) else "Pick a time") })
    }
    if (picking) {
        val parts = (hhmm ?: "18:00").split(":")
        val state = rememberTimePickerState(initialHour = parts[0].toIntOrNull() ?: 18, initialMinute = parts.getOrNull(1)?.toIntOrNull() ?: 0)
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Time of day") },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    r.time = Dates.clock("%02d:%02d".format(Locale.US, state.hour, state.minute))
                    picking = false
                }) { Text("Set time") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        )
    }
}

/** Settings: whether the phone lets Home Brain notify and ring, with buttons to fix what's off. */
@Composable
fun AlertSettings(vm: AppViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val notifications = remember(tick) { canNotify(ctx) }
    val exact = remember(tick) { vm.alerts.canBeExact }
    val fullScreen = remember(tick) {
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }

    SectionHeader("Alerts")
    Note(when (vm.alertCount) {
        0 -> "No alerts set on this phone for the next 45 days."
        1 -> "1 alert set on this phone for the next 45 days."
        else -> "${vm.alertCount} alerts set on this phone for the next 45 days."
    })
    if (!notifications) {
        Note("Notifications are off for Home Brain, so alerts can't show.")
        OutlinedButton(onClick = { openAppNotificationSettings(ctx) }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Turn on notifications") }
    }
    if (!exact) {
        Note("Alerts may be a few minutes late until \"Alarms & reminders\" is allowed.")
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 31) launchSettings(ctx, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName)))
        }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Allow alarms on time") }
    }
    if (!fullScreen) {
        Note("Alarms ring, but can't fill the lock screen until full-screen alerts are allowed.")
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 34) launchSettings(ctx, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName)))
        }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Allow full-screen alarms") }
    }
    Row(Modifier.padding(horizontal = 12.dp)) {
        OutlinedButton(onClick = { vm.syncAlerts(report = true) }, modifier = Modifier.padding(4.dp)) { Text("Update now") }
        OutlinedButton(onClick = { vm.testAlert(PhoneAlert.KIND_ALARM) }, modifier = Modifier.padding(4.dp)) { Text("Test alarm") }
        OutlinedButton(onClick = { vm.testAlert(PhoneAlert.KIND_NOTIFY) }, modifier = Modifier.padding(4.dp)) { Text("Test notification") }
    }
    Note("Each item's own page sets its alerts. Alarm volume and Do Not Disturb follow the phone's alarm settings.")
}

private fun canNotify(ctx: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 33 &&
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return false
    return ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
}

private fun openAppNotificationSettings(ctx: Context) =
    launchSettings(ctx, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))

internal fun launchSettings(ctx: Context, i: Intent) {
    try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        try {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e2: ActivityNotFoundException) {
            // nothing more to try
        }
    }
}
