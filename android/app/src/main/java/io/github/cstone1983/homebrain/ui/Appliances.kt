@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Dates
import io.github.cstone1983.homebrain.Loaded
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.obj
import io.github.cstone1983.homebrain.s
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

private val CATEGORIES = listOf("Kitchen", "Laundry", "Heating and cooling", "Water and plumbing", "Electronics", "Outdoor and garage", "Vehicle", "Other")

/** Text fields of the appliance form, in order. */
private val TEXT_FIELDS = listOf(
    "name" to "Name (e.g. Dishwasher)", "brand" to "Brand", "model" to "Model", "serial" to "Serial number",
    "category" to "Kind", "location" to "Where it is (e.g. Kitchen)", "bought_from" to "Bought from",
    "purchase_price" to "Price paid", "notes" to "Notes",
)

private val DATE_FIELDS = listOf("purchase_date" to "Bought on", "warranty_end" to "Warranty ends", "install_date" to "Installed on")

/** Where a warranty stands, for a pill on the appliance: text and how loud it should be. */
@Composable
fun warrantyStatus(a: JSONObject, today: LocalDate = LocalDate.now()): Pair<String, Tint>? {
    val end = Dates.parse(a.s("warranty_end")) ?: return null
    val days = ChronoUnit.DAYS.between(today, end)
    return when {
        days < 0 -> "Warranty ended ${Dates.show(end.toString())}" to hb.event
        days == 0L -> "Warranty ends today" to hb.warn
        days <= 90 -> (if (days == 1L) "Warranty ends tomorrow" else "Warranty ends in $days days") to hb.warn
        else -> "Under warranty until ${Dates.show(end.toString())}" to hb.ok
    }
}

/** The money as it was typed back from the server: "1299.0" -> "$1,299.00". */
fun money(v: String): String = v.toDoubleOrNull()?.let { "$" + String.format(java.util.Locale.US, "%,.2f", it) } ?: v

private fun showDate(v: String) = if (v.isEmpty()) "Not set" else Dates.show(v)

/** Add ([Screen.AssetEdit.id] empty) or change an appliance: what it is, when and where it was bought, and its warranty. */
@Composable
fun AssetEditScreen(vm: AppViewModel, screen: Screen.AssetEdit) {
    var loaded by remember(screen) { mutableStateOf(if (screen.id.isEmpty()) Loaded(data = JSONObject().put("item", JSONObject())) else Loaded(loading = true)) }
    LaunchedEffect(screen) { if (screen.id.isNotEmpty()) loaded = vm.fetch("/assets/${screen.id}") }
    val data = loaded.data
    when {
        data != null -> AssetForm(vm, screen.id, data.obj("item"))
        loaded.error.isNotEmpty() -> Text(loaded.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun AssetForm(vm: AppViewModel, id: String, item: JSONObject) {
    val values = remember(item.toString()) {
        mutableStateMapOf<String, String>().apply {
            (TEXT_FIELDS + DATE_FIELDS).forEach { (k, _) -> put(k, item.s(k)) }
            if (item.s("purchase_price").isNotEmpty()) put("purchase_price", item.s("purchase_price").toDoubleOrNull()
                ?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: item.s("purchase_price"))
        }
    }
    var alertsOn by remember(item.toString()) { mutableStateOf(!item.has("warranty_alerts") || item.optBoolean("warranty_alerts", true)) }
    var picking by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val name = (values["name"] ?: "").trim()
    val price = (values["purchase_price"] ?: "").trim().removePrefix("$").replace(",", "")
    val priceOk = price.isEmpty() || (price.toDoubleOrNull()?.let { it >= 0 } == true)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 48.dp)) {
        for ((k, label) in TEXT_FIELDS) {
            OutlinedTextField(
                value = values[k] ?: "", onValueChange = { values[k] = it.take(if (k == "notes") 4000 else 200) },
                label = { Text(label) }, singleLine = k != "notes", minLines = if (k == "notes") 3 else 1,
                isError = (k == "name" && name.isEmpty()) || (k == "purchase_price" && !priceOk),
                keyboardOptions = KeyboardOptions(
                    capitalization = if (k in setOf("serial", "model")) KeyboardCapitalization.Characters else KeyboardCapitalization.Sentences,
                    keyboardType = if (k == "purchase_price") KeyboardType.Decimal else KeyboardType.Text),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            if (k == "category") Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 4.dp)) {
                for (c in CATEGORIES) FilterChip(selected = values[k] == c, onClick = { values[k] = c }, label = { Text(c) },
                    shape = RoundedCornerShape(50), modifier = Modifier.padding(end = 6.dp))
            }
        }
        for ((k, label) in DATE_FIELDS) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(showDate(values[k] ?: ""), style = MaterialTheme.typography.bodyLarge)
                }
                OutlinedButton(onClick = { picking = k }) {
                    Icon(Icons.Filled.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Pick")
                }
                if ((values[k] ?: "").isNotEmpty()) TextButton(onClick = { values[k] = "" }) { Text("Clear") }
            }
            if (k == "warranty_end") {
                val bought = Dates.parse(values["purchase_date"] ?: "")
                if (bought != null) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 4.dp)) {
                    Text("From the day you bought it:", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                    for (y in listOf(1, 2, 3, 5, 10)) {
                        val end = bought.plusYears(y.toLong()).toString()
                        FilterChip(selected = values[k] == end, onClick = { values[k] = end }, shape = RoundedCornerShape(50),
                            label = { Text(if (y == 1) "1 year" else "$y years") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Remind me before it ends", style = MaterialTheme.typography.bodyLarge)
                        Text("A notification 90 days and 30 days before", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = alertsOn, onCheckedChange = { alertsOn = it })
                }
            }
        }
        if (id.isEmpty()) Note("You can add a photo of the receipt once it's saved.", Modifier.padding(top = 4.dp))
        Button(
            enabled = name.isNotEmpty() && priceOk && !saving,
            onClick = {
                val out = JSONObject()
                for ((k, _) in TEXT_FIELDS + DATE_FIELDS) {
                    val v = if (k == "purchase_price") price else (values[k] ?: "").trim()
                    val was = if (k == "purchase_price") item.s(k).toDoubleOrNull()?.toString() ?: "" else item.s(k)
                    val now = if (k == "purchase_price") v.toDoubleOrNull()?.toString() ?: "" else v
                    if (id.isNotEmpty() && now == was) continue
                    when {
                        v.isEmpty() && id.isEmpty() -> Unit
                        v.isEmpty() -> out.put(k, JSONObject.NULL)
                        k == "purchase_price" -> out.put(k, v.toDouble())
                        else -> out.put(k, v)
                    }
                }
                val alertsWas = !item.has("warranty_alerts") || item.optBoolean("warranty_alerts", true)
                if (id.isEmpty() || alertsOn != alertsWas) out.put("warranty_alerts", alertsOn)
                saving = true
                vm.saveAsset(id, out, onDone = { saving = false }) { newId ->
                    vm.back()
                    if (id.isEmpty()) vm.open(Screen.Item("assets", newId))
                }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) { Text(if (id.isEmpty()) "Add appliance" else "Save") }
    }

    if (picking.isNotEmpty()) {
        val k = picking
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (Dates.parse(values[k] ?: "") ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = "" },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { values[k] = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = ""
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { picking = "" }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
