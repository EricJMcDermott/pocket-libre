package org.pocketlibre.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One change to one field, or the deletion of one entity.
 *
 * [baseRev] is the revision of the field the editor was looking at. If the
 * other side has moved on since, both versions are kept as a conflict.
 */
@Serializable
data class SyncOp(
    val opId: String,
    val entity: String,
    val entityId: String,
    val recordingId: String,
    val field: String = "",
    val value: String? = null,
    val baseRev: Long = 0,
    val kind: String = SET,
    val ts: Long = 0,
) {
    companion object {
        const val SET = "set"
        const val DELETE = "delete"
    }
}

@Serializable
data class OpResult(val opId: String, val status: String, val rev: Long = 0) {
    companion object {
        const val APPLIED = "applied"
        const val DUPLICATE = "duplicate"
        const val CONFLICT = "conflict"
        const val DELETED = "deleted"
        const val REJECTED = "rejected"
    }
}

@Serializable data class PushRequest(val ops: List<SyncOp>)
@Serializable data class PushResponse(val results: List<OpResult>, val cursor: Long)

/** The current state of a field, a deletion, or a conflict, in the order the hub saw them. */
@Serializable
data class SyncChange(
    val seq: Long,
    val kind: String,
    val entity: String,
    val entityId: String,
    val recordingId: String,
    val field: String = "",
    val value: String? = null,
    val rev: Long = 0,
    val device: String = "",
    /** For a conflict: the version that did not win, and who wrote it. */
    val other: String? = null,
    val otherDevice: String = "",
    val resolved: Boolean = false,
)

@Serializable data class ChangesResponse(val changes: List<SyncChange>, val cursor: Long, val more: Boolean = false, val llm: HubLlm? = null)
@Serializable data class HubStatus(val name: String, val hubId: String, val cursor: Long, val audio: Boolean = true, val llm: HubLlm? = null)
@Serializable data class AudioStatus(val received: Long, val complete: Boolean)

/** The model on the Mac. An older companion says nothing about it. */
@Serializable data class HubLlm(val installed: Boolean, val state: String = "", val model: String? = null, val problem: String? = null, val idleUnloaded: Boolean = false) {
    /** Loaded, whether it is writing just now or not. */
    val loaded: Boolean get() = state == "idle" || state == "busy"
}

@Serializable data class LlmLine(val id: String, val speaker: String, val text: String)
@Serializable data class LlmRequest(val language: String?, val lines: List<LlmLine>, val want: List<String> = listOf("summary", "todos"))

/** One recording in the Mac's queue. [version] goes up with every change. */
@Serializable
data class LlmJob(
    val id: String,
    val state: String,
    val version: Int = 0,
    val ahead: Int = 0,
    val step: Int = 0,
    val steps: Int = 0,
    val result: LlmResult? = null,
    val error: String? = null,
) {
    companion object {
        const val QUEUED = "queued"
        const val LOADING = "loading"
        const val WRITING = "writing"
        const val DONE = "done"
        const val FAILED = "failed"
        const val CANCELLED = "cancelled"
    }
}

@Serializable data class LlmResult(val language: String? = null, val summary: String = "", val todos: List<LlmTodo> = emptyList(), val model: String = "")

/** [line] is the id of a line that was sent. */
@Serializable
data class LlmTodo(val task: String, val line: String, val outcome: String = "", val status: String = OPEN) {
    companion object {
        const val OPEN = "open"
    }
}

@Serializable
data class EnrollRequest(
    val v: Int = 1,
    val deviceId: String,
    val deviceName: String,
    val nonce: String,
    val proof: String,
)

@Serializable data class EnrollResponse(val requestId: String, val proof: String)

@Serializable
data class EnrollStatus(
    val status: String,
    val credential: String? = null,
    val hubId: String? = null,
    val name: String? = null,
)

/** What gets synced. Audio, keys and voice data have no name here on purpose. */
object Entities {
    const val RECORDING = "recording"   // title, meta, note
    const val SEGMENT = "segment"       // base, text, speaker
    const val SPEAKER = "speaker"       // label, name
    const val BOOKMARK = "bookmark"     // time, label
    const val TASK = "task"             // text, done, link
    const val SUMMARY = "summary"       // data
}

@Serializable
data class RecordingMeta(
    val startedAt: Long,
    val durationMs: Long,
    val source: String,
    @SerialName("lang") val language: String? = null,
)

@Serializable data class SegmentBase(val i: Int, val s: Long, val e: Long)
@Serializable data class TaskLink(val timeMs: Long? = null, val segmentId: String? = null)
