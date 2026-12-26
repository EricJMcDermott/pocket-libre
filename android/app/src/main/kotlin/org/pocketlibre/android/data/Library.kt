package org.pocketlibre.android.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.pocketlibre.core.sync.Entities
import org.pocketlibre.core.sync.OpResult
import org.pocketlibre.core.sync.RecordingMeta
import org.pocketlibre.core.sync.SegmentBase
import org.pocketlibre.core.sync.SyncChange
import org.pocketlibre.core.sync.SyncOp
import org.pocketlibre.core.sync.TaskLink
import org.pocketlibre.core.text.SearchQuery
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.SpokenSegment
import org.pocketlibre.core.transcript.Word
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

@Serializable data class SummaryLine(val text: String, val segmentIds: List<String> = emptyList())

data class SearchResult(val recording: Recording, val hits: List<SearchHit>)

/**
 * Everything the app knows, and the only place that changes it.
 *
 * Each change to something that syncs is written together with its outbox
 * entry, so a crash can't separate them. Personal notes, corrections, names
 * and tasks are never touched by reprocessing.
 */
class Library(private val db: Db, val files: AudioStore, private val now: () -> Long = System::currentTimeMillis) {
    val dao = db.library()
    val jobs = db.jobs()
    private val searchDao = db.search()
    val sync = db.sync()

    /** Only while a Mac is paired is there anyone to tell. */
    @Volatile var syncing = false
    val outboxChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    private suspend fun <T> change(block: suspend () -> T): T {
        val result = db.withTransaction { block() }
        if (syncing) outboxChanged.tryEmit(Unit)
        return result
    }

    // ---- Adding and removing recordings ----

    suspend fun add(recording: Recording, source: SourceMap? = null) = change {
        dao.insert(recording)
        source?.let { dao.upsert(it.copy(recordingId = recording.id, removedAt = null)) }
        index(recording.id, "title", recording.id, listOf(0L to recording.title))
        pushRecording(recording)
    }

    /** Removes the copy on this phone. The recorder keeps its own; the Mac's goes only if asked. */
    suspend fun delete(id: String, alsoOnMac: Boolean) {
        val recording = dao.recording(id) ?: return
        change {
            sync.dropRecording(id)
            if (alsoOnMac && syncing) {
                sync.insert(op(Entities.RECORDING, id, id, "", null, SyncOp.DELETE))
            }
            sync.insert(Tombstone(id, now()))
            dao.detachSources(id, now())
            for (thread in dao.threadsWith(id)) {
                dao.deleteMessagesOf(thread.id)
                dao.deleteThread(thread.id)
            }
            wipeDerived(id)
            dao.deleteRecording(id)
        }
        files.deleteFiles(recording)
    }

    private suspend fun wipeDerived(id: String) {
        jobs.deleteOf(id)
        dao.deleteSegmentsOf(id)
        dao.deleteSpeakersOf(id)
        dao.deleteBookmarksOf(id)
        dao.deleteTasksOf(id)
        dao.deleteSummariesOf(id)
        searchDao.clearAll(id)
        sync.forgetRecording(id)
        sync.deleteConflictsOf(id)
    }

    // ---- What the user edits ----

    suspend fun rename(id: String, title: String) = change {
        val r = dao.recording(id) ?: return@change
        val clean = title.trim().replace('\n', ' ').take(200)
        val next = if (clean.isEmpty()) r.copy(title = neutralTitle(r.startedAt), titled = false) else r.copy(title = clean, titled = true)
        if (next == r) return@change
        dao.update(next)
        reindex(id, "title", listOf(Triple(id, 0L, next.title)))
        push(Entities.RECORDING, id, id, "title", next.title)
    }

    suspend fun setNote(id: String, note: String) = change {
        val r = dao.recording(id) ?: return@change
        if (r.note == note) return@change
        dao.update(r.copy(note = note, noteUpdatedAt = now()))
        reindex(id, "note", if (note.isBlank()) emptyList() else listOf(Triple(id, 0L, note)))
        push(Entities.RECORDING, id, id, "note", note)
    }

    suspend fun updateFlags(id: String, change: (Recording) -> Recording) = db.withTransaction {
        dao.recording(id)?.let { dao.update(change(it)) }
    }

