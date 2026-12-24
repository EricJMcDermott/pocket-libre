package org.pocketlibre.todotest.evaluate

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.pocketlibre.todotest.core.Fault
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.Merger
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Prompt
import org.pocketlibre.todotest.core.Splitter
import org.pocketlibre.todotest.core.Todo
import org.pocketlibre.todotest.core.TranscriptReader
import org.pocketlibre.todotest.engine.TodoModel
import java.io.File
import kotlin.system.exitProcess

@Serializable
private data class Answered(
    val model: String, val prompt: Int, val transcript: String, val parts: Int, val milliseconds: List<Long>, val readTokens: List<Int>, val estimated: List<Int>,
    val writtenTokens: List<Int>, val faults: List<Fault>, val todos: List<Todo>, val raw: List<String>,
)

private val numbered = Regex("""^s(\d+) \| (.*?) \| (.*)$""")

/** Either numbered lines ("s1 | Speaker 1 | …") or anything the app itself can open. */
private fun lines(text: String): List<Line> {
    val rows = text.trim().lines()
    if (!numbered.matches(rows.first())) return TranscriptReader.read(text)
    return rows.map { row -> numbered.matchEntire(row)!!.destructured.let { (number, speaker, said) -> Line(number.toInt(), said, speaker) } }
}

/**
 * Runs the app's own prompt, splitting and parsing with a real model on this computer's processor.
 *
 * usage: evaluate MODEL_FOLDER SAMPLES_FOLDER OUT.jsonl MODEL_ID[,…] TRANSCRIPT[,…]
 *
 * SAMPLES_FOLDER holds transcripts/NAME.txt and, if there is one, answer-keys/NAME.json. A name starts with its
 * language code. The match by line that is printed is only a first look; the wording has to be read by a person.
 */
fun main(args: Array<String>) {
    if (args.size != 5) {
        println("usage: evaluate MODEL_FOLDER SAMPLES_FOLDER OUT.jsonl MODEL_ID[,…] TRANSCRIPT[,…]")
        exitProcess(2)
    }
    val (models, samples, out) = args.take(3).map(::File)
    for (id in args[3].split(',')) {
        val spec = Models.of(id)
        val cache = File(models, "prepared-$id").apply { mkdirs() }
        TodoModel.load(File(models, spec.file).path, gpu = false, cache.path).use { model ->
            println("=== ${spec.name}, prompt ${Prompt.VERSION}, loaded in ${model.loadMilliseconds} ms")
            for (name in args[4].split(',')) {
                val all = lines(File(samples, "transcripts/$name.txt").readText())
                val parts = Splitter().split(all)
                val replies = parts.map { model.find(it, Language.of(name)!!) }
                val todos = Merger.merge(replies.flatMap { it.answer.todos })
                val answered = Answered(
                    id, Prompt.VERSION, name, parts.size, replies.map { it.milliseconds }, replies.map { it.readTokens }, parts.map { part -> part.lines.sumOf { Splitter.estimate(it) } },
                    replies.map { it.writtenTokens }, replies.flatMap { it.answer.faults }, todos, replies.map { it.raw },
                )
                out.appendText(Json.encodeToString(answered) + "\n")
                show(name, answered, all, File(samples, "answer-keys/$name.json"))
            }
        }
    }
}

private fun show(name: String, answered: Answered, lines: List<Line>, key: File) {
    val truths = if (!key.exists()) emptyList() else (Json.parseToJsonElement(key.readText()).jsonObject["todos"] as JsonArray).map { item ->
        item.jsonObject.getValue("task").jsonPrimitive.content to item.jsonObject.getValue("lines").jsonArray.map { it.jsonPrimitive.content.drop(1).toInt() }
    }
    println("--- $name: ${answered.todos.size} suggested, ${truths.size} in the key, ${answered.parts} part(s), ${answered.milliseconds} ms, tokens ${answered.readTokens}+${answered.writtenTokens} ${answered.faults}")
    for (todo in answered.todos) {
        val hits = truths.filter { todo.line in it.second }.map { it.first }
        println("  s${todo.line} ${todo.task}   ${if (hits.isEmpty()) "?? ${lines.first { it.number == todo.line }.text}" else "= $hits"}")
    }
    truths.filter { truth -> answered.todos.none { it.line in truth.second } }.forEach { println("  not by line: ${it.first} ${it.second}") }
}
