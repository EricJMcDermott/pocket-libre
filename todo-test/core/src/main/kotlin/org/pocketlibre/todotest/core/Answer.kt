package org.pocketlibre.todotest.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class Todo(val task: String, val line: Int)

@Serializable
enum class Fault { NOT_JSON, CUT_OFF, UNKNOWN_LINE, EMPTY_TASK, COPIED_EXAMPLE }

/** [done] is what the model named but called finished. Sometimes it is wrong about that. */
data class Answer(val todos: List<Todo>, val faults: List<Fault>, val done: List<Todo> = emptyList())

object AnswerReader {
    private val json = Json { isLenient = true }
    private val thought = Regex("""<think>.*?</think>""", RegexOption.DOT_MATCHES_ALL)
    private val lineNumber = Regex("""^\D{0,6}(\d+)\D{0,2}$""")

    /** Only lines the model was shown count. A made-up one is dropped and reported, never moved to a likely place. */
    fun read(raw: String, part: Part): Answer {
        val text = thought.replace(raw, "").substringAfterLast("</think>")
        val start = text.indexOf('{')
        if (start < 0) return Answer(emptyList(), listOf(Fault.NOT_JSON))
        val whole = balanced(text, start)
        val body = whole ?: finished(text.substring(start)) ?: return Answer(emptyList(), listOf(Fault.CUT_OFF))
        val items = runCatching { (json.parseToJsonElement(body) as JsonObject)["todos"] as JsonArray }.getOrNull()
            ?: return Answer(emptyList(), listOf(Fault.NOT_JSON))
        val known = part.lines.mapTo(HashSet()) { it.number }
        val todos = mutableListOf<Todo>()
        val done = mutableListOf<Todo>()
        val faults = mutableListOf<Fault>()
        if (whole == null) faults += Fault.CUT_OFF
        for (item in items) {
            val fields = item as? JsonObject
            val task = (fields?.get("task") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val line = (fields?.get("line") as? JsonPrimitive)?.contentOrNull?.trim()
                ?.let { lineNumber.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            val status = (fields?.get("status") as? JsonPrimitive)?.contentOrNull
            when {
                status == Prompt.DONE -> if (line in known && task.any { it.isLetter() } && (task !in Prompt.exampleTasks || mentions(part, task))) done += Todo(task, line!!)
                // Naming what is dropped or just an idea keeps the model from calling it a to-do; it is of no further use.
                status != null && status != Prompt.OPEN -> Unit
                line == null || line !in known -> faults += Fault.UNKNOWN_LINE
                task.none { it.isLetter() } -> faults += Fault.EMPTY_TASK
                task in Prompt.exampleTasks && !mentions(part, task) -> faults += Fault.COPIED_EXAMPLE
                else -> todos += Todo(task, line)
            }
        }
        return Answer(todos, faults, done)
    }

    /** An answer that ran into the length limit still has whole items before the torn one. */
    private fun finished(text: String): String? = text.indices.reversed().asSequence()
        .filter { text[it] == '}' }
        .map { text.substring(0, it + 1) + "]}" }
        .firstOrNull { runCatching { json.parseToJsonElement(it) }.isSuccess }

    private fun mentions(part: Part, task: String): Boolean {
        val said = part.lines.joinToString(" ") { it.text }.lowercase()
        return task.lowercase().split(' ').any { it.length > 5 && it in said }
    }

    private fun balanced(text: String, start: Int): String? {
        var depth = 0
        var quoted = false
        var escaped = false
        for (index in start until text.length) {
            val char = text[index]
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                quoted -> Unit
                char == '{' -> depth++
                char == '}' -> if (--depth == 0) return text.substring(start, index + 1)
            }
        }
        return null
    }
}

/** Joins the answers of all parts and drops what the overlap, or the model itself, said twice. */
object Merger {
    private const val NEAR = 3

    fun merge(todos: List<Todo>): List<Todo> {
        val kept = mutableListOf<Todo>()
        for (todo in todos.sortedBy { it.line }) {
            if (kept.none { same(it, todo) }) kept += todo
        }
        return kept
    }

    /** What the model called done, without anything it also listed as open. */
    fun done(done: List<Todo>, open: List<Todo>) = merge(done).filter { item -> open.none { same(it, item) } }

    private fun same(a: Todo, b: Todo): Boolean {
        val distance = kotlin.math.abs(a.line - b.line)
        if (distance > NEAR) return false
        return similarity(a.task, b.task) >= if (distance == 0) 0.5 else 0.6
    }

    /** Share of the shorter task's words that the longer one has too. */
    fun similarity(a: String, b: String): Double {
        val left = words(a)
        val right = words(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        return left.intersect(right).size.toDouble() / minOf(left.size, right.size)
    }

    private fun words(text: String) = text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filterTo(HashSet()) { it.length > 2 }
}