    suspend fun editSegment(id: String, text: String) = change {
        val s = dao.segment(id) ?: return@change
        val clean = text.trim()
        if (clean.isEmpty() || clean == s.text) return@change
        dao.upsertSegments(listOf(s.copy(text = clean, edited = true)))
        indexSegment(s.copy(text = clean))
        push(Entities.SEGMENT, id, s.recordingId, "text", clean)
        refreshExcerpt(s.recordingId)
    }

    suspend fun setSegmentSpeaker(segmentIds: List<String>, speakerId: String?) = change {
        val rows = segmentIds.mapNotNull { dao.segment(it) }
        dao.upsertSegments(rows.map { it.copy(speakerId = speakerId, speakerEdited = true) })
        rows.forEach { push(Entities.SEGMENT, it.id, it.recordingId, "speaker", speakerId) }
    }

    suspend fun addSpeaker(recordingId: String, name: String?): SpeakerRow = change {
        val number = (dao.speakers(recordingId).maxOfOrNull { it.number } ?: 0) + 1
        val row = SpeakerRow(newId(), recordingId, number, name?.trim()?.takeIf { it.isNotEmpty() })
        dao.upsert(row)
        pushSpeaker(row)
        reindexSpeakers(recordingId)
        row
    }

    suspend fun renameSpeaker(id: String, name: String) = change {
        val s = dao.speaker(id) ?: return@change
        val clean = name.trim().take(80).takeIf { it.isNotEmpty() }
        if (clean == s.name) return@change
        dao.upsert(s.copy(name = clean))
        push(Entities.SPEAKER, id, s.recordingId, "name", clean)
        reindexSpeakers(s.recordingId)
    }

    /** Everything [from] said becomes [into]'s, for when one voice was heard as two. */
    suspend fun mergeSpeakers(from: String, into: String) = change {
        val source = dao.speaker(from) ?: return@change
        val target = dao.speaker(into) ?: return@change
        if (from == into) return@change
        val recording = dao.recording(source.recordingId) ?: return@change
        val rows = dao.segments(recording.id, recording.revision).filter { it.speakerId == from }
        dao.upsertSegments(rows.map { it.copy(speakerId = into, speakerEdited = true) })
        rows.forEach { push(Entities.SEGMENT, it.id, it.recordingId, "speaker", into) }
        if (target.name == null && source.name != null) {
            dao.upsert(target.copy(name = source.name))
            push(Entities.SPEAKER, into, target.recordingId, "name", source.name)
        }
        dao.deleteSpeaker(from)
        pushDelete(Entities.SPEAKER, from, source.recordingId)
        reindexSpeakers(source.recordingId)
    }

    suspend fun addBookmark(recordingId: String, timeMs: Long, label: String): BookmarkRow = change {
        val row = BookmarkRow(newId(), recordingId, timeMs, label.trim(), now())
        dao.upsert(row)
        push(Entities.BOOKMARK, row.id, recordingId, "time", row.timeMs.toString())
        push(Entities.BOOKMARK, row.id, recordingId, "label", row.label)
        reindexBookmarks(recordingId)
        row
    }

    suspend fun renameBookmark(id: String, label: String) = change {
        val b = dao.bookmark(id) ?: return@change
        dao.upsert(b.copy(label = label.trim()))
        push(Entities.BOOKMARK, id, b.recordingId, "label", label.trim())
        reindexBookmarks(b.recordingId)
    }

    suspend fun deleteBookmark(id: String) = change {
        val b = dao.bookmark(id) ?: return@change
        dao.deleteBookmark(id)
        pushDelete(Entities.BOOKMARK, id, b.recordingId)
        reindexBookmarks(b.recordingId)
    }

    suspend fun addTask(text: String, recordingId: String?, segmentId: String? = null, timeMs: Long? = null): TaskRow = change {
        val row = TaskRow(newId(), recordingId, segmentId, timeMs, text.trim(), false, now(), now())
        dao.upsert(row)
        reindexTasks(recordingId)
        pushTask(row)
        row
    }

    suspend fun setTaskDone(id: String, done: Boolean) = change {
        val t = dao.task(id) ?: return@change
        dao.upsert(t.copy(done = done, updatedAt = now()))
        push(Entities.TASK, id, t.recordingId.orEmpty(), "done", done.toString())
    }

