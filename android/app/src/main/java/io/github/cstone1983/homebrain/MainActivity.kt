package io.github.cstone1983.homebrain

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import io.github.cstone1983.homebrain.ui.HomeBrainApp

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.syncAlerts()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AlertScheduler.makeChannels(this)
        if (savedInstanceState == null) {
            takeShare(intent)
            takeSetupLink(intent)
            takeAlert(intent)
        }
        setContent { HomeBrainApp(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShare(intent)
        takeSetupLink(intent)
        takeAlert(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
        askForNotificationsOnce()
    }

    /** A tapped notification opens its item. */
    private fun takeAlert(intent: Intent?) {
        val id = intent?.getStringExtra(AlertScheduler.EXTRA_OPEN_ENTRY) ?: return
        intent.removeExtra(AlertScheduler.EXTRA_OPEN_ENTRY)
        vm.openEntry(id)
    }

    /** Android 13 and later ask before an app may notify. Asked once, after sign-in; Settings
     *  offers it again if it was turned down. */
    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || !vm.signedIn || vm.prefs.askedNotifications) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        vm.prefs.askedNotifications = true
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** homebrain://setup?server=<address>, from the QR code on the server's /setup page. The app
     *  reads the rest from the server and asks before using it. */
    private fun takeSetupLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || data.scheme != "homebrain" || data.host != "setup") return
        val server = data.getQueryParameter("server") ?: return
        vm.openSetupLink(server)
    }

    /** A note or file shared from another app opens the capture box with it filled in. */
    private fun takeShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (text.isBlank() && uri == null) return
        vm.shared = Shared(text, uri, intent.type ?: "")
    }
}
