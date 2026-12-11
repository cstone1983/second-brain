package io.github.cstone1983.homebrain.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Loaded
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.collectionOf
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.obj
import io.github.cstone1983.homebrain.s
import io.github.cstone1983.homebrain.strings
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Fields shown for things other than entries, in this order, with their labels. */
private val FIELDS = mapOf(
    "people" to listOf("relationship" to "Relationship", "phone" to "Phone", "email" to "Email", "notes" to "Notes"),
    "assets" to listOf(
        "brand" to "Brand", "model" to "Model", "serial" to "Serial", "category" to "Kind", "location" to "Location",
        "property" to "Place", "purchase_date" to "Bought", "purchase_price" to "Price", "bought_from" to "Bought from",
        "install_date" to "Installed", "warranty_end" to "Warranty until", "notes" to "Notes",
    ),
    "attachments" to listOf(
        "original_name" to "File", "description" to "Description", "taken_at" to "Taken",
        "extraction_status" to "Text reading", "extracted_text" to "Text in it",
    ),
)

private val TARGET_FIELD = mapOf("entries" to "entry_id", "assets" to "asset_id", "people" to "person_id")

private fun actionWords(a: String) = when (a) {
    "insert" -> "added it"
    "update" -> "changed"
    "soft_delete" -> "deleted it"
    "restore" -> "restored it"
    else -> a
}