    suspend fun editTask(id: String, text: String) = change {
        val t = dao.task(id) ?: return@change
        if (text.isBlank() || text.trim() == t.text) return@change
        dao.upsert(t.copy(text = text.trim(), updatedAt = now()))
        reindexTasks(t.recordingId)
        push(Entities.TASK, id, t.recordingId.orEmpty(), "text", text.trim())
    }

    suspend fun deleteTask(id: String): TaskRow? = change {
        val t = dao.task(id) ?: return@change null
        dao.deleteTask(id)
        reindexTasks(t.recordingId)
        pushDelete(Entities.TASK, id, t.recordingId.orEmpty())
        t
    }

    /** Undo. A deleted id stays deleted on the Mac, so the task comes back under a new one. */
    suspend fun restoreTask(task: TaskRow) = change {
        val row = if (syncing) task.copy(id = newId()) else task
        dao.upsert(row)
        reindexTasks(row.recordingId)
        pushTask(row)
    }

    // ---- Tags: on this phone only ----

    /** Adds a tag, or finds the one that is already called that. Null for an empty name. */
    suspend fun addTag(name: String, recordingId: String? = null): TagRow? = change {
        val clean = name.trim().replace(Regex("\\s+"), " ").take(30).trim()
        if (clean.isEmpty()) return@change null
        val tag = dao.allTags().firstOrNull { it.name.equals(clean, ignoreCase = true) } ?: TagRow(newId(), clean, now()).also { dao.insert(it) }
        if (recordingId != null) tag(recordingId, tag.id, true)
        tag
    }

    suspend fun setTag(recordingId: String, tagId: String, on: Boolean) = change { tag(recordingId, tagId, on) }

    private suspend fun tag(recordingId: String, tagId: String, on: Boolean) {
        val link = RecordingTag(recordingId, tagId)
        if (on) dao.insert(link) else dao.delete(link)
        reindexTags(recordingId)
    }

    /** Takes the tag off every recording; the recordings stay as they are. Returns which had it. */
    suspend fun deleteTag(id: String): List<String> = change {
        val tagged = dao.taggedWith(id)
        dao.deleteTag(id)
        tagged.forEach { reindexTags(it) }
        tagged
    }

    /** Undo. */
    suspend fun restoreTag(tag: TagRow, recordingIds: List<String>) = change {
        if (dao.allTags().none { it.id == tag.id }) dao.insert(tag)
        for (id in recordingIds) if (dao.recording(id) != null) tag(id, tag.id, true)
    }

    private suspend fun reindexTags(id: String) = reindex(id, "tag", dao.tagsOf(id).map { Triple(it.id, 0L, it.name) })

    /** With [onlyFirst], one that was written meanwhile stays. */
    suspend fun saveSummary(row: SummaryRow, onlyFirst: Boolean = false) = change {
        if (onlyFirst && dao.summary(row.recordingId) != null) return@change
        for (old in listOfNotNull(dao.summary(row.recordingId))) pushDelete(Entities.SUMMARY, old.id, old.recordingId)
        dao.deleteSummariesOf(row.recordingId)
        dao.upsert(row)
        pushSummary(row)
    }

    // ---- What processing writes ----

    /** Starts a new transcript. It is shown right away unless an older one is there to be read meanwhile. */
    suspend fun beginTranscript(recordingId: String): Int = change {
        val r = dao.recording(recordingId) ?: error("recording is gone")
        val revision = maxOf(dao.lastRevision(recordingId) ?: 0, r.revision) + 1
        if (r.revision == 0 || dao.segments(recordingId, r.revision).isEmpty()) {
            dao.update(r.copy(revision = revision, transcriptComplete = false, silent = false))
        }
        revision
    }

    /**
     * Stores one transcribed window together with the job's new checkpoint.
     *
     * Segments from [from] on are replaced, which is how a seam between two
     * windows is resolved; a segment corrected meanwhile is left alone.
     */
    suspend fun commitWindow(recordingId: String, revision: Int, from: Int, segments: List<Segment>, job: JobRow) = change {
        val stale = dao.segments(recordingId, revision).filter { it.idx >= from }
        val rows = segments.mapIndexed { i, s ->
            val old = stale.getOrNull(i)
            if (old?.edited == true) old
            else SegmentRow(old?.id ?: newId(), recordingId, revision, from + i, s.startMs, s.endMs, s.text, s.text, words = packWords(s.words))
        }
        val gone = stale.drop(rows.size)
        dao.deleteSegments(gone.map { it.id })
        dao.upsertSegments(rows)
        jobs.upsert(job)
        if (dao.recording(recordingId)?.revision == revision) {
            gone.forEach { searchDao.clearRef(it.id, "segment"); pushDelete(Entities.SEGMENT, it.id, recordingId) }
            rows.filterIndexed { i, r -> r != stale.getOrNull(i) }.forEach { indexSegment(it); pushSegment(it) }
            if (from < 4) refreshExcerpt(recordingId)
        }
    }

