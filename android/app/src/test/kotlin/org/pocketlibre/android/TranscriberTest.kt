package org.pocketlibre.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.asr.SpeechEngine
import org.pocketlibre.android.asr.Transcriber
import org.pocketlibre.android.asr.TranscriptSink
import org.pocketlibre.android.data.ModelChoice
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.Span
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TranscriberTest {
    /** Hears [heard], one language per look, and notes which one each window was written in. */
    private class Listener(private val heard: List<Map<String, Float>>) : SpeechEngine {
        val written = mutableListOf<String>()
        var looks = 0
        override fun speech(pcm: FloatArray) = List(6) { Span(it * 22_000L, it * 22_000L + 20_000) }
        override fun languages(pcm: FloatArray) = heard[minOf(looks++, heard.lastIndex)]
        override fun transcribe(pcm: FloatArray, language: String): ByteArray { written += language; return native(language, Segment(100, 19_000, "words in $language")) }
        override fun ready() {}
        override fun cancel() {}
        override fun close() {}
    }

    private fun run(engine: Listener, forced: String = ""): String = runBlocking {
        val file = File.createTempFile("quiet", ".pcm").apply { writeBytes(ByteArray(132_000 * PcmFile.SAMPLE_RATE / 1000 * 2)) }
        PcmFile(file).use {
            Transcriber(engine, listOf("de", "it", "en")).run(it, forced, object : TranscriptSink {
                override val checkpoint = 0L
                override suspend fun tail(fromMs: Long) = 0 to emptyList<Segment>()
                override suspend fun count() = 0
                override suspend fun commit(from: Int, segments: List<Segment>, checkpoint: Long, progress: Float) {}
                override suspend fun stage(progress: Float, text: String) {}
                override suspend fun breathe() {}
            })
        }.also { file.delete() }
    }

    @Test fun `a wrong first guess lasts one window at most`() {
        val e = Listener(listOf(mapOf("en" to 0.95f, "it" to 0.05f), mapOf("it" to 0.97f, "en" to 0.02f)))
        assertEquals("it", run(e))
        assertEquals(listOf("en") + List(e.written.size - 1) { "it" }, e.written)
    }

    @Test fun `once settled it isn't asked at every window`() {
        val e = Listener(listOf(mapOf("de" to 0.98f)))
        assertEquals("de", run(e))
        assertEquals("the first and one to confirm it", 2, e.looks)
    }

    @Test fun `a chosen language is never second-guessed`() {
        val e = Listener(listOf(mapOf("en" to 0.99f)))
        assertEquals("it", run(e, "it"))
        assertEquals(setOf("it"), e.written.toSet())
        assertEquals(0, e.looks)
    }

    @Test fun `a model choice from an earlier version becomes the built-in one`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        for (old in listOf("ACCURATE", "FAST")) {
            store.edit().putString("model", old).commit()
            assertEquals(ModelChoice.BUILT_IN, Prefs(context, PlainVault()).settings.value.model)
        }
        store.edit().putString("model", "OWN").commit()
        assertEquals("their own stays theirs", ModelChoice.OWN, Prefs(context, PlainVault()).settings.value.model)
    }
}
