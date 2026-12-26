package org.pocketlibre.android.jobs

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.pocketlibre.android.asr.AudioDecoder
import org.pocketlibre.android.asr.SpeechEngine
import org.pocketlibre.android.asr.Transcriber
import org.pocketlibre.android.asr.TranscriptSink
import org.pocketlibre.android.asr.VoiceSeparator
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.data.Recording
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.SpeakerAssigner
import org.pocketlibre.core.transcript.SpokenSegment
import java.io.File
import java.io.IOException

/** Says why heavy work should wait right now, or null when it needn't. */
fun interface Conditions {
    fun reasonToWait(byUser: Boolean): String?
}

/** Opens the model for a job; closing the engine frees its memory. */
fun interface EngineFactory {
    fun open(): SpeechEngine
}

/**
 * Works through the job table, one heavy job at a time.
 *
 * The table is the truth: after the process dies, [start] picks up where the
 * last saved checkpoint left off.
 */
class Processor(
    private val scope: CoroutineScope,
    private val library: Library,
    private val files: AudioStore,
    private val prefs: Prefs,
    private val decoder: AudioDecoder,
    private val engines: EngineFactory,
    private val voices: VoiceSeparator,
    private val conditions: Conditions,
    /** Asks for a foreground service so Android keeps the process while there is work. False when Android won't have it. */
    private val keepAlive: () -> Boolean = { true },
    /** Work was put off because it may not go on without that service. */
    private val onHeld: () -> Unit = {},
    /** There is a new transcript with words in it. The speakers may still follow. */
    private val onTranscribed: (recordingId: String) -> Unit = {},
    /** A job is over, whichever way it ended. */
    private val onEnded: () -> Unit = {},
    private val preferredLanguages: () -> List<String> = { listOf("de", "it", "en") },
    private val retryWaitMs: Long = 15_000,
) {
    private val dao = library.jobs
    private var loop: Job? = null
    private var current: Pair<String, Job>? = null
    @Volatile private var engine: SpeechEngine? = null
    private val working = MutableStateFlow<JobRow?>(null)
    val active: StateFlow<JobRow?> = working.asStateFlow()
    private val waveforms = Mutex()
    /** Held by the loop until everything it started has ended and the model is closed, so there is never a second one. */
    private val turn = Mutex()

    @Synchronized
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch(Dispatchers.Default) { run() }
    }

    private suspend fun run() {
        val finished = turn.withLock {
            try {
                dao.requeueInterrupted()
                dao.wake()
                work()
            } finally {
                withContext(NonCancellable) {
                    dao.requeueInterrupted()
                    working.value = null
                    releaseEngine()
                }
            }
        }
        val own = currentCoroutineContext().job
        synchronized(this) { if (loop === own) loop = null }
        // Something may have been queued while the engine was closing.
        if (finished && dao.next() != null) start()
    }

    /** False when there is work left that may not be done now. */
    private suspend fun work(): Boolean {
        while (true) {
            val job = dao.next() ?: return true
            if (!keepAlive()) {
                dao.putOff(HELD)
                onHeld()
                return false
            }
            val reason = conditions.reasonToWait(job.byUser)
            if (reason != null) {
                val waiting = job.copy(state = JobRow.WAITING, stage = reason)
                dao.upsert(waiting)
                working.value = waiting
                delay(retryWaitMs)
                dao.wake()
                continue
            }
            execute(job.copy(state = JobRow.RUNNING, attempts = job.attempts + 1, error = null))
        }
    }

    private suspend fun execute(job: JobRow) {
        dao.upsert(job)
        working.value = job
        val work = scope.launch(Dispatchers.Default) {
            try {
                when (job.kind) {
                    JobRow.TRANSCRIBE -> transcribe(job)
                    JobRow.SPEAKERS -> speakers(job)
                }
                finish(job.id, JobRow.DONE, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "${job.kind} failed", e)
                finish(job.id, JobRow.FAILED, explain(e))
            }
        }
        synchronized(this) { current = job.id to work }
        try {
            work.join()
        } finally {
            // Stopped from outside: what is running still uses the model, so it has to end first.
            if (!work.isCompleted) withContext(NonCancellable) { stopIfRunning(job.id) }
            synchronized(this) { current = null }
        }
        if (library.dao.recording(job.recordingId) == null) files.pcmFile(job.recordingId).delete()
    }

    private suspend fun finish(id: String, state: String, error: String?) {
        val job = dao.job(id) ?: return
        dao.upsert(job.copy(state = state, error = error, stage = "", progress = if (state == JobRow.DONE) 1f else job.progress))
        if (state != JobRow.FAILED && dao.listOf(job.recordingId).none { it.active }) files.pcmFile(job.recordingId).delete()
        onEnded()
    }

    private fun explain(e: Throwable): String = when {
        e is ImportException -> e.message!!
        e is OutOfMemoryError -> "This phone ran out of memory. Close other apps, then try again."
        files.freeBytes() < AudioStore.RESERVE -> "There isn't enough free space on this phone."
        e is IOException && e.message?.contains("model") == true -> "The speech model couldn't be opened."
        else -> "This didn't work. The recording itself is safe."
    }

    // ---- Asking for work ----

    /** Queues what the settings ask for, for a recording that just arrived. */
    suspend fun arrived(recording: Recording) {
        if (recording.autoTranscribe ?: prefs.settings.value.transcribe) transcribe(recording.id, byUser = false)
        else scope.launch(Dispatchers.Default) { runCatching { peaks(recording.id) } }
    }

    suspend fun transcribe(recordingId: String, byUser: Boolean) {
        if (dao.listOf(recordingId).any { it.kind == JobRow.TRANSCRIBE && it.active }) return
        dao.clearFinished(recordingId, JobRow.TRANSCRIBE)
        enqueue(recordingId, JobRow.TRANSCRIBE, byUser)
    }

    suspend fun identifySpeakers(recordingId: String, byUser: Boolean) {
        if (dao.listOf(recordingId).any { it.kind == JobRow.SPEAKERS && it.active }) return
        dao.clearFinished(recordingId, JobRow.SPEAKERS)
        enqueue(recordingId, JobRow.SPEAKERS, byUser)
    }

    private suspend fun enqueue(recordingId: String, kind: String, byUser: Boolean) {
        dao.upsert(JobRow(Library.newId(), recordingId, kind, JobRow.QUEUED, createdAt = System.currentTimeMillis(), byUser = byUser))
        start()
    }

    /** Continues a failed job from its checkpoint. */
    suspend fun retry(jobId: String) {
        val job = dao.job(jobId) ?: return
        dao.upsert(job.copy(state = JobRow.QUEUED, error = null, byUser = true))
        start()
    }

    suspend fun cancel(jobId: String) {
        val job = dao.job(jobId) ?: return
        dao.upsert(job.copy(state = JobRow.CANCELLED, stage = "", error = null))
        stopIfRunning(jobId)
        // Something it was just saving may have put it back.
        dao.job(jobId)?.let { dao.upsert(it.copy(state = JobRow.CANCELLED, stage = "", error = null)) }
        if (job.kind == JobRow.TRANSCRIBE && job.revision > 0) library.abandonTranscript(job.recordingId, job.revision)
        if (dao.listOf(job.recordingId).none { it.active }) files.pcmFile(job.recordingId).delete()
        onEnded()
    }

    /**
     * Stops all work on a recording that is about to be deleted. Doesn't wait for
     * a step that can't be interrupted: it finds nothing left to write to.
     */
    suspend fun cancelAll(recordingId: String) = dao.listOf(recordingId).filter { it.active || it.state == JobRow.FAILED }.forEach {
        dao.upsert(it.copy(state = JobRow.CANCELLED, stage = "", error = null))
        signal(it.id)
    }

    /** Stops for now. The work continues when the app is next opened, or whenever [start] is called. */
    suspend fun pause() { synchronized(this) { loop.also { loop = null } }?.cancelAndJoin() }

    /** Android asks a long-running service to stop at some point, or doesn't let it run at all. */
    suspend fun hold() {
        pause()
        dao.putOff(HELD)
    }

    private fun signal(jobId: String): Job? {
        val work = synchronized(this) { current?.takeIf { it.first == jobId }?.second } ?: return null
        work.cancel()
        engine?.cancel()
        return work
    }

    /** Returns only when the job has really ended, however long its current step takes: until then it uses the model. */
    private suspend fun stopIfRunning(jobId: String) { signal(jobId)?.join() }

    private fun releaseEngine() {
        engine?.close()
        engine = null
    }

    // ---- The work ----

    private suspend fun pcm(recording: Recording, job: JobRow): File {
        val target = files.pcmFile(recording.id)
        if (!target.exists()) {
            files.requireSpace(recording.durationMs * PcmFile.SAMPLE_RATE * 2 / 1000)
            target.parentFile?.mkdirs()
            stage(job, 0f, "Reading the audio")
            val peaks = decoder.decode(files.audioFile(recording), target) { stage(job, it * 0.02f, "Reading the audio") }
            storePeaks(recording.id, peaks)
        }
        return target
    }

    private suspend fun stage(job: JobRow, progress: Float, text: String) {
        dao.progress(job.id, progress, text)
        working.value = job.copy(progress = progress, stage = text)
    }

    private suspend fun transcribe(start: JobRow) {
        val recording = library.dao.recording(start.recordingId) ?: return
        var job = start
        if (job.revision == 0) {
            job = job.copy(revision = library.beginTranscript(recording.id))
            dao.upsert(job)
        }
        val source = pcm(recording, job)
        val speech = engine ?: engines.open().also { engine = it }
        speech.ready()
        // Stopped before that line, this job is cancelled already; after it, the engine knows.
        currentCoroutineContext().ensureActive()
        val language = PcmFile(source).use { pcm ->
            Transcriber(speech, preferredLanguages()).run(
                pcm, recording.language ?: prefs.settings.value.language,
                object : TranscriptSink {
                    override val checkpoint get() = job.checkpointMs
                    private suspend fun saved() = library.dao.segments(recording.id, job.revision)

                    override suspend fun tail(fromMs: Long): Pair<Int, List<Segment>> {
                        val all = saved()
                        val at = all.indexOfFirst { it.endMs > fromMs }
                        if (at < 0) return all.size to emptyList()
                        return at to all.drop(at).map { Segment(it.startMs, it.endMs, it.text, Library.unpackWords(it.words)) }
                    }

                    override suspend fun count() = saved().size

                    override suspend fun commit(from: Int, segments: List<Segment>, checkpoint: Long, progress: Float) {
                        job = job.copy(checkpointMs = checkpoint, progress = progress, stage = WRITING)
                        library.commitWindow(recording.id, job.revision, from, segments, job)
                        working.value = job
                    }

                    override suspend fun stage(progress: Float, text: String) = this@Processor.stage(job, progress, text)

                    override suspend fun breathe() {
                        while (true) {
                            val reason = conditions.reasonToWait(job.byUser) ?: break
                            stage(job.progress, reason)
                            delay(retryWaitMs)
                        }
                    }
                },
            )
        }
        library.finishTranscript(recording.id, job.revision, language)
        val now = library.dao.recording(recording.id) ?: return
        if (!now.silent) onTranscribed(recording.id)
        if (prefs.settings.value.speakers && !now.silent) identifySpeakers(recording.id, job.byUser)
    }

    private suspend fun speakers(job: JobRow) {
        val recording = library.dao.recording(job.recordingId) ?: return
        val rows = library.dao.segments(recording.id, recording.revision)
        if (rows.isEmpty()) return
        // The speech model isn't needed for this, and both at once is a lot of memory.
        releaseEngine()
        val source = pcm(recording, job)
        stage(job, 0.02f, LISTENING)
        val turns = PcmFile(source).use { pcm -> voices.turns(pcm) { stage(job, it, LISTENING) } }
        val spoken = HashMap<String, List<SpokenSegment>>()
        for (row in rows) {
            val segment = Segment(row.startMs, row.endMs, row.text, if (row.edited) emptyList() else Library.unpackWords(row.words))
            spoken[row.id] = SpeakerAssigner.assign(listOf(segment), turns)
        }
        library.applySpeakers(recording.id, recording.revision, spoken)
    }

    // ---- Waveforms ----

    private fun storePeaks(id: String, peaks: ByteArray) {
        val part = File(files.peaksFile(id).path + ".part")
        part.writeBytes(peaks)
        part.renameTo(files.peaksFile(id))
    }

    /** The real waveform, measured from the audio the first time it is needed. */
    suspend fun peaks(recordingId: String): ByteArray = withContext(Dispatchers.IO) {
        val file = files.peaksFile(recordingId)
        if (file.exists()) return@withContext file.readBytes()
        waveforms.withLock {
            if (file.exists()) return@withLock file.readBytes()
            val recording = library.dao.recording(recordingId) ?: return@withLock ByteArray(0)
            decoder.decode(files.audioFile(recording), null) {}.also { storePeaks(recordingId, it) }
        }
    }

    companion object {
        const val WRITING = "Writing down what was said"
        const val LISTENING = "Telling the voices apart"
        const val HELD = "Goes on when you open the app"
        private const val TAG = "PocketLibre"
    }
}