    /** Makes [revision] the transcript that is shown, carrying over every correction made by hand. */
    suspend fun finishTranscript(recordingId: String, revision: Int, language: String) = change {
        val r = dao.recording(recordingId) ?: return@change
        val fresh = dao.segments(recordingId, revision)
        val old = if (r.revision == revision) emptyList() else dao.segments(recordingId, r.revision)
        val edited = old.filter { it.edited }
        val kept = if (edited.isEmpty()) fresh else {
            val survivors = fresh.filter { s -> edited.none { e -> (s.startMs + s.endMs) / 2 in e.startMs..e.endMs } }
            (survivors + edited.map { it.copy(revision = revision) }).sortedBy { it.startMs }
        }.mapIndexed { i, s -> s.copy(idx = i) }
        if (edited.isNotEmpty()) dao.deleteRevision(recordingId, revision)
        dao.upsertSegments(kept)
        val next = r.copy(
            revision = revision, transcriptComplete = true, detectedLanguage = language.ifEmpty { null },
            silent = kept.isEmpty(), speakersLabeled = r.speakersLabeled && r.revision == revision,
        )
        dao.update(next)
        if (r.revision != revision) {
            val keptIds = kept.map { it.id }.toSet()
            old.filter { it.id !in keptIds }.let { gone ->
                dao.deleteSegments(gone.map { it.id })
                gone.forEach { pushDelete(Entities.SEGMENT, it.id, recordingId) }
            }
            searchDao.clear(recordingId, "segment")
            kept.forEach { indexSegment(it); pushSegment(it) }
        }
        push(Entities.RECORDING, recordingId, recordingId, "meta", meta(next))
        refreshExcerpt(recordingId)
    }

    suspend fun abandonTranscript(recordingId: String, revision: Int) = change {
        val r = dao.recording(recordingId) ?: return@change
        // A first transcript that was stopped half-way is still worth reading.
        if (r.revision != revision) dao.deleteRevision(recordingId, revision)
        else if (dao.segments(recordingId, revision).isEmpty()) dao.update(r.copy(revision = 0))
    }

