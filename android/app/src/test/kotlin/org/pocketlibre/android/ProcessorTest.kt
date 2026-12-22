package org.pocketlibre.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.asr.AudioDecoder
import org.pocketlibre.android.asr.SpeechEngine
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.jobs.Processor
import org.pocketlibre.core.transcript.Span
import org.pocketlibre.core.transcript.SpeakerTurn
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProcessorTest {
    private val b = Bench()
    @After fun close() = b.close()
    private val minute = 60_000L
    private val talk = listOf(Span(1_000, 20_000), Span(30_000, 50_000))

    private fun processor(engine: SpeechEngine, decoder: AudioDecoder = SilentDecoder(minute), wait: () -> String? = { null }) = Processor(
        b.scope, b.library, b.files, b.prefs, decoder, { engine }, FixedVoices(listOf(SpeakerTurn(0, 25_000, 0), SpeakerTurn(25_000, minute, 1))), { wait() }, retryWaitMs = 20,
    )
    private suspend fun lines(id: String) = b.dao.recording(id)!!.let { r -> b.dao.segments(id, r.revision) }
    private suspend fun jobs(id: String) = b.library.jobs.listOf(id).associate { it.kind to it.state }

    @Test fun `writes, tells voices apart and cleans up`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(talk)
        processor(engine).arrived(r)
        eventually("both jobs done") { jobs(r.id) == mapOf("transcribe" to "done", "speakers" to "done") }
        assertEquals(listOf("de sentence 0", "de sentence 1"), lines(r.id).map { it.text })
        assertEquals(listOf("Speaker 1", "Speaker 2"), lines(r.id).map { b.dao.speaker(it.speakerId!!)!!.display })
        assertEquals("de", b.dao.recording(r.id)!!.detectedLanguage)
        assertEquals("de sentence 0 de sentence 1", b.dao.recording(r.id)!!.excerpt)
        eventually("the model is let go") { engine.closed }
        assertFalse("decoded audio isn't kept", b.files.pcmFile(r.id).exists())
        assertTrue(b.files.peaksFile(r.id).exists())
        assertEquals("0123456789", b.files.audioFile(r).readText())
    }

    @Test fun `after the process dies, work goes on where it was`() = runBlocking {
        val r = b.recording()
        val first = ScriptedEngine(talk, gateAt = 1, gate = CompletableDeferred())
        val dying = processor(first)
        dying.arrived(r)
        first.waiting.await()
        assertEquals("the first part can be read already", listOf("de sentence 0"), lines(r.id).map { it.text })
        dying.pause()
        assertEquals(JobRow.QUEUED, jobs(r.id)["transcribe"])
        val second = ScriptedEngine(talk)
        processor(second).start()
        eventually("done") { jobs(r.id)["speakers"] == "done" }
        assertEquals("only the missing window was done again", 1, second.calls)
        assertEquals(listOf("de sentence 0", "de sentence 0"), lines(r.id).map { it.text })
        assertEquals("no line twice", listOf(0, 1), lines(r.id).map { it.idx })
        assertEquals(1, b.dao.allRecordings().size)
    }

    @Test fun `stopping keeps what was written and does not start again`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(talk, gateAt = 1, gate = CompletableDeferred())
        val p = processor(engine)
        p.arrived(r)
        engine.waiting.await()
        p.cancel(b.library.jobs.listOf(r.id).single().id)
        assertEquals(mapOf("transcribe" to "cancelled"), jobs(r.id))
        assertEquals(1, lines(r.id).size)
        assertFalse(b.dao.recording(r.id)!!.transcriptComplete)
        assertFalse(b.files.pcmFile(r.id).exists())
        p.start()
        eventually("idle") { engine.closed }
        assertEquals("cancelled", jobs(r.id)["transcribe"])
    }

    @Test fun `silence gives no text and no speakers`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(emptyList())
        processor(engine).arrived(r)
        eventually("done") { jobs(r.id)["transcribe"] == "done" }
        assertTrue(b.dao.recording(r.id)!!.silent)
        assertEquals(0, engine.calls)
        assertEquals(setOf("transcribe"), jobs(r.id).keys)
    }

    @Test fun `a failure is told in words, and can be tried again`() = runBlocking {
        val r = b.recording()
        processor(ScriptedEngine(talk), SilentDecoder(minute, fail = true)).arrived(r)
        eventually("failed") { jobs(r.id)["transcribe"] == "failed" }
        val job = b.library.jobs.listOf(r.id).single()
        assertEquals("This didn't work. The recording itself is safe.", job.error)
        assertEquals("0123456789", b.files.audioFile(r).readText())
        processor(ScriptedEngine(talk)).retry(job.id)
        eventually("done") { jobs(r.id)["speakers"] == "done" }
        assertEquals(2, lines(r.id).size)
    }

    @Test fun `waits for a cool phone`() = runBlocking {
        val r = b.recording()
        var hot: String? = "Waiting for the phone to cool down"
        processor(ScriptedEngine(talk), wait = { hot }).arrived(r)
        eventually("waiting") { b.library.jobs.listOf(r.id).single().let { it.state == "waiting" && it.stage == hot } }
        hot = null
        eventually("done") { jobs(r.id)["transcribe"] == "done" }
    }

    @Test fun `audio only means no work at all`() = runBlocking {
        b.prefs.update { it.copy(transcribe = false) }
        val r = b.recording()
        val engine = ScriptedEngine(talk)
        processor(engine).arrived(r)
        eventually("waveform") { b.files.peaksFile(r.id).exists() }
        assertTrue(b.library.jobs.listOf(r.id).isEmpty())
        assertEquals(0, engine.calls)
    }

    @Test fun `a first transcript is searchable while it is still being written`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(talk, gateAt = 1, gate = CompletableDeferred())
        processor(engine).arrived(r)
        engine.waiting.await()
        assertEquals(r.id, b.library.search("sentence").single().recording.id)
    }
}
