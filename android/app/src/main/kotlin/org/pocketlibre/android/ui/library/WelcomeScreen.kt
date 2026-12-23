package org.pocketlibre.android.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.PochetteMark
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.greeting
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

@Composable
fun WelcomeScreen(onConnect: () -> Unit, onImport: () -> Unit, onSkip: () -> Unit) {
    val c = Pocket.colors
    // With large type the words need the room, above all the last ones.
    val large = LocalDensity.current.fontScale >= 1.3f
    val space = if (large) 32.dp else 64.dp
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(space))
            PochetteMark(if (large) 112.dp else 148.dp, Modifier.align(Alignment.CenterHorizontally).greeting())
            Spacer(Modifier.height(space))
            Text("Pochette", Modifier.padding(horizontal = Pocket.margin).padding(bottom = 6.dp), style = Type.title, color = c.action)
            Text("Your recordings\nstay here", Modifier.padding(horizontal = Pocket.margin).semantics { heading() }, style = Type.screen, color = c.ink)
            Text(
                "Listening, transcripts and notes all happen on this phone. Something only leaves it if you share it, connect your Mac, or ask Claude.",
                Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp), style = Type.body, color = c.ink,
            )
            Text("Please ask people before you record them.", Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp, bottom = 24.dp), style = Type.body, color = c.quiet)
        }
        ButtonColumn(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
            PrimaryButton("Connect Pocket", onConnect, Modifier.fillMaxWidth())
            SecondaryButton("Import audio", onImport, Modifier.fillMaxWidth())
            QuietButton("Skip for now", onSkip, Modifier.fillMaxWidth(), color = c.quiet)
        }
    }
}