    /** Stores who said what. Turns and names set by hand stay as they are. */
    suspend fun applySpeakers(recordingId: String, revision: Int, spoken: Map<String, List<SpokenSegment>>) = change {
        val r = dao.recording(recordingId) ?: return@change
        if (r.revision != revision) return@change
        val rows = dao.segments(recordingId, revision)
        val existing = dao.speakers(recordingId)
        val pinned = existing.filter { s -> s.name != null || rows.any { it.speakerEdited && it.speakerId == s.id } }
        // A voice that mostly falls on turns already given to someone is that person.
        val byVoice = HashMap<Int, String>()
        val votes = HashMap<Pair<Int, String>, Long>()
        for (row in rows) {
            val owner = row.speakerId?.takeIf { id -> pinned.any { it.id == id } } ?: continue
            for (part in spoken[row.id].orEmpty()) part.speaker?.let {
                votes.merge(it to owner, part.segment.endMs - part.segment.startMs + 1, Long::plus)
            }
        }
        votes.entries.sortedByDescending { it.value }.forEach { (key, _) ->
            if (key.first !in byVoice && key.second !in byVoice.values) byVoice[key.first] = key.second
        }
        var number = pinned.maxOfOrNull { it.number } ?: 0
        val created = mutableListOf<SpeakerRow>()
        for (voice in spoken.values.flatten().mapNotNull { it.speaker }.distinct().sorted()) {
            byVoice.getOrPut(voice) { SpeakerRow(newId(), recordingId, ++number).also { created += it }.id }
        }
        created.forEach { dao.upsert(it); pushSpeaker(it) }

        val next = mutableListOf<SegmentRow>()
        for (row in rows) {
            val parts = spoken[row.id].orEmpty()
            if (row.speakerEdited || parts.isEmpty()) {
                next += row
            } else if (parts.size == 1 || row.edited) {
                // Corrected text has no word times any more, so it is given to its main voice whole.
                val main = parts.filter { it.speaker != null }.groupBy { it.speaker }
                    .maxByOrNull { (_, p) -> p.sumOf { it.segment.endMs - it.segment.startMs } }?.key
                next += row.copy(speakerId = main?.let(byVoice::get), overlap = parts.any { it.overlap })
            } else {
                parts.forEachIndexed { i, part ->
                    next += row.copy(
                        id = if (i == 0) row.id else newId(), startMs = part.segment.startMs, endMs = part.segment.endMs,
                        text = part.segment.text, machineText = part.segment.text, words = packWords(part.segment.words),
                        speakerId = part.speaker?.let(byVoice::get), overlap = part.overlap,
                    )
                }
            }
        }
        val indexed = next.mapIndexed { i, s -> s.copy(idx = i) }
        dao.upsertSegments(indexed)
        val before = rows.associateBy { it.id }
        indexed.filter { it != before[it.id] }.forEach { indexSegment(it); pushSegment(it) }
        val used = indexed.mapNotNull { it.speakerId }.toSet()
        existing.filter { it.id !in used && it.name == null }.forEach {
            dao.deleteSpeaker(it.id)
            pushDelete(Entities.SPEAKER, it.id, recordingId)
        }
        dao.update(r.copy(speakersLabeled = true))
        reindexSpeakers(recordingId)
    }

    private suspend fun refreshExcerpt(id: String) {
        val r = dao.recording(id) ?: return
        val text = StringBuilder()
        for (s in dao.segments(id, r.revision)) {
            if (text.length > 160) break
            if (text.isNotEmpty()) text.append(' ')
            text.append(s.text)
        }
        val excerpt = text.toString().take(180)
        if (excerpt != r.excerpt) dao.update(r.copy(excerpt = excerpt))
    }

    // ---- Search ----

    private suspend fun index(recordingId: String, kind: String, refId: String, rows: List<Pair<Long, String>>) {
        searchDao.insert(rows.filter { it.second.isNotBlank() }.map { (t, body) -> SearchRow(null, recordingId, kind, refId, t, body) })
    }

    private suspend fun reindex(recordingId: String, kind: String, rows: List<Triple<String, Long, String>>) {
        searchDao.clear(recordingId, kind)
        searchDao.insert(rows.filter { it.third.isNotBlank() }.map { (ref, t, body) -> SearchRow(null, recordingId, kind, ref, t, body) })
    }

    private suspend fun indexSegment(s: SegmentRow) {
        searchDao.clearRef(s.id, "segment")
        index(s.recordingId, "segment", s.id, listOf(s.startMs to s.text))
    }

    private suspend fun reindexSpeakers(id: String) =
        reindex(id, "speaker", dao.speakers(id).filter { it.name != null }.map { Triple(it.id, 0L, it.name!!) })

    private suspend fun reindexBookmarks(id: String) =
        reindex(id, "bookmark", dao.bookmarks(id).map { Triple(it.id, it.timeMs, it.label) })

    /** Tasks that belong to no recording are only in the task list. */
    private suspend fun reindexTasks(id: String?) {
        if (!id.isNullOrEmpty()) reindex(id, "task", dao.tasksOf(id).map { Triple(it.id, it.timeMs ?: 0L, it.text) })
    }

    suspend fun search(input: String): List<SearchResult> {
        val query = SearchQuery.toFts(input) ?: return emptyList()
        val recordings = dao.allRecordings().associateBy { it.id }
        val rank = listOf("title", "tag", "note", "task", "speaker", "bookmark", "segment")
        return searchDao.find(query).groupBy { it.recordingId }.mapNotNull { (id, hits) ->
            recordings[id]?.let { r -> SearchResult(r, hits.sortedWith(compareBy({ rank.indexOf(it.kind) }, { it.timeMs }))) }
        }.sortedByDescending { it.recording.startedAt }
    }

