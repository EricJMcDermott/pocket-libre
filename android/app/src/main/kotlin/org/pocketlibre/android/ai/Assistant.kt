package org.pocketlibre.android.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pocketlibre.android.data.ChatMessage
import org.pocketlibre.android.data.ChatThread
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SegmentRow
import org.pocketlibre.android.data.SummaryLine
import org.pocketlibre.android.data.SummaryRow
import org.pocketlibre.core.ai.AiException
import org.pocketlibre.core.ai.AiFailure
import org.pocketlibre.core.ai.AnthropicClient
import org.pocketlibre.core.ai.ChatTurn
import org.pocketlibre.core.ai.CostEstimate
import org.pocketlibre.core.ai.MeetingScope
import org.pocketlibre.core.ai.ModelRequest
import org.pocketlibre.core.ai.Passage
import org.pocketlibre.core.ai.Prompts
import org.pocketlibre.core.ai.StreamEvent
import org.pocketlibre.core.ai.SummaryFormat
import org.pocketlibre.core.ai.SummaryItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Exactly what would be sent, worked out before anything is. */
data class SendPlan(
    val included: List<Recording>,
    /** Left out because they are marked to stay on this phone. */
    val kept: List<Recording>,
    /** Left out because there is no transcript yet. */
    val untranscribed: List<Recording>,
    val requests: List<ModelRequest>,
    val passages: List<Passage>,
    /** Only passages that match the question, not the whole conversation. */
    val excerptsOnly: Boolean,
    val cost: String,
    val model: String,
    val question: String? = null,
) {
    val preview: String get() = requests.joinToString("\n\n") { r -> r.system + "\n\n" + r.turns.joinToString("\n\n") { it.text } }
    val empty: Boolean get() = passages.isEmpty()
}

data class Answering(
    val threadId: String? = null,
    val text: String = "",
    val passages: List<Passage> = emptyList(),
    val running: Boolean = false,
    val failure: AiException? = null,
    val failedPlan: SendPlan? = null,
)

data class Summarizing(val recordingId: String? = null, val step: Int = 0, val steps: Int = 0, val failure: AiException? = null) {
    val running: Boolean get() = recordingId != null && failure == null
}

/**
 * Questions and summaries through Claude, only ever on request.
 *
 * A plan is made on the phone and shown first; [ask] and [summarize] send
 * that plan and nothing else. Nothing here retries by itself.
 */
