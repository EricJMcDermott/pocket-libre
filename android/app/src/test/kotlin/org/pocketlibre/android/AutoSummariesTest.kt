package org.pocketlibre.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.ai.AutoSummaries
import org.pocketlibre.android.ai.MacSummaries
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SummaryRow
import org.pocketlibre.android.desktop.DesktopSync
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.jobs.Processor
import org.pocketlibre.core.Companion
import org.pocketlibre.core.ai.AnthropicClient
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.PairingInvite
import org.pocketlibre.core.text
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.Span
import org.pocketlibre.core.transcript.SpeakerTurn
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** New transcripts go to the Mac by themselves: the real companion, with a stand-in for the model. */
@RunWith(RobolectricTestRunner::class)
class AutoSummariesTest {
    @get:Rule val folder = TemporaryFolder()
    private val mac by lazy { Companion(folder.newFolder()) }
    private val anthropic = MockWebServer()
    private val b = Bench("prefs-auto-summaries")
    private val sync = DesktopSync(b.scope, b.library, b.files, b.prefs, findMac = { null }, retryMs = 50)
    private val claude by lazy { Assistant(b.scope, b.library, b.prefs, AnthropicClient(anthropic.url("/"), readTimeoutSeconds = 2)) }
    private val summaries: MacSummaries = MacSummaries(b.scope, b.library, b.prefs::hub, retryMs = 20, onSettled = { auto.settled(it) })
    private val auto: AutoSummaries by lazy { AutoSummaries(b.scope, b.library, b.prefs, summaries, sync.status, claude.summarizing, laterMs = 100, status = {
        if (summaries.writing.value.values.any { at -> at.problem != null }) {
            gate?.let { held ->
                held.complete(Unit)
                release.await()
            }
            if (misses.getAndUpdate { n -> maxOf(0, n - 1) } > 0) throw HubException(HubException.Kind.UNREACHABLE, "A hiccup.")
        }
        HubClient(it).status().llm
    }) }
    @Volatile private var gate: CompletableDeferred<Unit>? = null
    private val release = CompletableDeferred<Unit>()
    /** How many questions for the Mac's state get no answer once something has failed. */
    private val misses = AtomicInteger()
    @After fun down() { sync.stop(); b.close(); mac.close(); anthropic.close() }

    private suspend fun pair(on: Boolean = true, model: Boolean = true) {
        anthropic.start()
        if (model) mac.installModel()
        sync.pair(PairingInvite.parse(mac.invite().text("qr"))!!.copy(hosts = listOf("127.0.0.1"))) {}
        connected()
        b.prefs.update { it.copy(macAuto = on) }
        auto.look()
    }
    private suspend fun connected() = eventually("connected") { sync.status.value.state == MacState.CONNECTED }
    private suspend fun away() { mac.stop(); eventually("noticed") { sync.status.value.state != MacState.CONNECTED } }