    /** Passages that share words with [question], each with its neighbours for context. */
    suspend fun relevant(question: String, recordingIds: List<String>, perRecording: Int = 12): Map<String, List<SegmentRow>> {
        val hits = SearchQuery.toFtsAny(question)?.let { searchDao.find(it, 2000) }.orEmpty().filter { it.kind == "segment" }
        return recordingIds.associateWith { id ->
            val r = dao.recording(id) ?: return@associateWith emptyList()
            val all = dao.segments(id, r.revision)
            val position = all.withIndex().associate { it.value.id to it.index }
            val words = SearchQuery.keywords(question)
            val best = hits.filter { it.recordingId == id }.mapNotNull { position[it.refId] }
                .sortedByDescending { i -> words.count { w -> w in all[i].text.lowercase() } }.take(perRecording)
            best.flatMap { it - 2..it + 2 }.filter { it in all.indices }.distinct().sorted().map(all::get)
        }
    }

    // ---- Sync: what goes out ----

    private fun op(entity: String, id: String, recordingId: String, field: String, value: String?, kind: String = SyncOp.SET, base: Long = 0) =
        OutboxRow(opId = newId(), entity = entity, entityId = id, recordingId = recordingId, field = field, value = value, baseRev = base, kind = kind, ts = now())

    private suspend fun push(entity: String, id: String, recordingId: String, field: String, value: String?) {
        if (!syncing) return
        val last = sync.pendingFor(entity, id, field).lastOrNull()
        if (last != null && !last.sent) {
            sync.update(last.copy(value = value, ts = now()))
        } else {
            sync.insert(op(entity, id, recordingId, field, value, base = sync.rev(entity, id, field) ?: 0))
        }
    }

    private suspend fun pushDelete(entity: String, id: String, recordingId: String) {
        sync.insert(Tombstone(id, now()))
        if (!syncing) return
        sync.dropUnsent(id)
        sync.insert(op(entity, id, recordingId, "", null, SyncOp.DELETE))
    }

    private fun meta(r: Recording) = JSON.encodeToString(RecordingMeta.serializer(), RecordingMeta(r.startedAt, r.durationMs, r.source, r.detectedLanguage))

    private suspend fun pushRecording(r: Recording) {
        push(Entities.RECORDING, r.id, r.id, "meta", meta(r))
        push(Entities.RECORDING, r.id, r.id, "title", r.title)
        if (r.note.isNotEmpty()) push(Entities.RECORDING, r.id, r.id, "note", r.note)
    }

    private suspend fun pushSegment(s: SegmentRow) {
        push(Entities.SEGMENT, s.id, s.recordingId, "base", JSON.encodeToString(SegmentBase.serializer(), SegmentBase(s.idx, s.startMs, s.endMs)))
        push(Entities.SEGMENT, s.id, s.recordingId, "text", s.text)
        if (s.speakerId != null) push(Entities.SEGMENT, s.id, s.recordingId, "speaker", s.speakerId)
    }

    private suspend fun pushSpeaker(s: SpeakerRow) {
        push(Entities.SPEAKER, s.id, s.recordingId, "label", s.number.toString())
        if (s.name != null) push(Entities.SPEAKER, s.id, s.recordingId, "name", s.name)
    }

    private suspend fun pushTask(t: TaskRow) {
        val rec = t.recordingId.orEmpty()
        push(Entities.TASK, t.id, rec, "text", t.text)
        push(Entities.TASK, t.id, rec, "done", t.done.toString())
        push(Entities.TASK, t.id, rec, "link", JSON.encodeToString(TaskLink.serializer(), TaskLink(t.timeMs, t.segmentId)))
    }

    private suspend fun pushSummary(s: SummaryRow) = push(Entities.SUMMARY, s.id, s.recordingId, "data", JSON.encodeToString(SummaryWire.serializer(), SummaryWire.of(s)))

    /** After pairing: everything there is, once. */
    suspend fun enqueueEverything() = change {
        sync.clearOutbox()
        sync.forgetAll()
        sync.clearConflicts()
        for (r in dao.allRecordings()) {
            pushRecording(r)
            dao.speakers(r.id).forEach { pushSpeaker(it) }
            dao.segments(r.id, r.revision).forEach { pushSegment(it) }
            dao.bookmarks(r.id).forEach {
                push(Entities.BOOKMARK, it.id, r.id, "time", it.timeMs.toString())
                push(Entities.BOOKMARK, it.id, r.id, "label", it.label)
            }
            dao.summary(r.id)?.let { pushSummary(it) }
        }
        dao.allTasks().forEach { pushTask(it) }
    }

