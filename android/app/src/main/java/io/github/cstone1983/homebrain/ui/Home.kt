@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppIdeas
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.obj
import io.github.cstone1983.homebrain.s
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun openEntry(vm: AppViewModel, e: JSONObject) = vm.open(Screen.Item("entries", e.s("id")))

/** Today: what needs Chris, what's overdue or due soon, what's coming up, and the review count. */
@Composable
fun TodayScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { if (vm.tasks.data == null) vm.refreshTasks() }
    LoadedList(vm, vm.home, onRefresh = { vm.refreshHome(); vm.refreshTasks() }) { data ->
        val counts = data.obj("counts")
        val due = data.obj("due")
        val overdue = due.list("overdue")
        val soon = due.list("due_soon")
        val events = due.list("upcoming_events")
        val needs = data.list("needs_chris")
        val unreviewed = data.list("unreviewed")
        val days = due.optInt("days", 14)

        if (data.list("errors").isNotEmpty()) item { Banner("Part of this screen didn't load. Pull down to try again.") }
        item { TodayHero(vm, overdue.size, soon.count { Dates.parse(it.s("due_on"))?.let { d -> !d.isAfter(LocalDate.now()) } == true }, needs.size) }
        if (vm.placeAlerts.isNotEmpty()) item { PlaceCards(vm) }

        if (needs.isNotEmpty()) {
            item { SectionHeader("Needs you", counts.optInt("needs_chris", needs.size)) }
            items(needs, key = { "n" + it.s("id") }) { e ->
                EntryRow(e, onOpen = { openEntry(vm, e) }, extra = e.s("review_question"))
            }
        }
        if (overdue.isNotEmpty()) {
            item { SectionHeader("Overdue", overdue.size) }
            items(overdue, key = { "o" + it.s("id") }) { e -> EntryRow(e, onOpen = { openEntry(vm, e) }, onDone = { vm.markDone(e.s("id")) }) }
        }
        item { SectionHeader("Due in the next $days days", soon.size) }
        if (soon.isEmpty()) item { Note("Nothing due.") }
        items(soon, key = { "s" + it.s("id") }) { e -> EntryRow(e, onOpen = { openEntry(vm, e) }, onDone = { vm.markDone(e.s("id")) }) }

        if (events.isNotEmpty()) {
            item { SectionHeader("Coming up", events.size) }
            items(events, key = { "e" + it.s("id") }) { e -> EntryRow(e, onOpen = { openEntry(vm, e) }) }
        }

        val unrev = counts.optInt("unreviewed", unreviewed.size)
        item { SectionHeader("Unreviewed", unrev) }
        if (unrev == 0) item { Note("Everything has been sorted.") }
        else {
            item { Note("New captures wait here until the nightly review files them.") }
            items(unreviewed.take(5), key = { "u" + it.s("id") }) { e -> EntryRow(e, onOpen = { openEntry(vm, e) }) }
            if (unrev > 5) item {
                TextButton(onClick = {
                    vm.open(Screen.Filtered("Unreviewed", mapOf("review_status" to "unreviewed", "order" to "updated")))
                }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("See all $unrev") }
            }
        }
    }
}

/** The big coloured card on top: what's left today, and how much of today is done. */
@Composable
private fun TodayHero(vm: AppViewModel, overdue: Int, dueToday: Int, needs: Int) {
    val c = hb
    val today = LocalDate.now().toString()
    val doneToday = vm.tasks.data?.list("done")?.count { it.s("done_at").take(10) == today && !AppIdeas.isUndated(it) } ?: 0
    val left = overdue + dueToday
    val total = left + doneToday
    val hour = java.time.LocalTime.now().hour
    val hello = when {
        hour < 12 -> "Good morning"
        hour < 17 -> "Good afternoon"
        else -> "Good evening"
    }
    Column {
    Text(hello, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 4.dp))
    Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 18.dp))
    Surface(
        onClick = { vm.selectTab(io.github.cstone1983.homebrain.Tab.TASKS) },
        color = c.heroBg, shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$left", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.ExtraBold, color = c.heroInk)
                Text(if (left == 1) " task left today" else " tasks left today", style = MaterialTheme.typography.titleMedium,
                    color = c.heroInk, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
            }
            val parts = listOfNotNull(
                if (overdue > 0) "$overdue overdue" else null,
                if (needs > 0) "$needs need you" else null,
                if (doneToday > 0) "$doneToday done" else null,
            )
            Text(parts.ifEmpty { listOf(if (left == 0) "All clear for today" else "Tap to see them") }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, color = c.heroSub)
            if (total > 0) LinearProgressIndicator(
                progress = { doneToday.toFloat() / total },
                color = c.heroBar, trackColor = c.heroTrack, drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(8.dp),
            )
        }
    }
}
}

