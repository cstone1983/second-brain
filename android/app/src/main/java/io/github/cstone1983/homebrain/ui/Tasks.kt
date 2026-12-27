@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppIdeas
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.objects
import io.github.cstone1983.homebrain.s
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private const val FILTER_ALL = "all"
private const val FILTER_TODAY = "today"
private const val FILTER_PLACES = "places"

private fun dueOf(e: JSONObject): LocalDate? = Dates.parse(e.s("due_on").ifEmpty { e.s("next_due") })

private fun placeNames(e: JSONObject): List<String> =
    e.optJSONArray("place_rules").objects().map { (if (it.s("when") == "leave") "Leaving " else "At ") + it.s("name") }

/** Tasks: what's open by due date, a tick to mark each done (with Undo), quick add, and what was done lately.
 *  Undated app ideas are left out: they have their own section in Browse. */
@Composable
fun TasksScreen(vm: AppViewModel) {
    var filter by rememberSaveable { mutableStateOf(FILTER_ALL) }
    var showAllDone by rememberSaveable { mutableStateOf(false) }
    // Ticked rows hide at once; the refresh after the server answers settles the list.
    val ticked = remember { mutableStateListOf<String>() }
    LaunchedEffect(Unit) { if (vm.tasks.data == null) vm.refreshTasks() }
    LaunchedEffect(vm.tasks.data) { ticked.clear() }
    val c = hb
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant

    LoadedList(vm, vm.tasks, onRefresh = { vm.refreshTasks() }) { data ->
        val today = LocalDate.now()
        val open = data.list("open").filter { it.s("id") !in ticked && !AppIdeas.isUndated(it) }
        val shown = when (filter) {
            FILTER_TODAY -> open.filter { d -> dueOf(d)?.let { !it.isAfter(today) } == true }
            FILTER_PLACES -> open.filter { placeNames(it).isNotEmpty() }
            else -> open
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp)) {
                for ((value, label) in listOf(FILTER_ALL to "All", FILTER_TODAY to "Today", FILTER_PLACES to "Places")) {
                    FilterChip(
                        selected = filter == value, onClick = { filter = value }, label = { Text(label, fontWeight = FontWeight.Bold) },
                        modifier = Modifier.padding(end = 8.dp), shape = RoundedPill,
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = hb.accent,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary),
                    )
                }
            }
        }
        item { QuickAdd(vm) }
        if (filter == FILTER_ALL) item {
            TextButton(onClick = { vm.open(Screen.Plans) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(18.dp).padding(end = 4.dp))
                Text("Add a maintenance plan: spring, fall and year-round checklists")
            }
        }

        val overdue = shown.filter { d -> dueOf(d)?.isBefore(today) == true }
        val dueToday = shown.filter { dueOf(it) == today }
        val week = shown.filter { d -> dueOf(d)?.let { it.isAfter(today) && !it.isAfter(today.plusDays(6)) } == true }
        val later = shown.filter { d -> dueOf(d)?.isAfter(today.plusDays(6)) == true }
        val noDate = shown.filter { dueOf(it) == null }
        val tick: (JSONObject) -> Unit = { e ->
            ticked.add(e.s("id"))
            vm.markDone(e.s("id"))
        }
        val open1: (JSONObject) -> Unit = { e -> vm.open(Screen.Item("entries", e.s("id"))) }

        if (shown.isEmpty()) item {
            Note(when (filter) {
                FILTER_TODAY -> "Nothing due today. Nice."
                FILTER_PLACES -> "No tasks have a place reminder yet. Open a task and add one under Alerts."
                else -> "No open tasks. Add one above."
            })
        }
        for ((title, rows, color) in listOf(
            Triple("Overdue", overdue, c.danger),
            Triple("Today", dueToday, c.accentInk),
            Triple("This week", week, c.task.ink),
            Triple("Later", later, c.event.ink),
            Triple("No date", noDate, subtle),
        )) {
            if (rows.isEmpty()) continue
            item(key = "h$title") { SectionHeader(title, rows.size, color) }
            items(rows.size, key = { "t" + rows[it].s("id") }) { i -> TaskRow(rows[i], onOpen = { open1(rows[i]) }, onTick = { tick(rows[i]) }) }
        }

        val done = data.list("done").filter { !AppIdeas.isUndated(it) }
        if (done.isNotEmpty() && filter == FILTER_ALL) {
            item(key = "hdone") { SectionHeader("Done lately", done.size, c.ok.ink) }
            val list = if (showAllDone) done else done.take(5)
            items(list.size, key = { "d" + list[it].s("id") }) { i ->
                val e = list[i]
                TaskRow(e, done = true, onOpen = { open1(e) }, onTick = {
                    vm.undone(e.s("occurrence_of").ifEmpty { e.s("id") })
                })
            }
            if (done.size > 5 && !showAllDone) item {
                TextButton(onClick = { showAllDone = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Show all ${done.size}") }
            }
        }
    }
}