    suspend fun stopSyncing() = db.withTransaction {
        sync.clearOutbox()
        sync.forgetAll()
        sync.clearConflicts()
    }

    suspend fun settle(rows: List<OutboxRow>, results: List<OpResult>) = db.withTransaction {
        val byId = rows.associateBy { it.opId }
        for (result in results) {
            val row = byId[result.opId] ?: continue
            sync.acknowledge(row.opId)
            if (row.kind == SyncOp.DELETE) continue
            if (result.status == OpResult.APPLIED || result.status == OpResult.DUPLICATE) {
                sync.upsert(SyncField(row.entity, row.entityId, row.field, row.recordingId, result.rev))
                // Later edits here were made on top of this one.
                sync.pendingFor(row.entity, row.entityId, row.field).forEach { sync.update(it.copy(baseRev = result.rev)) }
            }
        }
    }

    // ---- Sync: what comes in ----

    suspend fun applyRemote(changes: List<SyncChange>, deviceId: String) = db.withTransaction { changes.forEach { applyRemote(it, deviceId) } }

    private suspend fun applyRemote(c: SyncChange, deviceId: String) {
        if (sync.isDeleted(c.entityId) || (c.recordingId.isNotEmpty() && sync.isDeleted(c.recordingId))) return
        when (c.kind) {
            "delete" -> {
                sync.insert(Tombstone(c.entityId, now()))
                sync.dropUnsent(c.entityId)
                removeLocal(c)
            }
            "conflict" -> {
                if (c.resolved) {
                    sync.deleteConflict(c.entity, c.entityId, c.field)
                } else {
                    sync.upsert(ConflictRow(c.entity, c.entityId, c.field, c.recordingId, c.value, c.other, c.otherDevice == deviceId, c.rev))
                }
            }
            "set" -> {
                val known = sync.rev(c.entity, c.entityId, c.field) ?: 0
                if (c.rev <= known) return
                val pending = sync.pendingFor(c.entity, c.entityId, c.field)
                if (pending.isNotEmpty()) {
                    // Our own edit is still on its way; the Mac will find the clash and keep both.
                    if (c.device == deviceId) sync.upsert(SyncField(c.entity, c.entityId, c.field, c.recordingId, c.rev))
                    return
                }
                sync.upsert(SyncField(c.entity, c.entityId, c.field, c.recordingId, c.rev))
                if (c.device != deviceId || c.field.isNotEmpty()) setLocal(c)
            }
        }
    }

    private suspend fun removeLocal(c: SyncChange) {
        when (c.entity) {
            // Notes deleted on the Mac don't take the phone's audio with them.
            Entities.RECORDING -> Unit
            Entities.SEGMENT -> {
                dao.deleteSegments(listOf(c.entityId))
                searchDao.clearRef(c.entityId, "segment")
            }
            Entities.SPEAKER -> {
                dao.deleteSpeaker(c.entityId)
                reindexSpeakers(c.recordingId)
            }
            Entities.BOOKMARK -> {
                dao.deleteBookmark(c.entityId)
                reindexBookmarks(c.recordingId)
            }
            Entities.TASK -> {
                dao.deleteTask(c.entityId)
                reindexTasks(c.recordingId)
            }
            Entities.SUMMARY -> Unit
        }
    }

