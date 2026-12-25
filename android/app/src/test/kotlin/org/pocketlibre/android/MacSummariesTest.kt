package org.pocketlibre.android

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.pocketlibre.android.ai.AtMac
import org.pocketlibre.android.ai.MacSummaries
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SummaryWire
import org.pocketlibre.android.desktop.DesktopSync
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.ui.detail.brief
import org.pocketlibre.android.ui.detail.describe
import org.pocketlibre.core.Companion
import org.pocketlibre.core.sync.LlmJob
import org.pocketlibre.core.sync.PairingInvite
import org.pocketlibre.core.text
import org.pocketlibre.core.transcript.Segment
import org.robolectric.RobolectricTestRunner

/** The phone's side of the model on the Mac: the real companion, with a stand-in for the model. */
@RunWith(RobolectricTestRunner::class)
class MacSummariesTest {
    @get:Rule val folder = TemporaryFolder()
    private val mac by lazy { Companion(folder.newFolder()) }
    private val b = Bench("prefs-mac-summaries")
    private val sync = DesktopSync(b.scope, b.library, b.files, b.prefs, findMac = { null }, retryMs = 50)
    private val summaries = MacSummaries(b.scope, b.library, b.prefs::hub, retryMs = 100)
    @After fun down() { sync.stop(); b.close(); mac.close() }

    private suspend fun pair(model: Boolean = true) {
        if (model) mac.installModel()
        sync.pair(PairingInvite.parse(mac.invite().text("qr"))!!.copy(hosts = listOf("127.0.0.1"))) {}
        eventually("connected") { sync.status.value.state == MacState.CONNECTED }
    }
    private suspend fun talk(vararg lines: String): Recording = b.recording().let { r ->
        val rev = b.library.beginTranscript(r.id)
        b.library.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> Segment(i * 2_000L, i * 2_000L + 1_500, t) }, JobRow("j" + r.id, r.id, "transcribe", "running", createdAt = 0))
        b.library.finishTranscript(r.id, rev, "en")
        b.dao.recording(r.id)!!
    }
    private fun at(r: Recording) = summaries.writing.value[r.id]
    private fun asked() = mac.home.resolve("llm/asked.jsonl").takeIf { it.exists() }?.readText().orEmpty()

    @Test fun `a summary and grounded to-dos arrive, and go back to the Mac's page`() = runBlocking {
        pair()
        val r = talk("We need plants", "TODO Call the nursery")
        assertTrue(sync.status.value.llm!!.installed)
        summaries.summarize(r.id)
        assertEquals(LlmJob.QUEUED, at(r)!!.state)
        eventually("written") { at(r) == null }
        val row = b.dao.summaryFlow(r.id).first()!!
        assertEquals("A summary of 2 lines.", row.recap)
        assertEquals("Test model", row.model)
        assertEquals(r.revision, row.revision)
        val action = SummaryWire.lines(row.actions).single()
        assertEquals("Call the nursery", action.text)
        assertEquals(b.dao.segments(r.id, r.revision)[1].id, action.segmentIds.single())
        assertTrue(brief(row, emptyList(), emptyMap(), false).onMac)
        eventually("on the page") { mac.recording(r.id)?.get("summary")?.toString()?.contains("Test model") == true }
    }

    @Test fun `a recording kept from Claude may still be summarised at home`() = runBlocking {
        pair()
        val r = talk("Nothing to do here")
        b.library.updateFlags(r.id) { it.copy(keepLocal = true) }
        summaries.summarize(r.id)
        eventually("written") { b.dao.summaryFlow(r.id).first() != null }
        assertEquals("[]", b.dao.summaryFlow(r.id).first()!!.actions)
    }

    @Test fun `several wait in line, and one that is stopped is forgotten on the Mac too`() = runBlocking {
        pair()
        val slow = talk("SLOW"); val next = talk("never mind"); val last = talk("last")
        listOf(slow, next, last).forEach { summaries.summarize(it.id); eventually("sent") { at(it)!!.steps > 0 || at(it)!!.ahead > 0 } }
        assertEquals(1, at(next)!!.ahead)
        summaries.stop(next.id)
        summaries.stop(slow.id)
        assertNull(at(slow))
        eventually("last one written") { b.dao.summaryFlow(last.id).first() != null }
        assertFalse("never mind" in asked())
        assertNull(b.dao.summaryFlow(slow.id).first())
        eventually("nothing left there") { mac.get("llm")["waiting"]!!.jsonPrimitive.int == 0 }
    }

    @Test fun `stopped and asked again right away, it is still written`() = runBlocking {
        pair()
        val r = talk("Hello")
        repeat(5) { summaries.summarize(r.id); summaries.stop(r.id) }
        summaries.summarize(r.id)
        eventually("done") { at(r) == null || at(r)!!.problem != null }
        assertNull(at(r))
        assertNotNull(b.dao.summaryFlow(r.id).first())
    }

    @Test fun `a Mac that starts again gets the transcript again`() = runBlocking {
        pair()
        val r = talk("SLOW")
        summaries.summarize(r.id)
        eventually("being written") { "SLOW" in asked() }
        mac.stop(); mac.start()
        eventually("asked again") { asked().split("\"argv\"").size == 3 }
        summaries.stop(r.id)
        eventually("stopped there") { mac.get("llm").text("state") != "busy" }
    }

    @Test fun `what goes wrong is said, and can be tried again`() = runBlocking {
        pair(model = false)
        assertFalse(sync.status.value.llm!!.installed)
        val r = talk("TODO Call")
        summaries.summarize(r.id)
        eventually("refused") { at(r)?.problem != null }
        assertEquals("The offline model isn't set up on this Mac.", at(r)!!.problem)
        mac.installModel()
        summaries.summarize(r.id)
        eventually("written") { b.dao.summaryFlow(r.id).first() != null }
        mac.stop()
        summaries.summarize(r.id)
        eventually("away") { at(r)?.problem != null }
        assertTrue("out of reach" in at(r)!!.problem!!)
        summaries.dismiss(r.id)
        assertNull(at(r))
        assertNotNull("the old one stays", b.dao.summaryFlow(r.id).first())
    }

    @Test fun `deleted meanwhile, nothing is left behind`() = runBlocking {
        pair()
        val r = talk("Hello")
        b.library.delete(r.id, false)
        summaries.summarize(r.id)
        eventually("over") { at(r) == null }
        assertNull(b.dao.summaryFlow(r.id).first())
    }

    @Test fun `the line on the screen follows the queue`() {
        assertEquals("Waiting for your Mac", describe(AtMac()))
        assertEquals("Your Mac has one more to finish first", describe(AtMac(ahead = 1)))
        assertEquals("Your Mac is getting ready", describe(AtMac(LlmJob.LOADING)))
        assertEquals("Your Mac is writing", describe(AtMac(LlmJob.WRITING, step = 1, steps = 2)))
        assertEquals("Your Mac is writing, part 3 of 5", describe(AtMac(LlmJob.WRITING, step = 2, steps = 5)))
    }
}