private val RoundedPill = androidx.compose.foundation.shape.RoundedCornerShape(50)

/** One task: tick on the left, title, when it's due, and its place reminders. */
@Composable
fun TaskRow(e: JSONObject, onOpen: () -> Unit, onTick: () -> Unit, done: Boolean = false) {
    val tint = hb.forType(e.s("type"))
    val today = LocalDate.now()
    val due = dueOf(e)
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            TickButton(onTick, done = done, tint = if (done) hb.ok else tint)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(titleOf(e), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                val whenText = when {
                    done -> "Done" + if (e.s("done_at").isNotEmpty()) " " + Dates.show(e.s("done_at")) else ""
                    due != null -> Dates.due(due.toString())
                    else -> ""
                }
                val places = if (done) emptyList() else placeNames(e)
                if (whenText.isNotEmpty() || places.isNotEmpty() || e.s("type") != "task") Row(
                    verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp),
                ) {
                    if (whenText.isNotEmpty()) Text(whenText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                        color = if (!done && due != null && due.isBefore(today)) hb.danger else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp))
                    if (e.s("type") != "task" && !done) Pill(typeLabel(e.s("type")), tint, Modifier.padding(end = 6.dp))
                    places.take(2).forEach { Pill(it, hb.place, Modifier.padding(end = 6.dp)) }
                }
            }
        }
    }
}

/** Title, an optional due date (today, tomorrow or picked), and Add. */
@Composable
private fun QuickAdd(vm: AppViewModel) {
    var title by rememberSaveable { mutableStateOf("") }
    var due by rememberSaveable { mutableStateOf("") }
    var repeat by rememberSaveable { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val add = {
        vm.addTask(title, due, repeat) {
            title = ""
            due = ""
            repeat = ""
        }
    }
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    title, { title = it.take(500) }, placeholder = { Text("Add a task") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.weight(1f),
                )
                FilledIconButton(onClick = add, enabled = title.isNotBlank(), modifier = Modifier.padding(start = 8.dp).size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = hb.accent, contentColor = MaterialTheme.colorScheme.onPrimary)) {
                    Icon(Icons.Filled.Add, contentDescription = "Add task")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState())) {
                val t = today.toString()
                val tm = today.plusDays(1).toString()
                FilterChip(selected = due == t, onClick = { due = if (due == t) "" else t }, label = { Text("Today") },
                    modifier = Modifier.padding(end = 6.dp), shape = RoundedPill)
                FilterChip(selected = due == tm, onClick = { due = if (due == tm) "" else tm }, label = { Text("Tomorrow") },
                    modifier = Modifier.padding(end = 6.dp), shape = RoundedPill)
                val picked = due.isNotEmpty() && due != t && due != tm
                FilterChip(selected = picked, onClick = { picking = true }, shape = RoundedPill,
                    leadingIcon = { Icon(Icons.Filled.DateRange, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(if (picked) Dates.show(due) else "Pick a date") },
                    trailingIcon = if (picked) { { Icon(Icons.Filled.Close, contentDescription = "Clear date", modifier = Modifier.size(16.dp)) } } else null,
                    modifier = Modifier.padding(end = 6.dp))
                RepeatChip(repeat, { repeat = it })
            }
        }
    }
    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (Dates.parse(due) ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { due = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = false
                }) { Text("Set due date") }
            },
            dismissButton = {
                TextButton(onClick = {
                    due = ""
                    picking = false
                }) { Text("No date") }
            },
        ) { DatePicker(state) }
    }
}
