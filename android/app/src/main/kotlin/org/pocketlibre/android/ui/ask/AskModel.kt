package org.pocketlibre.android.ui.ask

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.pocketlibre.android.Graph
import org.pocketlibre.android.ai.Answering
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.ai.SendPlan
import org.pocketlibre.android.data.ChatMessage
import org.pocketlibre.android.data.ChatThread
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.core.ai.AiFailure

/** What a request contains, in words. */
fun SendPlan.contents(): List<String> = buildList {
    if (question != null) add("Your question")
    included.take(6).forEach { r ->
        add(if (excerptsOnly) "Parts of “${r.title}” that fit your question" else "The transcript of “${r.title}”, with speaker names (${Words.length(r.durationMs)})")
    }
    if (included.size > 6) add("and ${included.size - 6} more")
}

@OptIn(ExperimentalCoroutinesApi::class)
class AskModel(private val graph: Graph, private val ids: List<String>) : ViewModel() {
    private val dao = graph.library.dao
    private val thread = MutableStateFlow<ChatThread?>(null)

    /** The yes given to this chat, for as long as it is open. */
    private var approved = false
    val consent = MutableStateFlow<SendPlan?>(null)

    private val messages = thread.filterNotNull().flatMapLatest { dao.messagesFlow(it.id) }
    val state: StateFlow<AskState> = combine(messages, graph.assistant.answering, graph.library.recordings(), graph.prefs.settings) { said, answering, all, settings ->
        build(said, answering, all.associateBy { it.id }, settings.hasAiKey)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AskState(loaded = false))

    init { viewModelScope.launch { thread.value = graph.assistant.thread(ids) } }

    private fun build(said: List<ChatMessage>, answering: Answering, all: Map<String, Recording>, hasKey: Boolean): AskState {
        val chosen = ids.mapNotNull(all::get)
        val open = chosen.filter { !it.keepLocal }
        val usable = open.filter { it.excerpt.isNotEmpty() }
        val mine = answering.threadId == thread.value?.id
        val bubbles = said.map { m ->
            val cites = m.sources.lines().mapNotNull { line ->
                val f = line.split('\t')
                if (f.size < 4) null else f[0] to Cite(f[1], f[3].toLongOrNull() ?: 0, all[f[1]]?.title)
            }.filter { it.second.recordingId in all }.toMap()
            Bubble(m.id, m.fromUser, m.text, cites, interrupted = m.status == ChatMessage.INTERRUPTED)
        }
        val live = if (mine && answering.running) listOf(Bubble("live", false, answering.text, answering.passages.associate { it.id to Cite(it.recordingId, it.startMs, all[it.recordingId]?.title) }, streaming = true)) else emptyList()
        val failure = answering.failure?.takeIf { mine }
        val left = listOfNotNull(
            (chosen.size - open.size).takeIf { it > 0 }?.let { if (chosen.size == 1) "It never goes to Claude" else "${Words.count(it, "recording")} left out: never sent to Claude" },
            (open.size - usable.size).takeIf { it > 0 && chosen.size > 1 }?.let { "${Words.count(it, "recording")} left out: no transcript yet" },
        ).joinToString("\n")
        return AskState(
            about = if (chosen.size == 1) "About “${chosen[0].title}”" else "About ${usable.joinToString(", ") { "“${it.title}”" }}",
            left = left.ifEmpty { null }, nothing = usable.isEmpty(), hasKey = hasKey, bubbles = bubbles + live, running = mine && answering.running,
            problem = failure?.let(Assistant::explain), canRetry = mine && answering.failedPlan != null, toSettings = failure?.failure in setOf(AiFailure.BAD_KEY, AiFailure.MODEL_UNAVAILABLE),
        )
    }

    fun ask(question: String) {
        viewModelScope.launch {
            val plan = graph.assistant.planAsk(ids, question, thread.value)
            if (plan.empty) return@launch
            if (approved) send(plan) else consent.value = plan
        }
    }

    fun send(plan: SendPlan) {
        approved = true
        consent.value = null
        thread.value?.let { graph.assistant.ask(it, plan) }
    }

    fun retry() {
        val plan = graph.assistant.answering.value.failedPlan ?: return
        thread.value?.let { graph.assistant.ask(it, plan, repeat = true) }
    }

    fun stop() = graph.assistant.stopAnswer()
    fun dismiss() = graph.assistant.dismissFailure()
    fun clear() { approved = false; viewModelScope.launch { thread.value?.let { graph.assistant.clear(it.id) } } }
}
