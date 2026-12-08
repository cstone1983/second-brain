package io.github.cstone1983.homebrain

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.cstone1983.homebrain.ui.HomeBrainApp

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            takeShare(intent)
            takeSetupLink(intent)
        }
        setContent { HomeBrainApp(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShare(intent)
        takeSetupLink(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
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
