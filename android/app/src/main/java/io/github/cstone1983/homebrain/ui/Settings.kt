package io.github.cstone1983.homebrain.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.AuthManager
import io.github.cstone1983.homebrain.BuildConfig
import io.github.cstone1983.homebrain.Prefs
import kotlinx.coroutines.launch

private val LOOK_NAMES = listOf(
    Prefs.LOOK_FOLLOW to "Follow the phone: Sunrise by day, Lagoon in dark mode",
    Prefs.LOOK_SUNRISE to "Sunrise: warm and light",
    Prefs.LOOK_LAGOON to "Lagoon: dark and bright",
)

private val LAYOUT_NAMES = listOf(
    Prefs.LAYOUT_TODAY to "Today: what's due and what needs you",
    Prefs.LAYOUT_TIMELINE to "Timeline: everything by date",
    Prefs.LAYOUT_SPACES to "Spaces: by area, place, person and thing",
)

@Composable
fun SettingsScreen(vm: AppViewModel) {
    var server by rememberSaveable { mutableStateOf(vm.prefs.serverUrl) }
    var issuer by rememberSaveable { mutableStateOf(vm.prefs.issuer) }
    var client by rememberSaveable { mutableStateOf(vm.prefs.clientId) }
    var check by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val url = KeyboardOptions(keyboardType = KeyboardType.Uri)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 48.dp)) {
        SectionHeader("Server")
        OutlinedButton(onClick = { vm.open(io.github.cstone1983.homebrain.Screen.Setup) }, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Find a server")
        }
        Note("Or enter Home Brain's address and the sign-in it uses yourself. Both must start with https://.")
        OutlinedTextField(server, { server = it }, label = { Text("Home Brain address") }, singleLine = true, keyboardOptions = url,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        OutlinedTextField(issuer, { issuer = it }, label = { Text("Sign-in issuer (Authentik provider's OpenID issuer)") }, singleLine = true,
            keyboardOptions = url, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        OutlinedTextField(client, { client = it }, label = { Text("Client ID") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        Note("Redirect address to put in Authentik: ${AuthManager.REDIRECT}")
        Row(Modifier.padding(horizontal = 12.dp)) {
            Button(
                enabled = server.trim().startsWith("https://") && issuer.trim().startsWith("https://") && client.isNotBlank(),
                onClick = { vm.saveSettings(server, issuer, client); vm.say("Saved") },
                modifier = Modifier.padding(4.dp),
            ) { Text("Save") }
            OutlinedButton(onClick = {
                vm.saveSettings(server, issuer, client)
                check = "Checking..."
                scope.launch { check = vm.checkServer() }
            }, enabled = server.trim().startsWith("https://"), modifier = Modifier.padding(4.dp)) { Text("Check server") }
        }
        if (check.isNotEmpty()) Note(check)

        SectionHeader("Look")
        for ((value, label) in LOOK_NAMES) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { vm.chooseLook(value) }.padding(horizontal = 8.dp)) {
                RadioButton(selected = vm.look == value, onClick = { vm.chooseLook(value) })
                Text(label, modifier = Modifier.weight(1f))
                LookSwatch(value)
            }
        }

        SectionHeader("Home screen")
        for ((value, label) in LAYOUT_NAMES) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { vm.chooseLayout(value) }.padding(horizontal = 8.dp)) {
                RadioButton(selected = vm.layout == value, onClick = { vm.chooseLayout(value) })
                Text(label)
            }
        }

        if (vm.signedIn) {
            AlertSettings(vm)
            SectionHeader("Places")
            Note("Saved places, for reminders when you arrive or leave.")
            LocationAccess(vm)
            OutlinedButton(onClick = { vm.open(io.github.cstone1983.homebrain.Screen.Places) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("Manage places")
            }
        }
        BatterySettings()

        SectionHeader("Account")
        if (vm.signedIn) {
            Note(if (vm.me.isNotEmpty()) "Signed in as ${vm.me}" else "Signed in")
            TextButton(onClick = { vm.signOut() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Sign out") }
        } else Note("Not signed in")

        if (vm.waiting > 0) {
            SectionHeader("Waiting to send")
            Note("${vm.waiting} saved on the phone")
            TextButton(onClick = { vm.sendNow() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Send now") }
        }

        SectionHeader("About")
        Note("Home Brain ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }
}

/** Shown when the app is set up but nobody is signed in. */
@Composable
fun SignInScreen(vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        busy = false
        vm.finishSignIn(r.data)
    }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Home Brain", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text("Sign in with your home account to see and add to it.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
        Button(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    launcher.launch(vm.signInIntent())
                } catch (e: Exception) {
                    busy = false
                    vm.say(e.message ?: "Couldn't start sign-in")
                }
            }
        }) { Text(if (busy) "Signing in..." else "Sign in") }
        TextButton(onClick = { vm.open(io.github.cstone1983.homebrain.Screen.Settings) }) { Text("Settings") }
    }
}

/** Three dots in the look's own colours, so the choice can be seen before it's picked. */
@Composable
private fun LookSwatch(look: String) {
    val sets = when (look) {
        Prefs.LOOK_SUNRISE -> listOf(SunriseColors)
        Prefs.LOOK_LAGOON -> listOf(LagoonColors)
        else -> listOf(SunriseColors, LagoonColors)
    }
    Row(Modifier.padding(end = 12.dp)) {
        for (c in sets) for (col in listOf(c.heroBg, c.task.ink, c.event.ink)) {
            Box(Modifier.padding(1.dp).size(14.dp).background(col, CircleShape).border(1.dp, c.navActiveBg, CircleShape))
        }
    }
}
