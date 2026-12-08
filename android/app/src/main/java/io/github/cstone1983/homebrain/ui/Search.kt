package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Screen
import io.github.cstone1983.homebrain.collectionOf
import io.github.cstone1983.homebrain.list
import io.github.cstone1983.homebrain.s

private val TAGS = Regex("<[^>]+>")

private fun kindLabel(kind: String) = when (kind) {
    "person" -> "Person"
    "asset" -> "Thing"
    "attachment" -> "Photo or file"
    else -> "Entry"
}

/** Search across entries, people, things and the text read from photos and PDFs. */
@Composable
fun SearchScreen(vm: AppViewModel) {
    var text by rememberSaveable { mutableStateOf(vm.searchQuery) }
    val keyboard = LocalSoftwareKeyboardController.current
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Search everything") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); vm.search(text) }),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        val r = vm.searchResult
        when {
            r.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            r.error.isNotEmpty() -> Note(r.error)
        }
        val items = r.data?.list("items") ?: emptyList()
        if (r.data != null && items.isEmpty()) Note("Nothing matched \"${vm.searchQuery}\".")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            items(items, key = { it.s("kind") + it.s("id") }) { hit ->
                ListItem(
                    modifier = Modifier.clickable { vm.open(Screen.Item(collectionOf(hit.s("kind")), hit.s("id"))) },
                    overlineContent = { Text(kindLabel(hit.s("kind"))) },
                    headlineContent = { Text(hit.s("title").ifEmpty { "(untitled)" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val snip = hit.s("snippet").replace(TAGS, "").trim()
                        if (snip.isNotEmpty()) Text(snip, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    },
                )
            }
        }
    }
}
