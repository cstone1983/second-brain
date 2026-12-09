package io.github.cstone1983.homebrain

import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.cstone1983.homebrain.ui.HomeBrainTheme
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Full screen over the lock screen while an alarm rings. The sound belongs to the alarm's
 *  notification, so Stop and Snooze clear that notification. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val alert = intent.getStringExtra(AlertReceiver.EXTRA_ALERT)?.let { PhoneAlert.fromJson(JSONObject(it)) }
        if (alert == null) {
            finish()
            return
        }
        setContent {
            HomeBrainTheme {
                Ringing(alert,
                    onStop = { stop(alert) },
                    onSnooze = {
                        AlertScheduler(this).snooze(alert, AlertReceiver.SNOOZE_MINUTES)
                        stop(alert)
                    },
                    onOpen = {
                        stop(alert)
                        startActivity(AlertScheduler.openIntent(this, alert.entryId))
                    })
            }
        }
    }

    private fun stop(a: PhoneAlert) {
        getSystemService(NotificationManager::class.java).cancel(AlertReceiver.notificationId(a))
        finish()
    }
}

@Composable
private fun Ringing(a: PhoneAlert, onStop: () -> Unit, onSnooze: () -> Unit, onOpen: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(a.atMillis)), style = MaterialTheme.typography.displayMedium)
            Spacer(Modifier.height(16.dp))
            Text(a.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            val sub = listOf(a.whenText, a.place).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(48.dp))
            Button(onClick = onStop, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("Stop", style = MaterialTheme.typography.titleLarge) }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Snooze ${AlertReceiver.SNOOZE_MINUTES} minutes") }
            TextButton(onClick = onOpen) { Text("Open in Home Brain") }
        }
    }
}
