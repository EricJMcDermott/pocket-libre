package org.pocketlibre.android.transcribe

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.pocketlibre.android.audio.AudioDecoder
import org.pocketlibre.android.data.db.AppDatabase
import org.pocketlibre.android.data.db.JobEntity
import org.pocketlibre.android.data.db.SegmentEntity
import org.pocketlibre.android.data.prefs.PreferencesRepository
import org.pocketlibre.android.data.repo.RecordingRepository
import java.io.File
import java.util.UUID

class ProcessingScheduler(
    private val context: Context,
    private val db: AppDatabase,
    private val recordings: RecordingRepository,
    private val prefs: PreferencesRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var runningJob: Job? = null
    private val _active = MutableStateFlow<JobEntity?>(null)
    val active: StateFlow<JobEntity?> = _active

    @Volatile private var cancelRequested: String? = null

    fun enqueueTranscribe(recordingId: String) {
        scope.launch {
            val job = JobEntity(
                id = UUID.randomUUID().toString(),
                recordingId = recordingId,
                type = "transcribe",
                status = "queued",
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
                message = "Queued",
            )
            db.jobs().upsert(job)
            pump()
        }
    }

    fun cancel(jobId: String) {
        cancelRequested = jobId
        scope.launch {
            db.jobs().getById(jobId)?.let {
                db.jobs().upsert(
                    it.copy(status = "canceled", updatedAt = System.currentTimeMillis(), message = "Canceled"),
                )
            }
        }
    }

    private fun pump() {
        if (runningJob?.isActive == true) return
        runningJob = scope.launch {
            mutex.withLock {
                while (true) {
                    val next = db.jobs().observeActive().first().firstOrNull { it.status == "queued" }
                        ?: break
                    runJob(next)
                }
            }
        }
    }

    private suspend fun runJob(job: JobEntity) {
        val recordingId = job.recordingId ?: return
        val rec = recordings.get(recordingId) ?: return
        if (rec.audioOnly) {
            db.jobs().upsert(job.copy(status = "canceled", message = "Audio only", updatedAt = System.currentTimeMillis()))
            return
        }
        var current = job.copy(status = "running", message = "Loading model", progress = 0.05f, updatedAt = System.currentTimeMillis())
        db.jobs().upsert(current)
        _active.value = current
        recordings.update(rec.copy(processingStage = "transcribing", processingProgress = 0.05f))

        try {
            if (!WhisperNative.prepare(context)) {
                throw IllegalStateException(
                    "No Whisper model available. Import a ggml model in Settings, or reinstall with bundled models.",
                )
            }
            if (cancelRequested == job.id) throw CancellationException("canceled")

            current = current.copy(message = "Decoding audio", progress = 0.15f, updatedAt = System.currentTimeMillis())
            db.jobs().upsert(current)
            _active.value = current
            val file = File(rec.filePath)
            val pcm = AudioDecoder.decodeMono(file, 16_000)
            if (cancelRequested == job.id) throw CancellationException("canceled")

            current = current.copy(message = "Transcribing", progress = 0.35f, updatedAt = System.currentTimeMillis())
            db.jobs().upsert(current)
            _active.value = current
            recordings.update(rec.copy(processingStage = "transcribing", processingProgress = 0.35f))

            val language = prefs.languageFlow.first()
            // Window long audio in ~5 min chunks with 5s overlap
            val window = 16_000 * 300
            val overlap = 16_000 * 5
            val all = ArrayList<WhisperNative.Segment>()
            var offset = 0
            var segCounter = 0
            while (offset < pcm.samples.size) {
                if (cancelRequested == job.id) throw CancellationException("canceled")
                val end = minOf(offset + window, pcm.samples.size)
                val slice = pcm.samples.copyOfRange(offset, end)
                val parts = WhisperNative.transcribeSegments(slice, 16_000, language)
                val timeOffsetSec = offset.toDouble() / 16_000.0
                for (p in parts) {
                    // Drop overlap duplicates near window start (except first window)
                    if (offset > 0 && p.startSec < 4.0) continue
                    all += p.copy(
                        id = segCounter++,
                        startSec = p.startSec + timeOffsetSec,
                        endSec = p.endSec + timeOffsetSec,
                    )
                }
                if (end >= pcm.samples.size) break
                offset = end - overlap
                val progress = 0.35f + 0.55f * (end.toFloat() / pcm.samples.size)
                current = current.copy(progress = progress, updatedAt = System.currentTimeMillis())
                db.jobs().upsert(current)
                _active.value = current
                recordings.update(rec.copy(processingProgress = progress))
            }

            val revision = rec.transcriptRevision + 1
            val entities = all.mapIndexed { index, s ->
                SegmentEntity(
                    id = "$recordingId-$revision-$index",
                    recordingId = recordingId,
                    startMs = (s.startSec * 1000).toLong(),
                    endMs = (s.endSec * 1000).toLong(),
                    text = s.text.trim(),
                    speakerId = null,
                    revision = revision,
                    sortIndex = index,
                )
            }
            recordings.saveTranscript(recordingId, entities, emptyList(), revision)
            current = current.copy(
                status = "done",
                progress = 1f,
                message = "Done",
                updatedAt = System.currentTimeMillis(),
            )
            db.jobs().upsert(current)
        } catch (t: CancellationException) {
            db.jobs().upsert(
                current.copy(status = "canceled", message = "Canceled", updatedAt = System.currentTimeMillis()),
            )
            recordings.get(recordingId)?.let {
                recordings.update(it.copy(processingStage = "canceled"))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Transcription failed", t)
            db.jobs().upsert(
                current.copy(
                    status = "failed",
                    error = t.message,
                    message = t.message ?: "Failed",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            recordings.get(recordingId)?.let {
                recordings.update(it.copy(processingStage = "failed", excerpt = it.excerpt))
            }
        } finally {
            cancelRequested = null
            _active.value = null
        }
    }

    private class CancellationException(message: String) : Exception(message)

    companion object {
        private const val TAG = "ProcessingScheduler"
    }
}
