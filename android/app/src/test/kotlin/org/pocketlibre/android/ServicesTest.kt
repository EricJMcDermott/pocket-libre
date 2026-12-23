package org.pocketlibre.android

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.jobs.Processor
import org.pocketlibre.android.jobs.QuietService
import org.pocketlibre.android.jobs.RecorderService
import org.pocketlibre.android.jobs.TranscriptionService
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** What happens when Android does and doesn't let the app work in the background. */
@RunWith(RobolectricTestRunner::class)
@Config(application = PocketApp::class)
class ServicesTest {
    private val app = ApplicationProvider.getApplicationContext<PocketApp>()
    private val running = mutableListOf<ServiceController<*>>()
    private fun <T : QuietService> service(c: Class<T>): ServiceController<T> = Robolectric.buildService(c).create().also { running += it }
    @After fun close() = running.forEach { runCatching { it.destroy() } }

    private val refusal = ForegroundServiceStartNotAllowedException("Time limit already exhausted")

    /** An Android that refuses to start the service at all. */
    private val strict = object : android.content.ContextWrapper(app) {
        override fun startForegroundService(service: Intent?) = throw refusal
    }

    private fun queued() = runBlocking {
        app.graph.library.add(org.pocketlibre.android.data.Recording("r1", "Talk", true, 1, 1, 60_000, "r1.mp3", 10, "sha", "audio/mpeg", "file", "talk.mp3"))
        app.graph.library.jobs.upsert(JobRow("j", "r1", JobRow.TRANSCRIBE, JobRow.QUEUED, createdAt = 0))
    }
    private fun job() = runBlocking { app.graph.library.jobs.listOf("r1").single() }

    @Test fun `a refused start is reported, unless the service is there already`() {
        assertTrue(QuietService.start(app, TranscriptionService::class.java))
        assertFalse(QuietService.start(strict, TranscriptionService::class.java))
        val s = service(TranscriptionService::class.java).startCommand(0, 1)
        assertTrue("it is shown, so work may go on", QuietService.start(strict, TranscriptionService::class.java))
        assertFalse("the other one isn't", QuietService.start(strict, RecorderService::class.java))
        s.destroy()
        assertFalse("nor this one any more", QuietService.start(strict, TranscriptionService::class.java))
    }

    @Test fun `transcription waits when its service may not be shown`() {
        queued()
        val s = service(TranscriptionService::class.java)
        shadowOf(s.get()).setThrowInStartForeground(refusal)
        s.startCommand(0, 1)
        assertTrue(shadowOf(s.get()).isStoppedBySelf)
        runBlocking { eventually("put off") { job().let { it.state == JobRow.WAITING && it.stage == Processor.HELD } } }
        assertFalse(QuietService.start(strict, TranscriptionService::class.java))
    }

    @Test fun `a second start that is refused doesn't end what is shown`() {
        queued()
        val s = service(TranscriptionService::class.java).startCommand(0, 1)
        shadowOf(s.get()).setThrowInStartForeground(refusal)
        s.startCommand(0, 2)
        assertFalse(shadowOf(s.get()).isStoppedBySelf)
        Thread.sleep(200)
        assertEquals(JobRow.QUEUED, job().state)
    }

    @Test fun `after six hours transcription waits as well`() {
        queued()
        val s = service(TranscriptionService::class.java).startCommand(0, 1)
        s.get().onTimeout(1, 0)
        assertTrue(shadowOf(s.get()).isStoppedBySelf)
        runBlocking { eventually("put off") { job().stage == Processor.HELD } }
    }

    @Test fun `the recorder's service refuses quietly when nothing is going on`() {
        val s = service(RecorderService::class.java)
        shadowOf(s.get()).setThrowInStartForeground(refusal)
        s.startCommand(0, 1)
        assertTrue(shadowOf(s.get()).isStoppedBySelf)
        assertNull(app.graph.recorder.state.value.trouble)
    }
}
