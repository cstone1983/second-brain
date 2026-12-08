package io.github.cstone1983.homebrain.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.cstone1983.homebrain.AppViewModel
import io.github.cstone1983.homebrain.Shared
import java.io.File

/** Opens the camera; [onShot] gets the saved photo. Survives the activity being recreated. */
@Composable
fun rememberCamera(onShot: (File) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    var pending by rememberSaveable { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = if (pending.isNotEmpty()) File(pending) else null
        pending = ""
        if (ok && f != null && f.length() > 0) onShot(f) else f?.delete()
    }
    return {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "shot-${System.currentTimeMillis()}.jpg")
        pending = f.absolutePath
        try {
            launcher.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f))
        } catch (e: Exception) {
            pending = ""
        }
    }
}

/** Picks a photo or PDF from the phone; [onPicked] gets its address and type. */
@Composable
fun rememberFilePicker(onPicked: (Uri, String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked(uri, ctx.contentResolver.getType(uri) ?: "application/octet-stream")
    }
    return { launcher.launch(arrayOf("image/*", "application/pdf")) }
}

/**
 * The one-line capture box. Text alone becomes an unreviewed capture; with a photo or file the
 * text is its caption. Everything goes through the phone's outbox, so it works with no signal.
 */
@Composable
fun CaptureDialog(vm: AppViewModel, shared: Shared?, onClose: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(shared?.text ?: "") }
    val sharedUri = shared?.uri
    val camera = rememberCamera { f ->
        vm.capturePhoto(f, text)
        onClose()
    }
    val picker = rememberFilePicker { uri, mime ->
        vm.captureUri(uri, mime, text)
        onClose()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (sharedUri != null) "Add to Home Brain" else "Capture") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(if (sharedUri != null) "Caption (optional)" else "What do you want to remember?") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sharedUri != null) {
                    Text("A shared ${if (shared?.mime == "application/pdf") "PDF" else "photo"} will be attached.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                } else {
                    Row(Modifier.padding(top = 8.dp)) {
                        OutlinedButton(onClick = camera) { Text("Take photo") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = picker) { Text("Add file") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = sharedUri != null || text.isNotBlank(),
                onClick = {
                    if (sharedUri != null) vm.captureUri(sharedUri, shared?.mime ?: "", text) else vm.captureNote(text)
                    onClose()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
