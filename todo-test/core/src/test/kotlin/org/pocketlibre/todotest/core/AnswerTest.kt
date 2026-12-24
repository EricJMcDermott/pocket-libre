package org.pocketlibre.todotest.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerTest {
    private val part = Part(0, (10..14).map { Line(it, "Zeile $it") }, 0)
    private fun read(raw: String) = AnswerReader.read(raw, part)

    @Test fun `a clean answer`() = assertEquals(Answer(listOf(Todo("Anna anrufen", 12)), emptyList()), read("""{"todos":[{"line":"s12","task":"Anna anrufen"}]}"""))

    @Test fun `an empty list is an answer, not a fault`() = assertEquals(Answer(emptyList(), emptyList()), read("""{"todos":[]}"""))

    @Test fun `stray thoughts and fences around it do no harm`() {
        val wanted = listOf(Todo("Say \"hi\" to {Bo}", 11))
        val body = """{"todos":[{"line":"s11","task":"Say \"hi\" to {Bo}"}]}"""
        assertEquals(wanted, read("</think>\n```json\n$body\n```").todos)
        assertEquals(wanted, read("<think>{\"todos\":[1]}</think>$body").todos)
    }

    @Test fun `made-up lines and empty tasks are dropped and reported`() {
        val answer = read("""{"todos":[{"line":"s99","task":"A"},{"line":"s10","task":" - "},{"line":13,"task":"B"},{"task":"C"}]}""")
        assertEquals(listOf(Todo("B", 13)), answer.todos)
        assertEquals(listOf(Fault.UNKNOWN_LINE, Fault.EMPTY_TASK, Fault.UNKNOWN_LINE), answer.faults)
    }

    @Test fun `only what is still open becomes a to-do`() {
        val answer = read("""{"todos":[{"task":"A","line":"s10","status":"done"},{"task":"B","line":"s11","status":"cancelled"},{"task":"C","line":"s12","status":"idea"},{"task":"D","line":"s13","status":"open"}]}""")
        assertEquals(Answer(listOf(Todo("D", 13)), emptyList(), done = listOf(Todo("A", 10))), answer)
    }

    @Test fun `what is called done is kept apart, without counting as a fault when it is unusable`() {
        val answer = read("""{"todos":[{"task":"A","line":"s99","status":"done"},{"task":" ","line":"s10","status":"done"},{"task":"Write to the caretaker about the heating","line":"s11","status":"done"},{"task":"B","line":"s12","status":"done"}]}""")
        assertEquals(Answer(emptyList(), emptyList(), listOf(Todo("B", 12))), answer)
        val open = listOf(Todo("Kuchen am Freitag backen", 30))
        assertEquals("open in one part and done in the next is shown once", listOf(Todo("Rechnung zahlen", 30)), Merger.done(listOf(Todo("Kuchen backen am Freitag", 30), Todo("Rechnung zahlen", 30), Todo("Rechnung zahlen", 31)), open))
    }

    @Test fun `a to-do copied from the examples is dropped unless the transcript speaks of it`() {
        val raw = """{"todos":[{"task":"Write to the caretaker about the heating","line":"s10","status":"open"}]}"""
        assertEquals(Answer(emptyList(), listOf(Fault.COPIED_EXAMPLE)), read(raw))
        val heating = Part(0, listOf(Line(10, "I'll write to the caretaker, the heating is cold again.")), 0)
        assertEquals(1, AnswerReader.read(raw, heating).todos.size)
    }

    @Test fun `broken answers are faults`() {
        assertEquals(listOf(Fault.CUT_OFF), read("""{"todos":[{"line":"s10","ta""").faults)
        assertEquals(Answer(listOf(Todo("A {x}", 10)), listOf(Fault.CUT_OFF)), read("""{"todos":[{"task":"A {x}","line":"s10","status":"open"},{"task":"B {y} C"""))
        assertEquals(listOf(Fault.NOT_JSON), read("Es gibt keine Aufgaben.").faults)
        assertEquals(listOf(Fault.NOT_JSON), read("""{"tasks":[]}""").faults)
    }

    @Test fun `the overlap does not double a to-do, but two on one line stay two`() {
        val merged = Merger.merge(listOf(Todo("Frau Keller das Angebot schicken", 40), Todo("Angebot an Frau Keller schicken", 41), Todo("Peter anrufen", 41), Todo("Angebot an Frau Keller schicken", 90)))
        assertEquals(listOf(40, 41, 90), merged.map { it.line })
    }

    @Test fun `prompt and schema only know the lines that were shown`() {
        val schema = Json.parseToJsonElement(Prompt.schema(part)).jsonObject.toString()
        assertTrue("\"s10\",\"s11\",\"s12\",\"s13\",\"s14\"" in schema)
        assertEquals("s10 Zeile 10\ns11 Zeile 11", Prompt.shown(part).lines().take(2).joinToString("\n"))
        assertEquals("s3 Eva: Gut.", Prompt.render(Line(3, "Gut.", "Eva")))
        for (language in Language.entries) {
            val example = Prompt.example(language)
            val seen = Part(0, example.transcript.lines().mapIndexed { i, said -> Line(i + 1, said) }, 0)
            assertEquals(listOf(4, 6), AnswerReader.read(example.answer, seen).todos.map { it.line })
            assertTrue(Prompt.message(part, language).lines().containsAll(listOf("s10 Zeile 10", "s14 Zeile 14", "s1 ${example.transcript.lines()[0].drop(3)}")))
        }
    }
}