/** "When you arrive at Home": the place reminders waiting on this phone, a card for each place. */
@Composable
private fun PlaceCards(vm: AppViewModel) {
    val byPlace = vm.placeAlerts.groupBy { (if (it.whenType == "leave") "When you leave " else "When you get to ") + it.placeName }
    Column {
    for ((title, list) in byPlace.entries.take(3)) {
        Surface(
            color = hb.place.soft, shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.LocationOn, contentDescription = null, tint = hb.place.ink, modifier = Modifier.size(18.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall, color = hb.place.ink, modifier = Modifier.padding(start = 6.dp))
                }
                for (a in list.take(4)) Text("• " + a.title, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().clickable { vm.open(Screen.Item("entries", a.entryId)) }.padding(top = 6.dp))
                if (list.size > 4) Text("and ${list.size - 4} more", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
}

/** The date an entry sits at on the timeline. */
fun timelineDate(e: JSONObject): String =
    e.s("date").ifEmpty { e.s("date_from") }.ifEmpty { e.s("next_due") }.ifEmpty { e.s("done_at") }.ifEmpty { e.s("created_at") }.take(10)

private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

/** Timeline: everything, newest date first, grouped by month. */
@Composable
fun TimelineScreen(vm: AppViewModel) {
    EntryList(vm, vm.timeline, onRefresh = { vm.refreshTimeline() })
}

@Composable
fun EntryList(vm: AppViewModel, loaded: io.github.cstone1983.homebrain.Loaded, onRefresh: () -> Unit, emptyText: String = "Nothing here yet.") {
    LoadedList(vm, loaded, onRefresh = onRefresh) { data ->
        val rows = data.list("items").sortedByDescending { timelineDate(it) }
        if (rows.isEmpty()) item { Note(emptyText) }
        var month = ""
        for (e in rows) {
            val d = Dates.parse(timelineDate(e))
            val m = d?.format(monthFormat) ?: "No date"
            if (m != month) {
                month = m
                val label = if (d != null && d.isAfter(LocalDate.now())) "$m (upcoming)" else m
                item(key = "m$m") { SectionHeader(label) }
            }
            item(key = e.s("id")) { EntryRow(e, onOpen = { openEntry(vm, e) }, onDone = { vm.markDone(e.s("id")) }) }
        }
    }
}

/** A pushed list of entries for an area, property or review state. */
@Composable
fun FilteredScreen(vm: AppViewModel, screen: Screen.Filtered) {
    var loaded by remember(screen) { mutableStateOf(io.github.cstone1983.homebrain.Loaded(loading = true)) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(screen, reload) {
        loaded = loaded.copy(loading = true)
        loaded = vm.fetch("/entries", mapOf("limit" to "300", "order" to "date_desc") + screen.query)
    }
    EntryList(vm, loaded, onRefresh = { reload++ })
}

@Composable
fun SpacesList(vm: AppViewModel, loaded: io.github.cstone1983.homebrain.Loaded = vm.spaces) {
    LoadedList(vm, loaded, onRefresh = { vm.refreshSpaces() }) { data ->
        val (ideaAreas, areas) = data.list("areas").partition { it.s("area") == AppIdeas.AREA }
        val properties = data.list("properties")
        val people = data.list("people")
        val assets = data.list("assets")
        item { AppIdeasCard(ideaAreas.sumOf { it.optInt("open") }) { vm.open(Screen.AppIdeas) } }
        item { SectionHeader("Areas") }
        if (areas.isEmpty()) item { Note("No entries yet.") }
        items(areas, key = { "a" + it.s("area") }) { a ->
            ListItem(
                modifier = Modifier.clickable { vm.open(Screen.Filtered(nice(a.s("area")), mapOf("area" to a.s("area")))) },
                headlineContent = { Text(nice(a.s("area"))) },
                supportingContent = { Text("${a.optInt("open")} open · ${a.optInt("entries")} in all") },
            )
        }
        if (properties.isNotEmpty()) {
            item { SectionHeader("Places") }
            items(properties, key = { "p" + it.s("property") }) { p ->
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.Filtered(p.s("property"), mapOf("property" to p.s("property")))) },
                    headlineContent = { Text(p.s("property")) },
                    supportingContent = { Text("${p.optInt("entries")} entries") },
                )
            }
        }
        item { SectionHeader("People", people.size) }
        items(people, key = { "h" + it.s("id") }) { p ->
            ListItem(
                modifier = Modifier.clickable { vm.open(Screen.Item("people", p.s("id"))) },
                headlineContent = { Text(p.s("name")) },
                supportingContent = { if (p.s("relationship").isNotEmpty()) Text(p.s("relationship")) },
            )
        }
        item { SectionHeader("Appliances and things", assets.size) }
        item {
            TextButton(onClick = { vm.open(Screen.AssetEdit("")) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text("Add an appliance: model, serial, receipt and warranty")
            }
        }
        items(assets, key = { "t" + it.s("id") }) { a ->
            val w = warrantyStatus(a)
            ListItem(
                modifier = Modifier.clickable { vm.open(Screen.Item("assets", a.s("id"))) },
                headlineContent = { Text(a.s("name")) },
                supportingContent = {
                    val line = listOf(listOf(a.s("brand"), a.s("model")).filter { it.isNotEmpty() }.joinToString(" "), a.s("location"))
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                    if (line.isNotEmpty()) Text(line)
                },
                trailingContent = if (w != null && !w.first.startsWith("Under")) { { Pill(w.first.removePrefix("Warranty ").replaceFirstChar { it.uppercase() }, w.second) } } else null,
            )
        }
    }
}
