package org.pocketlibre.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.asr.AudioDecoder
import org.pocketlibre.android.asr.ModelSource
import org.pocketlibre.android.asr.SherpaDiarizer
import org.pocketlibre.android.asr.WhisperEngine
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SegmentRow
import org.pocketlibre.android.jobs.Processor
import org.pocketlibre.core.transcript.SpeakerTurn
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The bundled models on real audio, through the code the app uses. Needs
 * `scripts/host-native.sh` first, then `-PnativeTests=1`. See docs/TESTING.md.
 *
 * Only decoding differs: Android's decoder doesn't exist here, so input is WAV.
 */
@RunWith(RobolectricTestRunner::class)
class RealSpeechTest {
    private val b = Bench()
    private val models = File(System.getProperty("models.dir")!!)
    private val libraries = System.getProperty("native.host.dir")!!
    private val speech = File(System.getProperty("speech.dir") ?: "/nonexistent")

    @Before fun only() = assumeTrue(System.getProperty("native.tests") != null)
    @After fun close() = b.close()

    private object Wav : AudioDecoder {
        override suspend fun decode(source: File, pcm: File?, onProgress: suspend (Float) -> Unit): ByteArray {
            source.inputStream().use { i -> i.skipNBytes(44); pcm?.outputStream()?.use { i.copyTo(it) } }
            return ByteArray(1)
        }
    }

    private class Heard(val recording: Recording, val lines: List<SegmentRow>, val seconds: Double) {
        val text = lines.joinToString(" ") { it.text }
    }