    private suspend fun setLocal(c: SyncChange) {
        val value = c.value
        val recording = if (c.recordingId.isEmpty()) null else dao.recording(c.recordingId) ?: return
        when (c.entity) {
            Entities.RECORDING -> if (recording != null) when (c.field) {
                "title" -> if (!value.isNullOrBlank() && value != recording.title) {
                    dao.update(recording.copy(title = value, titled = true))
                    reindex(recording.id, "title", listOf(Triple(recording.id, 0L, value)))
                }
                "note" -> if (value.orEmpty() != recording.note) {
                    dao.update(recording.copy(note = value.orEmpty(), noteUpdatedAt = now()))
                    reindex(recording.id, "note", listOf(Triple(recording.id, 0L, value.orEmpty())))
                }
            }
            Entities.SEGMENT -> {
                val s = dao.segment(c.entityId) ?: return
                when (c.field) {
                    "text" -> if (!value.isNullOrBlank() && value != s.text) {
                        dao.upsertSegments(listOf(s.copy(text = value, edited = true)))
                        indexSegment(s.copy(text = value))
                        refreshExcerpt(s.recordingId)
                    }
                    "speaker" -> if (value != s.speakerId) dao.upsertSegments(listOf(s.copy(speakerId = value, speakerEdited = true)))
                }
            }
            Entities.SPEAKER -> {
                val s = dao.speaker(c.entityId) ?: SpeakerRow(c.entityId, c.recordingId, (dao.speakers(c.recordingId).maxOfOrNull { it.number } ?: 0) + 1)
                when (c.field) {
                    "name" -> dao.upsert(s.copy(name = value?.takeIf { it.isNotBlank() }))
                    "label" -> dao.upsert(s.copy(number = value?.toIntOrNull() ?: s.number))
                }
                reindexSpeakers(c.recordingId)
            }
            Entities.BOOKMARK -> {
                val b = dao.bookmark(c.entityId) ?: BookmarkRow(c.entityId, c.recordingId, 0, "", now())
                when (c.field) {
                    "time" -> dao.upsert(b.copy(timeMs = value?.toLongOrNull() ?: b.timeMs))
                    "label" -> dao.upsert(b.copy(label = value.orEmpty()))
                }
                reindexBookmarks(c.recordingId)
            }
            Entities.TASK -> {
                val t = dao.task(c.entityId) ?: TaskRow(c.entityId, c.recordingId.ifEmpty { null }, null, null, "", false, now(), now())
                when (c.field) {
                    "text" -> if (!value.isNullOrBlank()) dao.upsert(t.copy(text = value, updatedAt = now()))
                    "done" -> dao.upsert(t.copy(done = value == "true", updatedAt = now()))
                    "link" -> runCatching { JSON.decodeFromString(TaskLink.serializer(), value.orEmpty()) }.getOrNull()
                        ?.let { dao.upsert(t.copy(timeMs = it.timeMs, segmentId = it.segmentId)) }
                }
                reindexTasks(t.recordingId)
            }
        }
    }

    /** Settles a clash with [value], which both sides then have. */
    suspend fun resolveConflict(conflict: ConflictRow, value: String?) = change {
        sync.deleteConflict(conflict.entity, conflict.entityId, conflict.field)
        sync.upsert(SyncField(conflict.entity, conflict.entityId, conflict.field, conflict.recordingId, conflict.rev))
        setLocal(SyncChange(0, "set", conflict.entity, conflict.entityId, conflict.recordingId, conflict.field, value))
        push(conflict.entity, conflict.entityId, conflict.recordingId, conflict.field, value)
    }

    fun recordings(): Flow<List<Recording>> = dao.recordings()

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun newId(): String = UUID.randomUUID().toString()

        /** "Tuesday, 14:05": says when, claims nothing about what. */
        fun neutralTitle(startedAt: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
            val t = Instant.ofEpochMilli(startedAt).atZone(zone)
            val day = t.format(DateTimeFormatter.ofPattern("EEEE", locale)).replaceFirstChar { it.titlecase(locale) }
            return "$day, ${t.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))}"
        }

        fun packWords(words: List<Word>): String = words.joinToString("\n") { "${it.startMs},${it.endMs},${it.text}" }

        fun unpackWords(packed: String): List<Word> = if (packed.isEmpty()) emptyList() else packed.split('\n').mapNotNull {
            val f = it.split(',', limit = 3)
            if (f.size < 3) null else Word(f[0].toLong(), f[1].toLong(), f[2])
        }
    }
}

@Serializable
data class SummaryWire(
    val revision: Int,
    val model: String,
    val createdAt: Long,
    val recap: String,
    val decisions: List<SummaryLine>,
    val questions: List<SummaryLine>,
    val actions: List<SummaryLine>,
) {
    companion object {
        fun lines(json: String): List<SummaryLine> =
            runCatching { Library.JSON.decodeFromString<List<SummaryLine>>(json) }.getOrDefault(emptyList())

        fun of(s: SummaryRow) = SummaryWire(s.revision, s.model, s.createdAt, s.recap, lines(s.decisions), lines(s.questions), lines(s.actions))
    }
}
