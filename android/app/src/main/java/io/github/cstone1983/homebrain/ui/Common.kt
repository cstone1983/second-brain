@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Loaded
import io.github.cstone1983.homebrain.s
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

fun titleOf(e: JSONObject): String =
    e.s("title").ifEmpty { e.s("name") }.ifEmpty { e.s("original_name") }.ifEmpty { e.s("body").take(80) }.ifEmpty { "(untitled)" }

fun nice(word: String): String = word.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** Whether "mark done" makes sense for this entry. */
fun canBeDone(e: JSONObject): Boolean =
    e.s("status") == "open" && (e.s("type") in setOf("task", "maintenance", "agreement") || e.s("next_due").isNotEmpty() || e.s("recurrence").isNotEmpty())

/** The one line under an entry's title: when it's due or happens, and where it belongs. */
fun entryLine(e: JSONObject): String {
    val parts = ArrayList<String>()
    val due = e.s("due_on").ifEmpty { e.s("next_due") }
    when {
        e.s("status") == "done" -> parts.add("done" + if (e.s("done_at").isNotEmpty()) " " + Dates.show(e.s("done_at")) else "")
        due.isNotEmpty() -> parts.add(Dates.due(due))
        e.s("date").isNotEmpty() -> parts.add(Dates.show(e.s("date")))
        e.s("date_from").isNotEmpty() -> parts.add(Dates.show(e.s("date_from")) + if (e.s("date_to").isNotEmpty()) " to " + Dates.show(e.s("date_to")) else "")
    }
    if (e.s("date_status") == "approximate" || e.s("date_status") == "unknown") parts.add("date ${e.s("date_status")}")
    if (e.s("area").isNotEmpty()) parts.add(e.s("area"))
    if (e.s("type").isNotEmpty() && e.s("type") != "note") parts.add(e.s("type"))
    return parts.joinToString(" · ")
}

@Composable
fun EntryRow(e: JSONObject, onOpen: () -> Unit, onDone: (() -> Unit)? = null, extra: String = "") {
    ListItem(
        modifier = Modifier.clickable(onClick = onOpen),
        headlineContent = { Text(titleOf(e), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val line = listOf(entryLine(e), extra).filter { it.isNotEmpty() }.joinToString("\n")
            if (line.isNotEmpty()) Text(line, maxLines = 3, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = if (onDone != null && canBeDone(e)) {
            { IconButton(onClick = onDone) { Icon(Icons.Filled.Check, contentDescription = "Mark done") } }
        } else null,
    )
}

@Composable
fun SectionHeader(text: String, count: Int = -1) {
    Text(
        if (count >= 0) "$text ($count)" else text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
fun Banner(text: String, actionLabel: String = "", onAction: () -> Unit = {}) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (actionLabel.isNotEmpty()) TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

fun offlineText(since: Long): String =
    "Can't reach Home Brain. Showing what the phone had at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(since))

/**
 * A pull-to-refresh list for a screen's [Loaded] data: banners for offline copies and saved
 * captures, the error if nothing loaded, otherwise [content].
 */
@Composable
fun LoadedList(vm: AppViewModel, loaded: Loaded, onRefresh: () -> Unit, content: LazyListScope.(JSONObject) -> Unit) {
    PullToRefreshBox(isRefreshing = loaded.loading, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (vm.waiting > 0) item {
                Banner(if (vm.waiting == 1) "1 capture is saved on the phone, waiting to send" else "${vm.waiting} captures are saved on the phone, waiting to send", "Send now") {
                    vm.sendNow()
                }
            }
            if (loaded.offlineSince > 0) item { Banner(offlineText(loaded.offlineSince), "Retry", onRefresh) }
            val data = loaded.data
            when {
                data != null -> content(data)
                loaded.error.isNotEmpty() -> item {
                    Column(Modifier.padding(16.dp)) {
                        Text(loaded.error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = onRefresh) { Text("Try again") }
                    }
                }
                loaded.loading -> item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            }
        }
    }
}

/** A picture from the API (it needs the sign-in token, so no plain URL loading). */
@Composable
fun AuthImage(vm: AppViewModel, path: String, maxSide: Int, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    var bmp by remember(path) { mutableStateOf<ImageBitmap?>(vm.images.get(path)) }
    var failed by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path) {
        if (bmp == null) {
            val b = vm.image(path, maxSide)
            if (b == null) failed = true else bmp = b
        }
    }
    val b = bmp
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            b != null -> Image(b, contentDescription = null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
            failed -> Text("No preview", style = MaterialTheme.typography.labelSmall)
            else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}
