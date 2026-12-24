package org.pocketlibre.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.ui.detail.DetailState
import org.pocketlibre.android.ui.detail.Finder
import org.pocketlibre.android.ui.detail.Line
import org.pocketlibre.android.ui.detail.Match
import org.pocketlibre.android.ui.detail.Paragraph
import org.pocketlibre.android.ui.detail.findIn
import org.pocketlibre.core.ai.AnthropicClient
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FindTest {
    private fun p(vararg lines: String, voice: String? = null) = Paragraph("k", voice, voice, 0, true, false, lines.map { Line(it, 0, 1, it, voice) })

    @Test fun `finds words whatever their case and accents, at the right place`() {
        val page = listOf(p("Die Gärtnerei ruft an.", "GÄRTNEREI!"), p("Perché no?", "straße"))
        assertEquals(listOf(Match(0, 4, 13), Match(0, 23, 32)), findIn(page, "gartnerei"))
        assertEquals(findIn(page, "gartnerei"), findIn(page, " Ga\u0308rtnerei "))
        assertEquals("perche", 1, findIn(page, "perche").size)
        assertEquals("across two lines", listOf(Match(0, 19, 32)), findIn(page, "an. gärtnerei"))
        assertEquals(1, findIn(page, "straße").size)
        assertTrue(findIn(page, "").isEmpty() && findIn(page, "  ").isEmpty() && findIn(page, ".*").isEmpty())
        assertEquals("not overlapping", 2, findIn(listOf(p("aaaa")), "aa").size)
    }

    @Test fun `steps around in a circle and keeps its place when the text changes`() {
        val f = Finder()
        f.search(listOf(p("eins zwei eins"), p("eins")))
        f.start(); f.search("eins")
        assertEquals(3, f.matches.size)
        f.step(-1); assertEquals(2, f.at)
        f.step(1); assertEquals(0, f.at)
        f.step(2); f.search(listOf(p("eins zwei")))
        assertEquals(Match(0, 0, 4), f.current)
        f.search("zebra"); f.step(1)
        assertEquals(null, f.current)
        f.close(); assertEquals("", f.query)
    }

    @Test fun `one voice is solo, two are not`() {
        assertTrue(DetailState(paragraphs = listOf(p("a"), p("b"))).solo)
        assertTrue(DetailState(paragraphs = listOf(p("a", voice = "v1"), p("b", voice = "v1"), p("c"))).solo)
        assertFalse(DetailState(paragraphs = listOf(p("a", voice = "v1"), p("b", voice = "v2"))).solo)
    }

    @Test fun `an update brings the new Claude model, but keeps a choice`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        fun prefs() = Prefs(context, PlainVault())
        assertEquals("claude-sonnet-5-6", AnthropicClient.DEFAULT_MODEL)

        store.edit().putString("aiModel", "claude-sonnet-5-5").commit() // as 1.0.1 left it without being asked
        assertEquals("claude-sonnet-5-6", prefs().settings.value.aiModel)
        prefs().update { it.copy(welcomed = true) }
        assertEquals("claude-sonnet-5-6", prefs().settings.value.aiModel)

        prefs().update { it.copy(aiModel = "claude-sonnet-5-5") }
        assertEquals("chosen on purpose", "claude-sonnet-5-5", prefs().settings.value.aiModel)

        store.edit().clear().putString("aiModel", "claude-opus-5-5").commit()
        assertEquals("chosen before the update", "claude-opus-5-5", prefs().settings.value.aiModel)
    }
}
