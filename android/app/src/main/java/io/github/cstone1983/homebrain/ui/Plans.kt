@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Loaded
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.s
import org.json.JSONObject

/** The usual choices for how often a task repeats. The server reads "N day|week|month|year(s)". */
private val REPEATS = listOf(
    "" to "Doesn't repeat",
    "1 month" to "Every month",
    "3 months" to "Every 3 months",
    "6 months" to "Every 6 months",
    "1 year" to "Every year",
)

private val UNITS = listOf("day", "week", "month", "year")

private val REPEAT_RE = Regex("""^\s*(\d+)\s*(day|week|month|year)s?\s*$""", RegexOption.IGNORE_CASE)

/** "3 months" -> "Every 3 months", "1 year" -> "Every year". */
fun repeatLabel(value: String): String {
    if (value.isBlank()) return "Doesn't repeat"
    REPEATS.firstOrNull { it.first == value.trim() }?.let { return it.second }
    val m = REPEAT_RE.find(value) ?: return "Every $value"
    val n = m.groupValues[1].toIntOrNull() ?: 1
    val unit = m.groupValues[2].lowercase()
    return if (n == 1) "Every $unit" else "Every $n ${unit}s"
}

private fun repeatValue(n: Int, unit: String) = if (n == 1) "1 $unit" else "$n ${unit}s"

/** A chip that shows how often a task repeats and opens the choices. */
@Composable
fun RepeatChip(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    FilterChip(
        selected = value.isNotBlank(), onClick = { open = true }, modifier = modifier,
        shape = RoundedCornerShape(50), label = { Text(if (value.isBlank()) "Repeat" else repeatLabel(value)) },
    )
    if (open) RepeatDialog(value, onDismiss = { open = false }) {
        open = false
        onChange(it)
    }
}

/** Doesn't repeat, every month, 3 months, 6 months, every year, or a custom count of days, weeks, months or years.
 *  The next one is due that long after it's ticked done. */
@Composable
fun RepeatDialog(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val preset = REPEATS.any { it.first == current.trim() }
    val parsed = REPEAT_RE.find(current)
    var custom by remember { mutableStateOf(!preset && parsed != null) }
    var choice by remember { mutableStateOf(if (preset) current.trim() else "") }
    var count by remember { mutableStateOf(parsed?.groupValues?.get(1) ?: "2") }
    var unit by remember { mutableStateOf(parsed?.groupValues?.get(2)?.lowercase() ?: "week") }
    val n = count.toIntOrNull()
    val customOk = n != null && n in 1..999
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Repeats") },
        text = {
            Column {
                Text("The next one is due that long after you tick it done.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                for ((value, label) in REPEATS) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
                        .selectable(selected = !custom && choice == value, onClick = { custom = false; choice = value })
                        .padding(vertical = 2.dp)) {
                        RadioButton(selected = !custom && choice == value, onClick = { custom = false; choice = value })
                        Text(label)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
                    .selectable(selected = custom, onClick = { custom = true }).padding(vertical = 2.dp)) {
                    RadioButton(selected = custom, onClick = { custom = true })
                    Text("Custom")
                }
                if (custom) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, top = 4.dp)) {
                        Text("Every", modifier = Modifier.padding(end = 8.dp))
                        OutlinedTextField(count, { count = it.filter(Char::isDigit).take(3) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = !customOk, modifier = Modifier.width(72.dp))
                    }
                    Row(Modifier.padding(start = 12.dp, top = 6.dp).horizontalScroll(rememberScrollState())) {
                        for (u in UNITS) FilterChip(selected = unit == u, onClick = { unit = u }, shape = RoundedCornerShape(50),
                            label = { Text(if (n == 1) u else u + "s") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !custom || customOk, onClick = {
                onPick(if (custom) repeatValue(n ?: 1, unit) else choice)
            }) { Text("Set") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Ready-made maintenance checklists: pick the items, add them as tasks that repeat after you tick them. */
@Composable
fun PlansScreen(vm: AppViewModel) {
    var loaded by remember { mutableStateOf(Loaded(loading = true)) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) { loaded = vm.fetch("/plans") }
    val data = loaded.data
    when {
        data != null -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                Note("Each one is a task that comes back by itself: tick it done and the next one is due a year " +
                    "(or a few months) later. You'll get a reminder a week before. Untick anything that doesn't fit your home.")
            }
            val packs = data.list("packs")
            items(packs.size, key = { packs[it].s("key") }) { i -> PackCard(vm, packs[i]) { reload++ } }
        }
        loaded.error.isNotEmpty() -> Column(Modifier.padding(16.dp)) {
            Text(loaded.error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { reload++ }) { Text("Try again") }
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun PackCard(vm: AppViewModel, pack: JSONObject, onAdded: () -> Unit) {
    val items = pack.list("items")
    val key = pack.s("key")
    // Everything not added yet starts ticked.
    val picked = remember(pack.toString()) { mutableStateListOf<String>().apply { addAll(items.filter { it.s("added").isEmpty() }.map { it.s("key") }) } }
    var busy by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(pack.s("name"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                val added = pack.optInt("added_count")
                if (added > 0) Pill(if (added == items.size) "All added" else "$added added", hb.ok)
            }
            if (pack.s("about").isNotEmpty()) Text(pack.s("about"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            for (row in items) {
                val k = row.s("key")
                val done = row.s("added").isNotEmpty()
                val on = done || k in picked
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.clickable(enabled = !done) { if (k in picked) picked.remove(k) else picked.add(k) },
                    leadingContent = { Checkbox(checked = on, enabled = !done, onCheckedChange = { c -> if (c) picked.add(k) else picked.remove(k) }) },
                    headlineContent = { Text(row.s("title")) },
                    supportingContent = {
                        Text(if (done) "Added. " + repeatLabel(row.s("recurrence"))
                        else repeatLabel(row.s("recurrence")) + ", first due " + Dates.show(row.s("first_due")))
                    },
                )
            }
            val n = picked.size
            Button(
                enabled = n > 0 && !busy,
                onClick = {
                    busy = true
                    vm.addPlan(key, picked.toList()) { ok ->
                        busy = false
                        if (ok) onAdded()
                    }
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(),
            ) { Text(if (n == 1) "Add 1 task" else "Add $n tasks") }
        }
    }
}
