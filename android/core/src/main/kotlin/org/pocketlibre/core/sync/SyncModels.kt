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

@Serializable data class ChangesResponse(val changes: List<SyncChange>, val cursor: Long, val more: Boolean = false)
@Serializable data class HubStatus(val name: String, val hubId: String, val cursor: Long, val audio: Boolean = true)
@Serializable data class AudioStatus(val received: Long, val complete: Boolean)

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
