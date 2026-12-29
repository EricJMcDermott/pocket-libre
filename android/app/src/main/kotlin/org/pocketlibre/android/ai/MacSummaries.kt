package org.pocketlibre.android.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SummaryLine
import org.pocketlibre.android.data.SummaryRow
import org.pocketlibre.android.data.spoken
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.HubLink
import org.pocketlibre.core.sync.LlmJob
import org.pocketlibre.core.sync.LlmLine
import org.pocketlibre.core.sync.LlmRequest
import org.pocketlibre.core.sync.LlmResult
import org.pocketlibre.core.sync.LlmTodo

/** Where one recording stands at the Mac. */
data class AtMac(val state: String = LlmJob.QUEUED, val ahead: Int = 0, val step: Int = 0, val steps: Int = 0, val problem: String? = null)

/** How it ended: over for good, failed so that the Mac no longer has its model loaded, or nothing that a later try couldn't mend. */
enum class Outcome { SETTLED, UNLOADED, LATER }

/**
 * Summaries and to-dos from the model on the paired Mac. [AutoSummaries] asks
 * for them by itself if that is switched on.
 *
 * The Mac writes one at a time, so several recordings can wait there. It goes
 * on while the phone is out of reach, and has the result when it is back.
 */
class MacSummaries(
    private val scope: CoroutineScope,
    private val library: Library,
    private val hub: () -> HubLink?,
    private val retryMs: Long = 2_000,
    /** Written, refused or stopped: there is no reason to try this recording again by itself. */
    private val onSettled: (recordingId: String) -> Unit = {},
) {
    private val dao = library.dao
    private val all = MutableStateFlow<Map<String, AtMac>>(emptyMap())
    val writing: StateFlow<Map<String, AtMac>> = all.asStateFlow()
    private val jobs = HashMap<String, Job>()

    fun summarize(recordingId: String) { begin(recordingId, false) }

    /**
     * The same without being asked: keeps to itself what will pass, and never
     * replaces a summary. Stops when the caller is cancelled.
     */
    suspend fun automatically(recordingId: String): Outcome {
        val (job, outcome) = begin(recordingId, true) ?: return Outcome.LATER
        try {
            return outcome.await()
        } catch (e: CancellationException) {
            halt(recordingId, job)
            throw e
        }
    }

    /** Null while this one is being written already. */
    @Synchronized
    private fun begin(id: String, auto: Boolean): Pair<Job, Deferred<Outcome>>? {
        val before = jobs[id]
        if (before?.isActive == true) return null
        all.update { it + (id to AtMac()) }
        val outcome = CompletableDeferred<Outcome>()
        val job = scope.launch {
            try {
                // One that was just stopped still has to say so on the Mac, or it would take this one with it.
                before?.join()
                outcome.complete(run(id, auto))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                show(id, AtMac(LlmJob.FAILED, problem = "This summary couldn't be written or saved on the phone. Try again."))
                // Tried again by itself, it would hold up all the others for as long as it goes wrong.
                onSettled(id)
                // Nothing the Mac did, so the next one can go there.
                outcome.complete(Outcome.SETTLED)
                throw e
            } finally {
                outcome.complete(Outcome.SETTLED)
            }
        }
        jobs[id] = job
        return job to outcome
    }

    private suspend fun run(id: String, auto: Boolean): Outcome = try {
        val failed = write(id, auto)
        show(id, failed?.let { AtMac(LlmJob.FAILED, problem = it.error ?: NOT_WRITTEN) })
        onSettled(id)
        if (failed == null || failed.loaded) Outcome.SETTLED else Outcome.UNLOADED
    } catch (e: HubException) {
        val later = passes(e) || e.kind == HubException.Kind.UNAUTHORIZED || e.code == 409
        show(id, if (auto && later) null else AtMac(LlmJob.FAILED, problem = explain(e)))
        if (!later) onSettled(id)
        if (later) Outcome.LATER else Outcome.SETTLED
    }

    @Synchronized
    fun stop(recordingId: String) {
        halt(recordingId, jobs[recordingId])
        onSettled(recordingId)
    }

    @Synchronized
    private fun halt(id: String, job: Job?) {
        job?.cancel()
        all.update { it - id }
    }

    /** What went wrong was read. Something that is still running isn't touched. */
    @Synchronized
    fun dismiss(recordingId: String) {
        if (all.value[recordingId]?.problem != null) all.update { it - recordingId }
    }

    /** After a stop nothing is shown any more, however far this had come. */
    private suspend fun show(id: String, state: AtMac?) {
        val job = currentCoroutineContext().job
        synchronized(this) { if (job.isActive) all.update { if (state == null) it - id else it + (id to state) } }
    }

    /** The job, if it failed on the Mac. */
    private suspend fun write(id: String, auto: Boolean): LlmJob? {
        val recording = dao.recording(id) ?: return null
        val rows = dao.segments(id, recording.revision)
        val names = dao.speakers(id).associate { it.id to it.display }
        val request = LlmRequest(recording.spoken, rows.map { LlmLine(it.id, it.speakerId?.let(names::get).orEmpty(), it.text) })
        val mac = Connection()
        var job: LlmJob? = null
        try {
            while (true) {
                // Not cut off halfway: a job that was accepted has to be known here to be cancelled.
                val now = if (job == null) mac.patiently { withContext(NonCancellable) { it.submit(request).also { j -> job = j } } } else follow(mac, job.id, job.version)
                currentCoroutineContext().ensureActive()
                // A companion that was started again doesn't know the job, so it gets the transcript again.
                job = now
                if (now == null) continue
                when (now.state) {
                    LlmJob.DONE -> {
                        save(recording, rows.mapTo(HashSet()) { it.id }, now.result ?: throw HubException(HubException.Kind.PROTOCOL, "No result."), auto)
                        return null
                    }
                    LlmJob.FAILED, LlmJob.CANCELLED -> return now
                    else -> show(id, AtMac(now.state, now.ahead, now.step, now.steps))
                }
            }
        } finally {
            val left = job
            if (!currentCoroutineContext().job.isActive && left != null) withContext(NonCancellable) { withTimeoutOrNull(5_000) { runCatching { mac.client().cancelJob(left.id) } } }
        }
    }

    private suspend fun follow(mac: Connection, id: String, version: Int): LlmJob? = try {
        mac.patiently { it.job(id, version, WAIT_S) }
    } catch (e: HubException) {
        if (e.code == 404) null else throw e
    }

    private suspend fun save(recording: Recording, lines: Set<String>, result: LlmResult, auto: Boolean) {
        // Deleted while the Mac was at it.
        if (dao.recording(recording.id) == null) return
        val actions = result.todos.filter { it.status == LlmTodo.OPEN }.map { SummaryLine(it.task, listOf(it.line).filter(lines::contains)) }
        library.saveSummary(SummaryRow(Library.newId(), recording.id, recording.revision, result.model, System.currentTimeMillis(), result.summary.trim(), "[]", "[]", Library.JSON.encodeToString(actions)), onlyFirst = auto)
    }

    /** The Mac may get a new address, be closing or be out of reach for a while; the sync next door finds it again. */
    private inner class Connection {
        private var link: HubLink? = null
        private var known: HubClient? = null

        fun client(): HubClient {
            val now = hub() ?: throw HubException(HubException.Kind.UNAUTHORIZED, "Not paired.")
            return known?.takeIf { link == now } ?: HubClient(now).also { link = now; known = it }
        }

        suspend fun <T> patiently(ask: suspend (HubClient) -> T): T {
            var misses = 0
            while (true) {
                try {
                    return ask(client())
                } catch (e: HubException) {
                    if (!passes(e) || ++misses >= PATIENCE) throw e
                    delay(retryMs * misses)
                }
            }
        }
    }

    companion object {
        private const val WAIT_S = 25
        private const val PATIENCE = 10
        private const val NOT_WRITTEN = "Your Mac couldn't write this summary. Try again, or look at Pochette on the Mac."

        /** The Mac is away or closing, has too much waiting, or something else has its address. */
        private fun passes(e: HubException) = e.kind == HubException.Kind.UNREACHABLE || e.kind == HubException.Kind.WRONG_CERTIFICATE || e.code == 503

        internal fun explain(e: HubException): String = when {
            e.said != null -> e.said!!
            e.kind == HubException.Kind.UNREACHABLE -> "Your Mac is out of reach. It goes on writing if it had started; try again when both are on the same WiFi."
            e.kind == HubException.Kind.UNAUTHORIZED -> "This phone is no longer connected to your Mac."
            e.kind == HubException.Kind.WRONG_CERTIFICATE -> "Something else answered in place of your Mac, so nothing was sent."
            else -> NOT_WRITTEN
        }
    }
}
