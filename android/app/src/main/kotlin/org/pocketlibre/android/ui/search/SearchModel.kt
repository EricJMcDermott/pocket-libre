package org.pocketlibre.android.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.ui.common.Words

@OptIn(ExperimentalCoroutinesApi::class)
class SearchModel(private val library: Library) : ViewModel() {
    private val query = MutableStateFlow("")
    private val current = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = current.asStateFlow()

    init {
        viewModelScope.launch {
            query.collectLatest { q ->
                if (q.isBlank()) { current.update { it.copy(results = null) }; return@collectLatest }
                delay(120)
                val results = library.search(q).map { r ->
                    Result(
                        r.recording.id, r.recording.title, "${Words.day(r.recording.startedAt)}, ${Words.time(r.recording.startedAt)}",
                        r.hits.filter { it.kind != "title" }.map { Hit(it.timeMs.takeIf { _ -> it.kind == "segment" || it.kind == "bookmark" }, label(it.kind), it.snippet.replace('\n', ' ')) },
                    )
                }
                current.update { it.copy(results = results) }
            }
        }
    }

    private fun label(kind: String) = when (kind) {
        "note" -> "Note"
        "tag" -> "Tag"
        "speaker" -> "Speaker"
        "task" -> "Task"
        "summary" -> "Summary"
        else -> null
    }

    fun search(q: String) {
        current.update { it.copy(query = q) }
        query.value = q
    }
}