class Assistant(
    private val scope: CoroutineScope,
    private val library: Library,
    private val prefs: Prefs,
    private val client: AnthropicClient = AnthropicClient(),
    private val budgetChars: Int = 240_000,
) {
    private val dao = library.dao
    private val answer = MutableStateFlow(Answering())
    val answering: StateFlow<Answering> = answer.asStateFlow()
    private val summary = MutableStateFlow(Summarizing())
    val summarizing: StateFlow<Summarizing> = summary.asStateFlow()
    private var askJob: Job? = null
    private var summaryJob: Job? = null

    suspend fun check() {
        val key = prefs.aiKey() ?: throw AiException(AiFailure.BAD_KEY)
        client.check(key, prefs.settings.value.aiModel)
    }

    suspend fun thread(recordingIds: List<String>): ChatThread {
        val ids = recordingIds.sorted().joinToString(",")
        return dao.threadFor(ids) ?: ChatThread(Library.newId(), ids, System.currentTimeMillis()).also { dao.insert(it) }
    }

    suspend fun clear(threadId: String) {
        askJob?.cancel()
        dao.deleteMessagesOf(threadId)
        answer.value = Answering()
    }

    private suspend fun scope(recording: Recording, rows: List<SegmentRow>, firstId: Int): MeetingScope {
        val names = dao.speakers(recording.id).associate { it.id to it.display }
        val date = Instant.ofEpochMilli(recording.startedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        return MeetingScope(recording.id, recording.title, date, rows.mapIndexed { i, s -> Passage("s${firstId + i}", s.id, recording.id, s.startMs, s.speakerId?.let(names::get), s.text) })
    }

    private data class Sorted(val usable: List<Recording>, val kept: List<Recording>, val untranscribed: List<Recording>)

    private suspend fun sort(ids: List<String>): Sorted {
        val all = ids.mapNotNull { dao.recording(it) }.sortedBy { it.startedAt }
        val (kept, open) = all.partition { it.keepLocal }
        val (blank, usable) = open.partition { it.excerpt.isEmpty() }
        return Sorted(usable, kept, blank)
    }

    suspend fun planAsk(recordingIds: List<String>, question: String, thread: ChatThread? = null): SendPlan {
        val (usable, kept, blank) = sort(recordingIds)
        val all = usable.associateWith { dao.segments(it.id, it.revision) }
        val whole = all.values.sumOf { rows -> rows.sumOf { it.text.length + 24 } } <= budgetChars
        val chosen = if (whole) all else {
            val matching = library.relevant(question, usable.map { it.id })
            // Nothing in common with the question: how each conversation began is still something to go on.
            all.mapValues { (r, rows) -> matching[r.id].orEmpty().ifEmpty { rows.take(20) } }
        }
        var next = 1
        val scopes = chosen.filterValues { it.isNotEmpty() }.map { (r, rows) -> scope(r, rows, next).also { next += rows.size } }
        val history = thread?.let { t ->
            val messages = dao.messages(t.id).filter { it.status == ChatMessage.COMPLETE && it.text.isNotBlank() }.takeLast(8)
            // Old labels mean other passages now, so they are taken out.
            messages.map { ChatTurn(it.fromUser, it.text.replace(LABEL, "")) }.dropWhile { !it.fromUser }
        }.orEmpty()
        val turns = history + ChatTurn(true, Prompts.ask(scopes, question))
        val request = ModelRequest(Prompts.ASK_SYSTEM, turns, ASK_TOKENS)
        return SendPlan(
            usable, kept, blank, listOf(request), scopes.flatMap { it.passages }, !whole,
            CostEstimate.describe(request.system.length + turns.sumOf { it.text.length }, 1_500), prefs.settings.value.aiModel, question.trim(),
        )
    }

    suspend fun planSummary(recordingId: String): SendPlan {
        val (usable, kept, blank) = sort(listOf(recordingId))
        val meeting = usable.firstOrNull()?.let { r -> scope(r, dao.segments(r.id, r.revision), 1) }
        val parts = meeting?.let { Prompts.chunk(it.passages, budgetChars) }.orEmpty()
        val requests = when {
            meeting == null -> emptyList()
            parts.size == 1 -> listOf(summaryRequest(Prompts.excerpts(listOf(meeting))))
            else -> parts.map { ModelRequest(Prompts.CHUNK_SYSTEM, listOf(ChatTurn(true, Prompts.excerpts(listOf(meeting.copy(passages = it))))), CHUNK_TOKENS) }
        }
        val input = requests.sumOf { r -> r.system.length + r.turns.sumOf { it.text.length } } + if (parts.size > 1) parts.size * 6_000 else 0
        return SendPlan(
            usable, kept, blank, requests, meeting?.passages.orEmpty(), false,
            CostEstimate.describe(input, 2_000 * requests.size.coerceAtLeast(1)), prefs.settings.value.aiModel,
        )
    }

    private fun summaryRequest(material: String) = ModelRequest(Prompts.SUMMARY_SYSTEM, listOf(ChatTurn(true, "Write the record of this conversation.\n\n$material")), SUMMARY_TOKENS, SummaryFormat.SCHEMA)

    private suspend fun allowed(plan: SendPlan): String {
        // Checked again here, since a recording can be marked after the plan was made.
        for (id in plan.passages.map { it.recordingId }.distinct()) {
            if (dao.recording(id)?.keepLocal != false) throw AiException(AiFailure.INVALID, "This recording stays on your phone.")
        }
        return prefs.aiKey() ?: throw AiException(AiFailure.BAD_KEY)
    }

    /** [repeat] when the question is already in the chat, after a failure. */
    fun ask(thread: ChatThread, plan: SendPlan, repeat: Boolean = false) {
        if (answer.value.running) return
        answer.value = Answering(thread.id, passages = plan.passages, running = true)
        askJob = scope.launch {
            val text = StringBuilder()
            var status = ChatMessage.INTERRUPTED
            var failure: AiException? = null
            try {
                if (!repeat) dao.upsert(ChatMessage(Library.newId(), thread.id, true, plan.question.orEmpty(), ChatMessage.COMPLETE, null, System.currentTimeMillis()))
                client.stream(allowed(plan), plan.model, plan.requests.single()).collect { event ->
                    when (event) {
                        is StreamEvent.Text -> {
                            text.append(event.delta)
                            answer.update { it.copy(text = text.toString()) }
                        }
                        is StreamEvent.Done -> if (!event.truncated) status = ChatMessage.COMPLETE
                    }
                }
            } catch (e: AiException) {
                // Stopping breaks the connection too, but that is no failure.
                currentCoroutineContext().ensureActive()
                failure = e
            } finally {
                withContext(NonCancellable) {
                    if (text.isNotBlank()) {
                        val used = plan.passages.filter { "[${it.id}" in text || " ${it.id}" in text || ",${it.id}" in text }
                        dao.upsert(
                            ChatMessage(
                                Library.newId(), thread.id, false, text.toString().trim(), status, plan.model, System.currentTimeMillis(),
                                used.joinToString("\n") { "${it.id}\t${it.recordingId}\t${it.segmentId}\t${it.startMs}" },
                            ),
                        )
                    }
                    answer.value = Answering(thread.id, failure = failure, failedPlan = plan.takeIf { failure != null && text.isBlank() })
                }
            }
        }
    }

    fun stopAnswer() { askJob?.cancel() }
    fun dismissFailure() { answer.update { it.copy(failure = null, failedPlan = null) } }

    fun summarize(plan: SendPlan) {
        val recording = plan.included.firstOrNull() ?: return
        if (summary.value.running) return
        summary.value = Summarizing(recording.id, 0, plan.requests.size + if (plan.requests.size > 1) 1 else 0)
        summaryJob = scope.launch {
            try {
                val key = allowed(plan)
                suspend fun complete(request: ModelRequest): String {
                    val text = StringBuilder()
                    var truncated = false
                    client.stream(key, plan.model, request).collect {
                        when (it) {
                            is StreamEvent.Text -> text.append(it.delta)
                            is StreamEvent.Done -> truncated = it.truncated
                        }
                    }
                    if (truncated && request.schema != null) throw AiException(AiFailure.INTERRUPTED)
                    summary.update { it.copy(step = it.step + 1) }
                    return text.toString()
                }
                val result = if (plan.requests.size == 1) complete(plan.requests.single()) else {
                    val notes = plan.requests.mapIndexed { i, r -> "<part number=\"${i + 1}\">\n${complete(r)}\n</part>" }
                    complete(summaryRequest(notes.joinToString("\n")))
                }
                val parsed = SummaryFormat.parse(result, plan.passages.map { it.id }.toSet())
                val segments = plan.passages.associate { it.id to it.segmentId }
                fun lines(items: List<SummaryItem>) = Library.JSON.encodeToString(items.map { i -> SummaryLine(i.text, i.sources.mapNotNull(segments::get)) })
                library.saveSummary(
                    SummaryRow(
                        Library.newId(), recording.id, recording.revision, plan.model, System.currentTimeMillis(),
                        parsed.recap, lines(parsed.decisions), lines(parsed.questions), lines(parsed.actions),
                    ),
                )
                summary.value = Summarizing()
            } catch (e: CancellationException) {
                summary.value = Summarizing()
                throw e
            } catch (e: AiException) {
                if (isActive) summary.value = Summarizing(recording.id, failure = e) else summary.value = Summarizing()
            }
        }
    }

    fun stopSummary() { summaryJob?.cancel() }
    fun dismissSummaryFailure() { summary.value = Summarizing() }

    companion object {
        private const val ASK_TOKENS = 8_000
        private const val SUMMARY_TOKENS = 12_000
        private const val CHUNK_TOKENS = 8_000
        private val LABEL = Regex("""\s?\[s\d+(?:\s*[,;]\s*s\d+)*]""", RegexOption.IGNORE_CASE)

        fun explain(e: AiException): String = when (e.failure) {
            AiFailure.OFFLINE -> "You're offline. Claude needs an internet connection; everything else works without one."
            AiFailure.BAD_KEY -> "Anthropic didn't accept your key. Check it in Settings."
            AiFailure.NO_CREDIT -> "Your Anthropic account has no credit left. Add some at console.anthropic.com."
            AiFailure.MODEL_UNAVAILABLE -> "Your account can't use this model. Choose another one in Settings."
            AiFailure.RATE_LIMITED -> "Too many requests just now." + (e.retryAfterSeconds?.let { " Try again in $it seconds." } ?: " Try again in a minute.")
            AiFailure.OVERLOADED -> "Claude is very busy right now. Try again in a few minutes."
            AiFailure.TIMEOUT -> "Claude took too long to answer. If you try again, you may be charged twice."
            AiFailure.INTERRUPTED -> "The connection broke off. If you try again, you may be charged twice."
            AiFailure.REFUSED -> "Claude declined to answer this."
            AiFailure.TOO_LONG -> "This is too much for one request. Ask about fewer recordings."
            AiFailure.INVALID, AiFailure.OTHER -> e.detail ?: "Something went wrong at Anthropic. Try again later."
        }
    }
}
