package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    LoadedList(vm, vm.home, onRefresh = { vm.refreshHome() }) { data ->
        val counts = data.obj("counts")
        val due = data.obj("due")
        val overdue = due.list("overdue")
        val soon = due.list("due_soon")
        val events = due.list("upcoming_events")
        val needs = data.list("needs_chris")
        val unreviewed = data.list("unreviewed")
        val days = due.optInt("days", 14)

        if (data.list("errors").isNotEmpty()) item { Banner("Part of this screen didn't load. Pull down to try again.") }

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
fun SpacesList(vm: AppViewModel) {
    LoadedList(vm, vm.spaces, onRefresh = { vm.refreshSpaces() }) { data ->
        val areas = data.list("areas")
        val properties = data.list("properties")
        val people = data.list("people")
        val assets = data.list("assets")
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
        item { SectionHeader("Things", assets.size) }
        items(assets, key = { "t" + it.s("id") }) { a ->
            ListItem(
                modifier = Modifier.clickable { vm.open(Screen.Item("assets", a.s("id"))) },
                headlineContent = { Text(a.s("name")) },
                supportingContent = {
                    val line = listOf(a.s("model"), a.s("location")).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (line.isNotEmpty()) Text(line)
                },
            )
        }
    }
}
