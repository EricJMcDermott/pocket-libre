package org.pocketlibre.android.ai

import kotlinx.coroutines.CoroutineScope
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

/**
 * Summaries and to-dos from the model on the paired Mac, only ever on request.
 *
 * The Mac writes one at a time, so several recordings can wait there. It goes
 * on while the phone is out of reach, and has the result when it is back.
 */
class MacSummaries(private val scope: CoroutineScope, private val library: Library, private val hub: () -> HubLink?, private val retryMs: Long = 2_000) {
    private val dao = library.dao
    private val all = MutableStateFlow<Map<String, AtMac>>(emptyMap())
    val writing: StateFlow<Map<String, AtMac>> = all.asStateFlow()
    private val jobs = HashMap<String, Job>()

    @Synchronized
    fun summarize(recordingId: String) {
        val before = jobs[recordingId]
        if (before?.isActive == true) return
        all.update { it + (recordingId to AtMac()) }
        jobs[recordingId] = scope.launch {
            // One that was just stopped still has to say so on the Mac, or it would take this one with it.
            before?.join()
            try {
                write(recordingId)
                show(recordingId, null)
            } catch (e: HubException) {
                show(recordingId, AtMac(LlmJob.FAILED, problem = explain(e)))
            }
        }
    }

    @Synchronized
    fun stop(recordingId: String) {
        jobs[recordingId]?.cancel()
        all.update { it - recordingId }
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

    private suspend fun write(id: String) {
        val recording = dao.recording(id) ?: return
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
                    LlmJob.DONE -> return save(recording, rows.mapTo(HashSet()) { it.id }, now.result ?: throw HubException(HubException.Kind.PROTOCOL, "No result."))
                    LlmJob.FAILED, LlmJob.CANCELLED -> throw HubException(HubException.Kind.PROTOCOL, "Not written.", said = now.error)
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

    private suspend fun save(recording: Recording, lines: Set<String>, result: LlmResult) {
        // Deleted while the Mac was at it.
        if (dao.recording(recording.id) == null) return
        val actions = result.todos.filter { it.status == LlmTodo.OPEN }.map { SummaryLine(it.task, listOf(it.line).filter(lines::contains)) }
        library.saveSummary(SummaryRow(Library.newId(), recording.id, recording.revision, result.model, System.currentTimeMillis(), result.summary.trim(), "[]", "[]", Library.JSON.encodeToString(actions)))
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
                    val passes = e.kind == HubException.Kind.UNREACHABLE || e.kind == HubException.Kind.WRONG_CERTIFICATE || e.code == 503
                    if (!passes || ++misses >= PATIENCE) throw e
                    delay(retryMs * misses)
                }
            }
        }
    }

    companion object {
        private const val WAIT_S = 25
        private const val PATIENCE = 10

        internal fun explain(e: HubException): String = when {
            e.said != null -> e.said!!
            e.kind == HubException.Kind.UNREACHABLE -> "Your Mac is out of reach. It goes on writing if it had started; try again when both are on the same WiFi."
            e.kind == HubException.Kind.UNAUTHORIZED -> "This phone is no longer connected to your Mac."
            e.kind == HubException.Kind.WRONG_CERTIFICATE -> "Something else answered in place of your Mac, so nothing was sent."
            else -> "Your Mac couldn't write this summary. Try again, or look at Pochette on the Mac."
        }
    }
}