    private suspend fun hear(wav: File, model: String = WhisperEngine.ACCURATE): Heard {
        val r = b.recording(durationMs = (wav.length() - 44) / 32)
        wav.copyTo(b.files.audioFile(r), overwrite = true)
        val started = System.nanoTime()
        Processor(b.scope, b.library, b.files, b.prefs, Wav, { WhisperEngine.open(null, libraries, ModelSource.Bundled(model), root = models) }, SherpaDiarizer(null, models), { null }).arrived(r)
        eventually("done", 6 * 3_600_000) {
            val jobs = b.library.jobs.listOf(r.id)
            jobs.firstOrNull { it.state == "failed" }?.let { throw AssertionError("${it.kind}: ${it.error}") }
            jobs.any { it.kind == "speakers" && it.state == "done" } || b.dao.recording(r.id)!!.silent
        }
        val seconds = (System.nanoTime() - started) / 1e9
        val done = b.dao.recording(r.id)!!
        val memory = File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }.filter { it.isDigit() }.toLong() / 1024
        val lines = b.dao.segments(r.id, done.revision)
        println("%s %s: %.0f s of audio in %.1f s, language %s, %d lines, %d voices, peak %d MB (this whole test process)".format(wav.name, model, r.durationMs / 1e3, seconds, done.detectedLanguage, lines.size, lines.mapNotNull { it.speakerId }.distinct().size, memory))
        assertTrue("times in order and within the recording", lines.zipWithNext().all { (x, y) -> x.startMs <= y.startMs } && lines.all { it.startMs >= 0 && it.endMs <= r.durationMs })
        return Heard(done, lines, seconds)
    }

    private fun words(s: String) = s.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }
    private fun wordErrors(expected: String, heard: String): Double {
        val a = words(expected); val h = words(heard)
        var row = IntArray(h.size + 1) { it }
        for (i in a.indices) {
            val next = IntArray(h.size + 1); next[0] = i + 1
            for (j in h.indices) next[j + 1] = minOf(row[j] + if (a[i] == h[j]) 0 else 1, row[j + 1] + 1, next[j] + 1)
            row = next
        }
        return row.last().toDouble() / a.size
    }

    /** Share of the spoken time given to the wrong voice, with the best matching of voices. */
    private fun confusion(turns: List<SpeakerTurn>, lines: List<SegmentRow>): Double {
        val names = lines.mapNotNull { it.speakerId }.distinct()
        fun wrong(map: Map<String, Int>): Double {
            var bad = 0; var all = 0
            for (t in turns) for (ms in t.startMs until t.endMs step 50) {
                val line = lines.firstOrNull { ms >= it.startMs && ms < it.endMs } ?: continue
                all++
                if (map[line.speakerId] != t.speaker) bad++
            }
            return bad.toDouble() / all.coerceAtLeast(1)
        }
        val truth = turns.map { it.speaker }.distinct()
        fun best(left: List<String>, free: List<Int>, map: Map<String, Int>): Double =
            if (left.isEmpty() || free.isEmpty()) wrong(map) else (free.map { f -> best(left.drop(1), free - f, map + (left[0] to f)) } + best(left.drop(1), free, map)).min()
        return best(names, truth, emptyMap())
    }

    private fun known(name: String) = File(speech, "$name.json").also { assumeTrue("no ${it.path}", it.exists()) }.readText().let { Json.parseToJsonElement(it).jsonObject }

    @Test fun `a known phrase is found at its place`() = runBlocking {
        val heard = hear(models.resolve("../../whisper.cpp-1.9.6/samples/jfk.wav"))
        val hit = b.library.search("ask not what your country").single().hits.first { it.kind == "segment" }
        assertTrue("near second three, was ${hit.timeMs}", hit.timeMs in 0..4_500)
        assertEquals("en", heard.recording.detectedLanguage)
        assertTrue(wordErrors("And so my fellow Americans ask not what your country can do for you ask what you can do for your country", heard.text) < 0.05)
    }

    private fun language(name: String, limit: Double, model: String = WhisperEngine.ACCURATE) = runBlocking {
        val k = known(name)
        val heard = hear(File(speech, "$name.wav"), model)
        val rate = wordErrors(k.getValue("text").jsonPrimitive.content, heard.text)
        println("$name word errors: %.1f %%\n   ${heard.text.take(300)}".format(rate * 100))
        assertEquals("language found by itself", k.getValue("language").jsonPrimitive.content, heard.recording.detectedLanguage)
        assertTrue("word errors $rate", rate < limit)
    }

    // Two dozen words: "9." for "neunten" already counts as an error, so the limit is loose.
    @Test fun `German phrase`() = language("phrase-de", 0.25)
    @Test fun `Italian phrase`() = language("phrase-it", 0.25)
    @Test fun `real German speakers`() = language("real-de", 0.20)
    @Test fun `real Italian speakers`() = language("real-it", 0.20)
    @Test fun `real German speakers, faster model`() = language("real-de", 0.35, WhisperEngine.FAST)

    private fun voices(name: String) = runBlocking {
        val k = known(name)
        val turns = k.getValue("turns").jsonArray.map { (it as JsonArray).let { t -> SpeakerTurn(t[0].jsonPrimitive.long, t[1].jsonPrimitive.long, t[2].jsonPrimitive.long.toInt()) } }
        val heard = hear(File(speech, "$name.wav"))
        val wrong = confusion(turns, heard.lines)
        println("$name wrong voice: %.1f %% of the time, word errors %.1f %%".format(wrong * 100, wordErrors(k.getValue("text").jsonPrimitive.content, heard.text) * 100))
        assertEquals("two voices", 2, heard.lines.mapNotNull { it.speakerId }.distinct().size)
        assertTrue("wrong voice $wrong", wrong < 0.1)
        val first = heard.lines.first().speakerId!!
        b.library.renameSpeaker(first, "Marta")
        assertEquals("Marta", b.dao.speaker(first)!!.name)
    }

    @Test fun `two voices take turns`() = voices("dialogue-en-1")
    @Test fun `two other voices take turns`() = voices("dialogue-en-2")

    @Test fun `silence and noise make up nothing`() = runBlocking {
        val wav = File.createTempFile("noise", ".wav")
        val random = java.util.Random(3)
        wav.outputStream().buffered().use { o ->
            o.write(ByteArray(44))
            repeat(16_000 * 40) { i -> val v = if (i < 16_000 * 20) 0 else (random.nextGaussian() * 250).toInt(); o.write(v and 255); o.write(v shr 8) }
        }
        val heard = hear(wav)
        assertEquals("", heard.text)
    }

    @Test fun `two voices stay the same people for twenty-five minutes`() = voices("long-voices")

    @Test fun `an hour`() = runBlocking {
        val k = known("hour")
        val heard = hear(File(speech, "hour.wav"))
        val twice = heard.lines.zipWithNext().count { (x, y) -> x.text == y.text && y.startMs - x.startMs < 500 }
        val rate = wordErrors(k.getValue("text").jsonPrimitive.content, heard.text)
        println("hour: %d lines said twice, word errors %.1f %%, last line ends at %d s".format(twice, rate * 100, heard.lines.last().endMs / 1000))
        assertEquals(0, twice)
        assertTrue("word errors $rate", rate < 0.2)
        assertTrue("goes on to the end", heard.lines.last().endMs > heard.recording.durationMs - 30_000)
    }
}