@Composable
fun ItemScreen(vm: AppViewModel, screen: Screen.Item) {
    var loaded by remember(screen) { mutableStateOf(Loaded(loading = true)) }
    var reload by remember(screen) { mutableIntStateOf(0) }
    LaunchedEffect(screen, reload) {
        loaded = vm.fetch("/${screen.kind}/${screen.id}")
    }
    val data = loaded.data
    when {
        data != null -> ItemBody(vm, screen, data, onChanged = { reload++ })
        loaded.error.isNotEmpty() -> Column(Modifier.padding(16.dp)) {
            Text(loaded.error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { reload++ }) { Text("Try again") }
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun ItemBody(vm: AppViewModel, screen: Screen.Item, data: JSONObject, onChanged: () -> Unit) {
    val item = data.obj("item")
    val kind = screen.kind
    val attachments = data.list("attachments")
    val links = data.list("links")
    val history = data.list("history")
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val target = TARGET_FIELD[kind]
    val camera = rememberCamera { f -> if (target != null) vm.capturePhoto(f, "", target, screen.id) }
    val receiptCamera = rememberCamera { f -> vm.capturePhoto(f, "Receipt", "asset_id", screen.id) }
    val receipt = if (kind == "assets") attachments.firstOrNull { it.s("description").trim().equals("receipt", ignoreCase = true) } else null

    fun openAttachment(a: JSONObject) {
        if (a.s("mime_type").startsWith("image/")) {
            vm.open(Screen.Photo(a.s("id"), titleOf(a)))
        } else scope.launch {
            val f = vm.download(a.s("id"), a.s("original_name").ifEmpty { "file" }) ?: return@launch
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.s("mime_type").ifEmpty { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                ctx.startActivity(view)
            } catch (e: ActivityNotFoundException) {
                vm.say("No app on this phone opens that kind of file")
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 48.dp)) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(titleOf(item), style = MaterialTheme.typography.headlineSmall)
                if (kind == "entries") {
                    val line = entryLine(item)
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (kind == "assets") {
                    val line = listOf(item.s("brand"), item.s("model")).filter { it.isNotEmpty() }.joinToString(" ")
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val w = warrantyStatus(item)
                    if (w != null) Row(Modifier.padding(top = 6.dp)) {
                        Pill(w.first, w.second, Modifier.padding(end = 6.dp))
                        if (item.has("warranty_alerts") && !item.optBoolean("warranty_alerts", true)) Pill("Reminders off", hb.event)
                    }
                }
                when (item.s("review_status")) {
                    "unreviewed" -> Text("Unreviewed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                    "needs_chris" -> Text("Needs you", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (item.s("review_question").isNotEmpty() && item.s("review_status") != "reviewed") item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(item.s("review_question"), modifier = Modifier.padding(12.dp))
            }
        }
        // actions
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (kind == "entries" && canBeDone(item)) {
                    Button(onClick = { vm.markDone(screen.id) { onChanged() } }, modifier = Modifier.padding(4.dp)) { Text("Mark done") }
                }
                if (kind == "entries") OutlinedButton(onClick = { editing = true }, modifier = Modifier.padding(4.dp)) { Text("Edit") }
                if (kind == "assets") OutlinedButton(onClick = { vm.open(Screen.AssetEdit(screen.id)) }, modifier = Modifier.padding(4.dp)) { Text("Edit") }
                if (receipt != null) OutlinedButton(onClick = { openAttachment(receipt) }, modifier = Modifier.padding(4.dp)) { Text("Open receipt") }
                if (kind == "assets") OutlinedButton(onClick = receiptCamera, modifier = Modifier.padding(4.dp)) {
                    Text(if (receipt == null) "Add receipt photo" else "Add another receipt")
                }
                if (item.s("review_status").let { it.isNotEmpty() && it != "reviewed" }) {
                    OutlinedButton(onClick = {
                        vm.act("Marked reviewed", { onChanged() }) {
                            vm.api.patch("/$kind/${screen.id}", JSONObject().put("review_status", "reviewed").put("review_question", ""))
                        }
                    }, modifier = Modifier.padding(4.dp)) { Text("Mark reviewed") }
                }
                if (target != null) OutlinedButton(onClick = camera, modifier = Modifier.padding(4.dp)) { Text("Add photo") }
                if (kind == "attachments") OutlinedButton(onClick = { openAttachment(item) }, modifier = Modifier.padding(4.dp)) { Text("Open") }
                OutlinedButton(onClick = { deleting = true }, modifier = Modifier.padding(4.dp)) { Text("Delete") }
            }
        }
        if (kind == "attachments") item {
            AuthImage(vm, "/attachments/${screen.id}/thumb", 512,
                Modifier.fillMaxWidth().height(260.dp).padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { openAttachment(item) }, contentScale = ContentScale.Fit)
        }
        if (kind == "entries") item { EntryFacts(item) }
        if (kind == "entries" && item.s("deleted_at").isEmpty()) item { AlertsSection(vm, item, onChanged) }
        for ((key, label) in FIELDS[kind] ?: emptyList()) {
            val v = item.s(key)
            if (v.isNotEmpty()) item(key = "f$key") {
                Fact(label, when {
                    key.endsWith("_at") || key.endsWith("date") || key == "warranty_end" -> Dates.show(v)
                    key == "purchase_price" -> money(v)
                    else -> v
                })
            }
        }
        val tags = item.optJSONArray("tags").strings()
        if (tags.isNotEmpty()) item { Fact("Tags", tags.joinToString(", ")) }
        if (kind == "attachments") {
            for ((field, coll) in listOf("entry_id" to "entries", "asset_id" to "assets", "person_id" to "people")) {
                val id = item.s(field)
                if (id.isNotEmpty()) item(key = "p$field") {
                    ListItem(modifier = Modifier.clickable { vm.open(Screen.Item(coll, id)) },
                        headlineContent = { Text(if (coll == "entries") "Open the entry it belongs to" else "Open what it belongs to") })
                }
            }
        }

        if (attachments.isNotEmpty()) {
            item { SectionHeader("Photos and files", attachments.size) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(attachments, key = { it.s("id") }) { a ->
                        Column(Modifier.width(112.dp).clickable { openAttachment(a) }) {
                            AuthImage(vm, "/attachments/${a.s("id")}/thumb", 256,
                                Modifier.size(112.dp).clip(RoundedCornerShape(8.dp)))
                            Text(titleOf(a), maxLines = 1, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (links.isNotEmpty()) {
            item { SectionHeader("Linked", links.size) }
            items(links, key = { "l" + it.s("id") }) { l ->
                val other = l.obj("other")
                ListItem(
                    modifier = Modifier.clickable(enabled = !other.optBoolean("deleted")) {
                        vm.open(Screen.Item(collectionOf(other.s("type")), other.s("id")))
                    },
                    overlineContent = { Text(nice(l.s("kind").ifEmpty { "related" })) },
                    headlineContent = { Text(other.s("title") + if (other.optBoolean("deleted")) " (deleted)" else "") },
                )
            }
        }
        if (history.isNotEmpty()) {
            item { SectionHeader("History") }
            items(history, key = { "h" + it.s("id") }) { h ->
                val changed = h.obj("changed")
                val names = changed.keys().asSequence().toList().joinToString(", ") { nice(it) }
                ListItem(
                    headlineContent = { Text("${h.s("changed_by")} ${actionWords(h.s("action"))} ${names.lowercase()}".trim()) },
                    supportingContent = { Text(Dates.stamp(h.s("changed_at"))) },
                    trailingContent = {
                        TextButton(onClick = {
                            vm.act("Undone", { onChanged() }) { vm.api.post("/history/${h.s("id")}/revert") }
                        }) { Text("Undo") }
                    },
                )
            }
        }
    }

    if (editing) EditEntryDialog(item, onClose = { editing = false }) { changes ->
        editing = false
        if (changes.length() > 0) vm.act("Saved", { onChanged() }) { vm.api.patch("/entries/${screen.id}", changes) }
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Delete \"${titleOf(item)}\"?") },
        text = { Text("It stays in Home Brain's history, so it can be brought back.") },
        confirmButton = {
            TextButton(onClick = {
                deleting = false
                vm.act("Deleted", { vm.back() }) { vm.api.post("/$kind/${screen.id}/delete") }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Fact(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun EntryFacts(e: JSONObject) {
    Column {
        if (e.s("date").isNotEmpty()) Fact("Date", Dates.show(e.s("date")))
        if (e.s("date_from").isNotEmpty()) Fact("Dates", Dates.show(e.s("date_from")) + " to " + Dates.show(e.s("date_to").ifEmpty { e.s("date_from") }))
        if (e.s("next_due").isNotEmpty()) Fact("Next due", Dates.show(e.s("next_due")) + if (e.optInt("lead_days") > 0) " (reminder ${e.optInt("lead_days")} days before)" else "")
        if (e.s("recurrence").isNotEmpty()) Fact("Repeats", "every " + e.s("recurrence"))
        if (e.s("property").isNotEmpty()) Fact("Place", e.s("property"))
        if (e.s("body").isNotEmpty() && e.s("body") != e.s("title")) Fact("Notes", e.s("body"))
        Fact("Added", "${Dates.show(e.s("created_at"))} from ${e.s("source").ifEmpty { "N/A" }}")
    }
}

/** Edits the fields Chris is likely to fix by hand; sends only what changed. */
@Composable
private fun EditEntryDialog(e: JSONObject, onClose: () -> Unit, onSave: (JSONObject) -> Unit) {
    val fields = listOf("title" to "Title", "body" to "Notes", "area" to "Area", "date" to "Date (YYYY-MM-DD)",
        "next_due" to "Next due (YYYY-MM-DD)")
    val values = remember { mutableStateMapOf<String, String>().apply { fields.forEach { (k, _) -> put(k, e.s(k)) } } }
    var repeat by remember { mutableStateOf(e.s("recurrence")) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Edit") },
        text = {
            LazyColumn {
                items(fields, key = { it.first }) { (k, label) ->
                    OutlinedTextField(
                        value = values[k] ?: "",
                        onValueChange = { values[k] = it },
                        label = { Text(label) },
                        singleLine = k != "body",
                        minLines = if (k == "body") 3 else 1,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                }
                item(key = "repeat") {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text("Repeats, counted from when you tick it done", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        RepeatChip(repeat, { repeat = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val out = JSONObject()
                for ((k, _) in fields) {
                    val v = (values[k] ?: "").trim()
                    if (v == e.s(k)) continue
                    if (v.isEmpty() && k !in setOf("title", "body")) out.put(k, JSONObject.NULL) else out.put(k, v)
                }
                val r = repeat.trim()
                if (r != e.s("recurrence")) out.put("recurrence", if (r.isEmpty()) JSONObject.NULL else r)
                onSave(out)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
fun PhotoScreen(vm: AppViewModel, screen: Screen.Photo) {
    AuthImage(vm, "/attachments/${screen.attachmentId}/file", 2048, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
}

