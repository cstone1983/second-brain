@file:OptIn(ExperimentalLayoutApi::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppIdeas
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Loaded
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.s
import io.github.cstone1983.homebrain.strings
import org.json.JSONObject

private fun tagsOf(e: JSONObject) = e.optJSONArray("tags").strings()

/** The way into App ideas, on top of Browse. */
@Composable
fun AppIdeasCard(open: Int, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen, color = hb.accentSoft, shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("App ideas", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = hb.accentInk)
                Text(
                    when (open) {
                        0 -> "None yet. Open to add one."
                        1 -> "1 idea, grouped by app"
                        else -> "$open ideas, grouped by app"
                    },
                    style = MaterialTheme.typography.bodyMedium, color = hb.accentInk,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = hb.accentInk)
        }
    }
}

@Composable
fun AppIdeasScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.refreshIdeas() }
    AppIdeasList(vm, vm.ideas, onRefresh = { vm.refreshIdeas() })
}

/** Open ideas under each app's name, then the ones with no app, then whatever is finished. */
@Composable
fun AppIdeasList(vm: AppViewModel, loaded: Loaded, onRefresh: () -> Unit) {
    LoadedList(vm, loaded, onRefresh = onRefresh) { data ->
        val (open, finished) = data.list("items").partition { it.s("status").ifEmpty { "open" } == "open" }
        val openItem: (JSONObject) -> Unit = { e -> vm.open(Screen.Item("entries", e.s("id"))) }
        if (open.isEmpty()) item { Note("No app ideas yet. Tap + to add one.") }
        for (g in AppIdeas.group(open, ::tagsOf)) {
            item(key = "h" + g.slug) { SectionHeader(g.name, g.ideas.size) }
            items(g.ideas, key = { "i" + g.slug + "/" + it.s("id") }) { e ->
                EntryRow(e, onOpen = { openItem(e) }, onDone = { vm.markDone(e.s("id")) }, line = ideaLine(e))
            }
        }
        if (finished.isNotEmpty()) {
            item(key = "hfinished") { SectionHeader("Finished", finished.size, hb.ok.ink) }
            items(finished, key = { "f" + it.s("id") }) { e ->
                val apps = AppIdeas.slugs(tagsOf(e)).joinToString(", ") { AppIdeas.name(it) }
                EntryRow(e, onOpen = { openItem(e) }, line = apps)
            }
        }
    }
}

/** Under an idea's title: when it's due, if it is, and how its notes begin. */
private fun ideaLine(e: JSONObject): String {
    val due = if (e.s("next_due").isNotEmpty()) Dates.due(e.s("next_due")) else ""
    val body = e.s("body").replace(Regex("\\s+"), " ").trim().take(200)
    return listOf(due, if (body == e.s("title")) "" else body).filter { it.isNotEmpty() }.joinToString("\n")
}

private const val NEW_APP = "+new"

/** Adds an idea: what it is, and which app it's for (one already in use, a new one, or none yet).
 *  [onSave] gets the text and the app's slug, and answers with an error, or "" when it's saved. */
@Composable
fun AddIdeaDialog(apps: List<String>, onClose: () -> Unit, onSave: (String, String, (String) -> Unit) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var choice by rememberSaveable { mutableStateOf("") }
    var newApp by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val slug = if (choice == NEW_APP) AppIdeas.slug(newApp) else choice
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text("Add an app idea") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, minLines = 2, maxLines = 8,
                    placeholder = { Text("What's the idea?") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Which app is it for?", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((value, label) in apps.map { it to AppIdeas.name(it) } + listOf(NEW_APP to "New app", "" to "No app yet")) {
                        FilterChip(selected = choice == value, onClick = { choice = value }, label = { Text(label) },
                            shape = RoundedCornerShape(50))
                    }
                }
                if (choice == NEW_APP) OutlinedTextField(
                    value = newApp, onValueChange = { newApp = it.take(50) }, singleLine = true, label = { Text("App name") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && text.isNotBlank() && (choice != NEW_APP || slug.isNotEmpty()),
                onClick = {
                    saving = true
                    error = ""
                    onSave(text, slug) { problem ->
                        saving = false
                        if (problem.isEmpty()) onClose() else error = problem
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Cancel") } },
    )
}

/** The apps that already have ideas, by name, for [AddIdeaDialog]. */
fun appsIn(ideas: Loaded): List<String> =
    AppIdeas.group(ideas.data?.list("items") ?: emptyList(), ::tagsOf).map { it.slug }.filter { it.isNotEmpty() }
