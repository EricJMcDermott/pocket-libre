package org.pocketlibre.android

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.data.ChatMessage
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SummaryWire
import org.pocketlibre.core.ai.AiFailure
import org.pocketlibre.core.ai.AnthropicClient
import org.pocketlibre.core.transcript.Segment
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Against a pretend Anthropic; the key is made up and nothing goes out. */
@RunWith(RobolectricTestRunner::class)
class AssistantTest {
    private val b = Bench()
    private val server = MockWebServer()
    private val ai by lazy { Assistant(b.scope, b.library, b.prefs, AnthropicClient(server.url("/"), readTimeoutSeconds = 2), budgetChars = 2_000) }

    @Before fun up() { server.start(); b.prefs.setAiKey("made-up-key") }
    @After fun down() { server.close(); b.close() }

    private fun events(vararg e: String) = MockResponse.Builder().addHeader("content-type", "text/event-stream").body(e.joinToString("") { "event: x\ndata: $it\n\n" })
    private fun text(t: String) = """{"type":"content_block_delta","delta":{"type":"text_delta","text":"${t.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}"}}"""
    private val end = arrayOf("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5}}""", """{"type":"message_stop"}""")

    private suspend fun talk(vararg lines: String, title: String = "Talk"): Recording {
        val r = b.recording(title = title)
        val rev = b.library.beginTranscript(r.id)
        b.library.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> Segment(i * 2_000L, i * 2_000L + 1_500, t) }, JobRow("j" + r.id, r.id, "transcribe", "running", createdAt = 0))
        b.library.finishTranscript(r.id, rev, "de")
        b.library.setNote(r.id, "PRIVATE NOTE")
        return b.dao.recording(r.id)!!
    }
    private suspend fun ask(r: Recording, q: String = "Bis wann?") {
        val thread = ai.thread(listOf(r.id))
        ai.ask(thread, ai.planAsk(listOf(r.id), q, thread))
        eventually("answered") { !ai.answering.value.running }
    }
    private suspend fun said(r: Recording) = b.dao.messages(ai.thread(listOf(r.id)).id)

    @Test fun `an answer is kept with references that exist`() = runBlocking {
        val r = talk("Die Lieferung kommt am Neunten.", "Gut.")
        server.enqueue(events(text("Am Neunten [s1]. "), text("Sicher [s99]."), *end).build())
        ask(r)
        val (q, a) = said(r)
        assertEquals("Bis wann?", q.text)
        assertEquals(ChatMessage.COMPLETE, a.status)
        val segment = b.dao.segments(r.id, 1).first()
        assertEquals("s1\t${r.id}\t${segment.id}\t0", a.sources)
        val body = server.takeRequest().body!!.utf8()
        assertTrue("Neunten" in body)
        assertFalse("notes stay here", "PRIVATE" in body)
        assertFalse("so do real ids, and there is no audio", r.id in body || segment.id in body || "audio" in body)
    }

    @Test fun `a recording kept on the phone is never sent`() = runBlocking {
        val r = talk("geheim"); val open = talk("offen", title = "Other")
        b.library.updateFlags(r.id) { it.copy(keepLocal = true) }
        assertTrue(ai.planAsk(listOf(r.id), "?").empty)
        val both = ai.planAsk(listOf(r.id, open.id), "?")
        assertEquals(listOf(r.id), both.kept.map { it.id })
        assertFalse("geheim" in both.preview)
        // Marked after the plan was made, before it was sent.
        b.library.updateFlags(open.id) { it.copy(keepLocal = true) }
        ai.ask(ai.thread(listOf(open.id)), both)
        eventually("stopped") { ai.answering.value.failure != null }
        ai.summarize(both)
        eventually("stopped") { ai.summarizing.value.failure != null }
        assertEquals(0, server.requestCount)
    }

    @Test fun `failures are explained and never repeated by themselves`() = runBlocking {
        val r = talk("Hallo zusammen")
        server.enqueue(MockResponse.Builder().code(429).addHeader("retry-after", "20").body("""{"type":"error","error":{"type":"rate_limit_error","message":"x"}}""").build())
        ask(r)
        assertEquals("Too many requests just now. Try again in 20 seconds.", Assistant.explain(ai.answering.value.failure!!))
        assertEquals(1, server.requestCount)
        assertEquals("the question stays", 1, said(r).size)
        server.enqueue(events(text("Hallo."), *end).build())
        ai.ask(ai.thread(listOf(r.id)), ai.answering.value.failedPlan!!, repeat = true)
        eventually("answered") { !ai.answering.value.running }
        assertEquals("asked once, answered once", listOf(true, false), said(r).map { it.fromUser })
        server.enqueue(MockResponse.Builder().code(401).body("""{"type":"error","error":{"type":"authentication_error","message":"x"}}""").build())
        ask(r)
        assertEquals(AiFailure.BAD_KEY, ai.answering.value.failure!!.failure)
    }

    @Test fun `half an answer is marked as such`() = runBlocking {
        val r = talk("Hallo zusammen")
        server.enqueue(events(text("Es wurde")).build())
        ask(r)
        assertEquals(ChatMessage.INTERRUPTED, said(r).last().status)
        assertNull("nothing to pay twice for", ai.answering.value.failedPlan)
    }

    @Test fun `stop ends the request and keeps what came`() = runBlocking {
        val r = talk("Hallo zusammen")
        val stopped = CountDownLatch(1)
        server.enqueue(MockResponse.Builder().addHeader("content-type", "text/event-stream").body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("event: x\ndata: ${text("Es wurde vereinbart")}\n\n").flush()
                stopped.await(10, TimeUnit.SECONDS)
            }
        }).build())
        val thread = ai.thread(listOf(r.id))
        ai.ask(thread, ai.planAsk(listOf(r.id), "Was?", thread))
        eventually("first words") { ai.answering.value.text.isNotEmpty() }
        ai.stopAnswer()
        eventually("stopped") { !ai.answering.value.running }
        stopped.countDown()
        assertEquals("Es wurde vereinbart" to ChatMessage.INTERRUPTED, said(r).last().let { it.text to it.status })
        assertNull(ai.answering.value.failure)
    }

    @Test fun `a stopped summary leaves no error`() = runBlocking {
        val r = talk("Hallo zusammen")
        server.enqueue(MockResponse.Builder().headersDelay(5, TimeUnit.SECONDS).build())
        ai.summarize(ai.planSummary(r.id))
        eventually("sent") { server.requestCount == 1 }
        ai.stopSummary()
        eventually("stopped") { !ai.summarizing.value.running }
        kotlinx.coroutines.delay(200)
        assertNull(ai.summarizing.value.failure)
        assertNull(b.dao.summary(r.id))
    }

    @Test fun `a long recording is summarised in parts, a summary never touches the notes`() = runBlocking {
        val r = talk(*Array(60) { "Zeile $it über den Zaun und die Hecke im Garten." })
        val plan = ai.planSummary(r.id)
        assertTrue(plan.requests.size > 1)
        assertEquals("nothing is left out", 60, plan.passages.size)
        repeat(plan.requests.size) { server.enqueue(events(text("- Teil $it [s1]"), *end).build()) }
        server.enqueue(events(text("""{"recap":"Es ging um den Garten.","decisions":[{"text":"Hecke pflanzen","sources":["s2","s999"]}],"questions":[],"actions":[{"text":"Anrufen","sources":["s3"]}]}"""), *end).build())
        ai.summarize(plan)
        eventually("done") { b.dao.summary(r.id) != null && !ai.summarizing.value.running }
        val s = b.dao.summary(r.id)!!
        assertEquals("Es ging um den Garten.", s.recap)
        assertEquals(listOf(b.dao.segments(r.id, 1)[1].id), SummaryWire.lines(s.decisions).single().segmentIds)
        assertEquals("PRIVATE NOTE", b.dao.recording(r.id)!!.note)
        assertTrue("a suggestion is not a task until taken", b.dao.allTasks().isEmpty())
    }

    @Test fun `a question about much text sends only passages that fit`() = runBlocking {
        val r = talk(*Array(80) { if (it == 40) "Der Wasserhahn kostet neunzig Euro." else "Zeile $it über ganz andere Dinge im Haus." })
        val plan = ai.planAsk(listOf(r.id), "Was kostet der Wasserhahn?")
        assertTrue(plan.excerptsOnly)
        assertTrue("neunzig" in plan.preview)
        assertTrue(plan.passages.size < 80)
    }
}
