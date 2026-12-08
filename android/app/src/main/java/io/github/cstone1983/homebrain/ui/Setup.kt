package io.github.cstone1983.homebrain.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.FoundServer
import io.github.cstone1983.homebrain.Screen

/** First run, and Settings > Find a server: find Home Brain on the network, by address, or by QR. */
@Composable
fun SetupScreen(vm: AppViewModel) {
    var address by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.findOnNetwork(auto = true) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 48.dp)) {
        SectionHeader("On your network")
        if (vm.finding) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Looking for Home Brain...")
            }
        }
        for (f in vm.foundServers) FoundCard(f) { vm.useServer(f) }
        if (vm.findNote.isNotEmpty()) Note(vm.findNote)
        if (!vm.finding) OutlinedButton(onClick = { vm.findOnNetwork() }, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(if (vm.foundServers.isEmpty()) "Search again" else "Search the network again")
        }

        SectionHeader("Or by address")
        Note("Type the address you reach Home Brain at, like brain.example.com. Or open that address followed by /setup on a computer and scan the QR code with this phone's camera.")
        OutlinedTextField(address, { address = it }, label = { Text("Home Brain address") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        Button(enabled = address.isNotBlank() && !vm.finding, onClick = { vm.lookUp(address) },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { Text("Look up") }

        SectionHeader("By hand")
        TextButton(onClick = { vm.open(Screen.Settings) }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text("Enter the server and sign-in details yourself")
        }
    }
}

@Composable
private fun FoundCard(f: FoundServer, onUse: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(f.name, style = MaterialTheme.typography.titleMedium)
            Text("Server: ${f.host}", style = MaterialTheme.typography.bodyMedium)
            Text("Signs in at: ${f.issuerHost}", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onUse) { Text("Use this") }
        }
    }
}

/** Asks before a set-up link or QR code changes the server. */
@Composable
fun SetupOfferDialog(vm: AppViewModel) {
    val f = vm.offer ?: return
    AlertDialog(
        onDismissRequest = { vm.offer = null },
        title = { Text("Set up with ${f.name}?") },
        text = {
            Text("Server: ${f.host}\nSigns in at: ${f.issuerHost}" +
                if (vm.configured) "\n\nThis replaces the server you use now and signs you out." else "")
        },
        confirmButton = { TextButton(onClick = { vm.useServer(f) }) { Text("Use it") } },
        dismissButton = { TextButton(onClick = { vm.offer = null }) { Text("Not now") } },
    )
}