    private suspend fun written(vararg lines: String): Recording = b.recording().let { r ->
        val rev = b.library.beginTranscript(r.id)
        b.library.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> Segment(i * 2_000L, i * 2_000L + 1_500, t) }, JobRow("j" + r.id, r.id, "transcribe", "done", createdAt = 0))
        b.library.finishTranscript(r.id, rev, "en")
        b.dao.recording(r.id)!!
    }
    /** What the processor does at the end of a transcript, for words that steer the stand-in. */
    private suspend fun talk(vararg lines: String) = written(*lines).also { auto.transcribed(it.id); auto.look() }
    private suspend fun summary(r: Recording) = b.dao.summary(r.id)
    private fun queue() = b.prefs.settings.value.macQueue
    private fun at(r: Recording) = summaries.writing.value[r.id]
    private fun asked() = mac.home.resolve("llm/asked.jsonl").takeIf { it.exists() }?.readLines().orEmpty()
    /** Every summary is one request with the transcript in it, and the to-dos another. */
    private fun asked(words: String) = asked().count { words in it && "response_format" !in it }
    private fun starts() = asked().count { "\"argv\"" in it }

    @Test fun `the switch and what waits outlive the app, and switching off forgets what waits`() {
        fun again() = Prefs(object : android.content.ContextWrapper(b.context) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("prefs-auto-summaries", mode)
        }, b.vault).settings.value
        assertFalse("off unless wanted", again().macAuto)
        b.prefs.update { it.copy(macAuto = true) }
        b.prefs.update { it.copy(macQueue = listOf("a", "b")) }
        assertTrue(again().macAuto)
        assertEquals(listOf("a", "b"), again().macQueue)
        b.prefs.update { it.copy(macAuto = false) }
        assertFalse(again().macAuto)
        b.prefs.update { it.copy(macAuto = true) }
        assertEquals(emptyList<String>(), again().macQueue)
    }

    @Test fun `a recording is summarised once it is transcribed and the speakers are known`() = runBlocking {
        pair()
        val engine = ScriptedEngine(listOf(Span(1_000, 20_000), Span(30_000, 50_000)))
        val processor = Processor(
            b.scope, b.library, b.files, b.prefs, SilentDecoder(60_000), { engine }, FixedVoices(listOf(SpeakerTurn(0, 25_000, 0), SpeakerTurn(25_000, 60_000, 1))), { null },
            onTranscribed = { auto.transcribed(it) }, onEnded = { auto.look() }, retryWaitMs = 20,
        )
        val r = b.recording()
        processor.arrived(r)
        eventually("written") { summary(r) != null }
        assertEquals("A summary of 2 lines.", summary(r)!!.recap)
        assertTrue("with the speakers", asked().any { "Speaker 2 | de sentence 1" in it })
        assertEquals(1, asked("de sentence 1"))
        eventually("nothing waits") { queue().isEmpty() }
        eventually("nothing shown") { at(r) == null }
    }

    @Test fun `away from the Mac nothing is shown, and all of it is caught up once`() = runBlocking {
        pair()
        away()
        val all = listOf(talk("first one"), talk("second one"), talk("third one", "TODO Call the nursery"))
        delay(500)
        assertEquals(all.map { it.id }, queue())
        assertTrue("no errors", summaries.writing.value.isEmpty())
        mac.start()
        eventually("caught up") { all.all { summary(it) != null } }
        assertTrue("Call the nursery" in summary(all[2])!!.actions)
        connected(); auto.look()
        away(); mac.start(); connected()
        delay(300)
        for (words in listOf("first one", "second one", "third one")) assertEquals(words, 1, asked(words))
        assertTrue(queue().isEmpty())
    }

    @Test fun `a Mac that goes away in the middle is asked again without a word`() = runBlocking {
        pair()
        val r = talk("SLOW")
        eventually("being written") { asked("SLOW") == 1 }
        away()
        eventually("given up for now") { at(r) == null }
        assertEquals(listOf(r.id), queue())
        mac.start()
        eventually("asked again") { asked("SLOW") == 2 }
        assertEquals(listOf(r.id), queue())
    }

    @Test fun `without the app open, the Mac is asked directly`() = runBlocking {
        pair()
        sync.stop()
        val r = talk("in the background")
        eventually("written") { summary(r) != null }
    }

    @Test fun `what has a summary is left alone, and one written meanwhile stays`() = runBlocking {
        pair()
        val done = written("has one already")
        b.library.saveSummary(SummaryRow("s1", done.id, done.revision, "claude", 1, "By Claude", "[]", "[]", "[]"))
        auto.transcribed(done.id); auto.transcribed(done.id); auto.look()
        eventually("dropped") { queue().isEmpty() }
        assertEquals("By Claude", summary(done)!!.recap)
        assertEquals(0, asked("has one already"))

        val row = SummaryRow("s2", done.id, done.revision, "Test model", 2, "By the Mac", "[]", "[]", "[]")
        b.library.saveSummary(row, onlyFirst = true)
        assertEquals("By Claude", summary(done)!!.recap)
        b.library.saveSummary(row)
        assertEquals("asked for by hand, it is replaced", "By the Mac", summary(done)!!.recap)
    }

    @Test fun `a recording kept from Claude is summarised at home, a deleted one isn't`() = runBlocking {
        pair()
        away()
        val kept = talk("stays at home"); val gone = talk("thrown away")
        b.library.updateFlags(kept.id) { it.copy(keepLocal = true) }
        b.library.delete(gone.id, false)
        mac.start()
        eventually("written") { summary(kept) != null }
        eventually("nothing waits") { queue().isEmpty() }
        assertEquals(0, asked("thrown away"))
        assertEquals(0, anthropic.requestCount)
    }

    @Test fun `the Mac has one at a time, so somebody who asks is next`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val second = talk("second in line"); val third = talk("third in line")
        eventually("being written") { asked("SLOW") == 1 }
        val mine = written("by hand")
        summaries.summarize(mine.id)
        eventually("next") { at(mine)?.ahead == 1 }
        assertNull(at(second)); assertNull(at(third))
        summaries.stop(slow.id)
        eventually("all written") { summary(mine) != null && summary(second) != null && summary(third) != null }
        assertNull("stopped here, it isn't started again", summary(slow))
        assertEquals(1, asked("SLOW"))
        val order = asked().filter { "response_format" !in it }.joinToString("\n")
        assertTrue(order.indexOf("by hand") < order.indexOf("third in line"))
    }

    @Test fun `stopping the model on the Mac doesn't load it again right away`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("later then")
        eventually("being written") { asked("SLOW") == 1 }
        mac.post("llm", """{"action":"stop"}""")
        eventually("said on the recording") { at(slow)?.problem != null }
        delay(500)
        assertEquals(1, starts())
        assertEquals(listOf(next.id), queue())
        auto.look()
        eventually("with the next reason") { summary(next) != null }
        assertEquals("not by itself", 1, asked("SLOW"))
    }

    @Test fun `a stopped model stays stopped if the Mac doesn't answer at first`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("later then")
        eventually("being written") { asked("SLOW") == 1 }
        misses.set(2)
        mac.post("llm", """{"action":"stop"}""")
        eventually("said on the recording") { at(slow)?.problem != null }
        eventually("asked until it answered") { misses.get() == 0 }
        delay(700)
        assertEquals(1, starts())
        assertEquals(listOf(next.id), queue())
        auto.look()
        eventually("with the next reason") { summary(next) != null }
    }

    @Test fun `a model that is still loaded goes on, even if the Mac doesn't answer at first`() = runBlocking {
        pair()
        misses.set(2)
        val bad = talk("GARBAGE"); val next = talk("fine again")
        eventually("failed") { at(bad)?.problem != null }
        eventually("goes on") { summary(next) != null }
        assertEquals(0, misses.get())
    }

    @Test fun `without the app open, a model that is still loaded goes on even if the Mac doesn't answer at first`() = runBlocking {
        pair()
        sync.stop()
        misses.set(2)
        val bad = talk("GARBAGE"); val next = talk("fine in the background")
        eventually("failed") { at(bad)?.problem != null }
        eventually("goes on in the background") { summary(next) != null }
        assertEquals(0, misses.get())
    }

    @Test fun `without the app open, unloading an idle model while asking again doesn't hold up the queue`() = runBlocking {
        pair()
        mac.home.resolve("llm/config.json").run { writeText(readText().replace("{", """{"idleSeconds":1,""")) }
        sync.stop()
        val held = CompletableDeferred<Unit>()
        gate = held
        misses.set(1)
        val bad = talk("GARBAGE"); val next = talk("fine after unloading")
        eventually("asking about the model") { held.isCompleted }
        assertNotNull(at(bad)?.problem)
        eventually("unloaded when idle") { mac.get("llm").text("state") == "stopped" }
        release.complete(Unit)
        eventually("goes on after unloading") { summary(next) != null }
        assertEquals(0, misses.get())
        assertEquals(1, asked("GARBAGE"))
    }

    @Test fun `without the app open, a stopped model stays stopped if the Mac doesn't answer at first`() = runBlocking {
        pair()
        sync.stop()
        val slow = talk("SLOW"); val next = talk("later in the background")
        eventually("being written") { asked("SLOW") == 1 }
        misses.set(2)
        mac.post("llm", """{"action":"stop"}""")
        eventually("asked until it answered") { misses.get() == 0 }
        delay(700)
        assertEquals(1, starts())
        assertEquals(listOf(next.id), queue())
        assertNull(summary(slow))
    }

    @Test fun `the Mac coming back while its model is asked about goes on with what waited`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("after reconnecting during the question")
        eventually("being written") { asked("SLOW") == 1 }
        val held = CompletableDeferred<Unit>()
        gate = held
        misses.set(1)
        mac.post("llm", """{"action":"stop"}""")
        eventually("asking about the model") { held.isCompleted }
        assertNotNull(at(slow)?.problem)
        sync.stop()
        delay(300)
        sync.start()
        connected()
        delay(300)
        release.complete(Unit)
        eventually("written after reconnecting") { summary(next) != null }
        assertEquals(1, asked("SLOW"))
    }

    @Test fun `the Mac coming back goes on with what waited after its model was stopped`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("after reconnecting")
        eventually("being written") { asked("SLOW") == 1 }
        mac.post("llm", """{"action":"stop"}""")
        eventually("said on the recording") { at(slow)?.problem != null }
        delay(500)
        assertEquals(listOf(next.id), queue())
        assertNull(summary(next))
        away()
        delay(300)
        assertEquals(listOf(next.id), queue())
        mac.start()
        eventually("written after reconnecting") { summary(next) != null }
        eventually("nothing waits") { queue().isEmpty() }
        assertEquals(1, asked("SLOW"))
    }

    @Test fun `a summary the phone couldn't save says so once and holds up nobody`() = runBlocking {
        anthropic.start()
        mac.installModel()
        // Unloaded as soon as it has nothing to do, which must not look like somebody stopped it.
        mac.home.resolve("llm/config.json").run { writeText(readText().replace("{", """{"idleSeconds":0,""")) }
        sync.pair(PairingInvite.parse(mac.invite().text("qr"))!!.copy(hosts = listOf("127.0.0.1"))) {}
        connected()
        b.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_summary BEFORE INSERT ON summary BEGIN SELECT RAISE(ABORT, 'cannot save'); END")
        val errors = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(b.scope.coroutineContext + CoroutineExceptionHandler { _, e -> errors += e })
        lateinit var automatic: AutoSummaries
        val writer = MacSummaries(scope, b.library, b.prefs::hub, retryMs = 20, onSettled = { automatic.settled(it) })
        automatic = AutoSummaries(scope, b.library, b.prefs, writer, sync.status, claude.summarizing, laterMs = 300)
        b.prefs.update { it.copy(macAuto = true) }
        val r = written("no room"); val next = written("the one behind it")
        automatic.transcribed(r.id); automatic.transcribed(next.id); automatic.look()
        eventually("both said") { listOf(r, next).all { writer.writing.value[it.id]?.problem != null } }
        eventually("nothing waits") { queue().isEmpty() }
        delay(700)
        assertEquals("in the crash log, and not again and again", 2, errors.size)
        assertNull(summary(r))

        b.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_summary")
        writer.summarize(r.id)
        eventually("saved by hand") { summary(r) != null }
        eventually("nothing shown") { writer.writing.value[r.id] == null }
    }

    @Test fun `it waits until the model is set up`() = runBlocking {
        pair(model = false)
        val r = talk("patience")
        delay(300)
        assertNull(at(r))
        assertEquals(listOf(r.id), queue())
        mac.installModel()
        auto.look()
        eventually("written") { summary(r) != null }
    }

    @Test fun `off, nothing is sent, and both ways by hand still work`() = runBlocking {
        pair(on = false)
        val r = talk("only when asked"); val other = talk("for Claude")
        delay(300)
        assertTrue(asked().isEmpty() && queue().isEmpty() && summaries.writing.value.isEmpty())
        summaries.summarize(r.id)
        eventually("on the Mac") { summary(r)?.model == "Test model" }

        b.prefs.setAiKey("made-up-key")
        val text = """{\"recap\":\"From Claude\",\"decisions\":[],\"questions\":[],\"actions\":[]}"""
        anthropic.enqueue(MockResponse.Builder().addHeader("content-type", "text/event-stream").body(
            listOf("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"$text"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""")
                .joinToString("") { "event: x\ndata: $it\n\n" },
        ).build())
        claude.summarize(claude.planSummary(other.id))
        eventually("by Claude") { summary(other) != null }
        assertEquals(0, asked("for Claude"))
    }

    @Test fun `switching off stops what runs here and there, and what was missed stays missed`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("not any more")
        eventually("being written") { asked("SLOW") == 1 }
        b.prefs.update { it.copy(macAuto = false) }
        eventually("stopped there") { mac.get("llm").text("state") != "busy" }
        assertTrue(summaries.writing.value.isEmpty() && queue().isEmpty())
        val off = talk("while it was off")
        b.prefs.update { it.copy(macAuto = true) }
        val new = talk("on again")
        eventually("the new one") { summary(new) != null }
        assertNull(summary(slow)); assertNull(summary(next)); assertNull(summary(off))
    }

    @Test fun `disconnecting switches it off`() = runBlocking {
        pair()
        away()
        talk("never sent")
        sync.unpair()
        assertFalse(b.prefs.settings.value.macAuto)
        assertTrue(queue().isEmpty())
    }
}
