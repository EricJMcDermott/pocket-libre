package org.pocketlibre.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    private var engines: () -> SpeechEngine = { error("no engine") }
    private var allowed = true
    @Volatile private var held = 0

    private fun processor(engine: SpeechEngine? = null, decoder: AudioDecoder = SilentDecoder(minute), wait: () -> String? = { null }): Processor {
        if (engine != null) engines = { engine }
        return Processor(
            b.scope, b.library, b.files, b.prefs, decoder, { engines() }, FixedVoices(listOf(SpeakerTurn(0, 25_000, 0), SpeakerTurn(25_000, minute, 1))), { wait() },
            keepAlive = { allowed }, onHeld = { held++ }, retryWaitMs = 20,
        )
    }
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

    @Test fun `the model is closed only after the last call has returned, however long that takes`() = runBlocking {
        val r = b.recording()
        val gate = CompletableDeferred<Unit>()
        val engine = ScriptedEngine(talk, gateAt = 1, gate = gate, stubborn = true)
        val p = processor(engine)
        p.arrived(r)
        engine.waiting.await()
        val pausing = launch { p.pause() }
        delay(2_500)
        assertTrue("still waiting for the call", pausing.isActive)
        assertFalse(engine.closed)
        val second = ScriptedEngine(talk)
        engines = { second }
        p.start()
        delay(100)
        assertEquals("nothing new starts beside it", 0, second.calls)
        gate.complete(Unit)
        pausing.join()
        assertTrue(engine.closed)
        assertFalse(engine.misused)
        eventually("done") { jobs(r.id)["speakers"] == "done" }
        assertFalse(second.misused)
    }

    @Test fun `stopping again and again never closes a model in use`() = runBlocking {
        val used = java.util.concurrent.CopyOnWriteArrayList<ScriptedEngine>()
        engines = { ScriptedEngine(talk, gateAt = used.size % 2, gate = CompletableDeferred(), stubborn = false).also { used += it } }
        val p = processor()
        val r = b.recording()
        repeat(60) { i ->
            p.transcribe(r.id, byUser = true)
            if (i % 3 != 0) delay((i % 7).toLong())
            if (i % 2 == 0) p.pause() else b.library.jobs.listOf(r.id).firstOrNull { it.active }?.let { p.cancel(it.id) }
        }
        p.pause()
        assertTrue("some did run", used.isNotEmpty())
        assertTrue(used.none { it.misused })
        assertTrue(used.all { it.closed })
    }

    @Test fun `a deleted recording is gone at once, even in a step that can't be stopped`() = runBlocking {
        val r = b.recording()
        val gate = CompletableDeferred<Unit>()
        val engine = ScriptedEngine(talk, gateAt = 1, gate = gate, stubborn = true)
        val p = processor(engine)
        p.arrived(r)
        engine.waiting.await()
        withTimeout(1_000) { p.cancelAll(r.id); b.library.delete(r.id, false) }
        assertNull(b.dao.recording(r.id))
        gate.complete(Unit)
        eventually("closed") { engine.closed }
        assertFalse(engine.misused)
        assertTrue(b.library.jobs.listOf(r.id).isEmpty())
        assertFalse(b.files.pcmFile(r.id).exists())
    }

    @Test fun `without a foreground service nothing is transcribed, and the recording says when it goes on`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(talk)
        engines = { engine }
        allowed = false
        val p = processor()
        p.arrived(r)
        eventually("held") { held == 1 }
        eventually("said on the recording") { b.library.jobs.listOf(r.id).single().let { it.state == JobRow.WAITING && it.stage == Processor.HELD } }
        assertEquals(0, engine.calls)
        assertNull(p.active.value)
        allowed = true
        p.start()
        eventually("done") { jobs(r.id)["speakers"] == "done" }
    }

    @Test fun `when Android takes the service away, work stops and goes on later`() = runBlocking {
        val r = b.recording()
        val engine = ScriptedEngine(talk, gateAt = 1, gate = CompletableDeferred())
        val p = processor(engine)
        p.arrived(r)
        engine.waiting.await()
        p.hold()
        assertTrue(engine.closed)
        assertEquals(JobRow.WAITING to Processor.HELD, b.library.jobs.listOf(r.id).single().let { it.state to it.stage })
        engines = { ScriptedEngine(talk) }
        p.start()
        eventually("done") { jobs(r.id)["speakers"] == "done" }
        assertEquals(2, lines(r.id).size)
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
