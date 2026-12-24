package org.pocketlibre.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import org.pocketlibre.android.ui.AppUi
import org.pocketlibre.android.ui.theme.PocketTheme

class MainActivity : ComponentActivity() {
    private val graph get() = (application as PocketApp).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        setContent { PocketTheme { AppUi(graph) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** Audio that another app shares with this one. */
    private fun take(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        // Another app could otherwise make this one hand over its own files.
        val foreign = uris.filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }
        if (foreign.isNotEmpty()) {
            graph.prefs.update { it.copy(welcomed = true) }
            graph.import(foreign)
        }
    }
}
