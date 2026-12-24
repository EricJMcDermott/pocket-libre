package org.pocketlibre.todotest.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
    private fun transcript(id: String, language: Language = Language.GERMAN, practice: Boolean = false) =
        Transcript(id, "Geheimer Titel", language, 0, (1..20).map { Line(it, "Geheime Zeile $it") }, practice = practice)

    private fun run(id: String, transcript: String, model: String, vararg todos: Pair<String, Int>, started: Long = 1) = Run(
        id, transcript, model, started, finished = started + 1, chip = Chip.GPU, loadMilliseconds = 9_000, totalParts = 1,
        parts = listOf(PartResult(0, 20, 12_000, 900, 40, 300.0, 12.0, raw = "Geheime Antwort")),
        suggestions = todos.mapIndexed { i, (task, line) -> Suggestion("$id-$i", task, line) }, vitals = Vitals(3_000, 2_000, 900, 1),
    )

    private val gemma = "gemma-4-e2b"
    private val qwen = "qwen3.5-0.8b"

    @Test fun `two models finding the same to-do share it, and a model that didn't misses it`() {
        var book = Book(listOf(transcript("t")), listOf(run("a", "t", gemma, "Angebot an Frau Keller schicken" to 5, "Peter anrufen" to 9), run("b", "t", qwen, "Frau Keller das Angebot senden" to 6)))
        book = Marks.right(book, "a", "a-0", "x1")
        book = Marks.right(book, "a", "a-1", "x2")
        book = Marks.right(book, "b", "b-0", "x3")
        assertEquals(listOf("x1", "x2"), book.transcript("t")!!.truths.map { it.id })
        book = Marks.checked(book, "t", true)
        val (first, second) = Scores.of(book)
        assertEquals(1.0, first.shareFound!!, 0.0)
        assertEquals(1.0, second.shareRight!!, 0.0)
        assertEquals(0.5, second.shareFound!!, 0.0)
    }

    @Test fun `changing right to wrong takes the to-do away again, unless another model still has it`() {
        var book = Book(listOf(transcript("t")), listOf(run("a", "t", gemma, "Peter anrufen" to 9), run("b", "t", qwen, "Peter anrufen" to 9)))
        book = Marks.right(Marks.right(book, "a", "a-0", "x1"), "b", "b-0", "x2")
        book = Marks.wrong(book, "a", "a-0")
        assertEquals(1, book.transcript("t")!!.truths.size)
        book = Marks.wrong(book, "b", "b-0")
        assertEquals(0, book.transcript("t")!!.truths.size)
    }

    @Test fun `a match can be corrected`() {
        var book = Book(listOf(transcript("t")), listOf(run("a", "t", gemma, "Peter anrufen" to 9)))
        book = Marks.missed(book, "t", "Peter anrufen und fragen", 9, "m1")
        book = Marks.right(book, "a", "a-0", "x1")
        assertEquals("m1", book.run("a")!!.suggestions[0].truth)
        book = Marks.link(book, "a", "a-0", null, "x2")
        assertEquals(listOf("m1", "x2"), book.transcript("t")!!.truths.map { it.id })
        book = Marks.link(book, "a", "a-0", "m1", "x3")
        assertEquals(listOf("m1"), book.transcript("t")!!.truths.map { it.id })
        book = Marks.removeMissed(book, "t", "m1")
        assertEquals("still counted by a suggestion", 1, book.transcript("t")!!.truths.size)
        assertEquals(0, Marks.wrong(book, "a", "a-0").transcript("t")!!.truths.size)
    }

    @Test fun `time is counted per five minutes of speech, however many parts that takes`() {
        val long = transcript("t").copy(lines = (1..40).map { Line(it, "x".repeat(100)) })
        val run = run("a", "t", gemma).let { it.copy(totalParts = 2, parts = it.parts + it.parts) }
        assertEquals(24_000, Scores.of(Book(listOf(long), listOf(run))).single().paces.single().fiveMinutesMs)
        val short = Scores.of(Book(listOf(transcript("t")), listOf(run("a", "t", gemma)))).single().paces.single()
        assertEquals("a very short one counts as one full part", 26_666, short.fiveMinutesMs)
    }

    @Test fun `share found needs a checked transcript, and repeats don't add up`() {
        var book = Book(listOf(transcript("t")), listOf(run("a", "t", gemma, "Peter anrufen" to 9, "Den Peter anrufen" to 10)))
        assertEquals(1, Scores.of(book).single().unmarked)
        assertNull(Scores.of(book).single().shareRight)
        book = Marks.right(Marks.right(book, "a", "a-0", "x1"), "a", "a-1", "x2")
        assertNull(Scores.of(book).single().shareFound)
        assertEquals(0.5, Scores.of(book).single().shareRight!!, 0.0)
        book = Marks.missed(Marks.checked(book, "t", true), "t", "Rechnung zahlen", 15, "m")
        assertEquals(0.5, Scores.of(book).single().shareFound!!, 0.0)
    }

    @Test fun `empty transcripts, repeated runs and practice`() {
        var book = Book(
            listOf(transcript("t"), transcript("p", practice = true)),
            listOf(run("a", "t", gemma, "Quatsch" to 2, started = 1), run("b", "t", gemma, started = 5), run("c", "p", gemma, "Übung" to 1)),
        )
        book = Marks.checked(Marks.wrong(book, "a", "a-0"), "t", true)
        val score = Scores.of(book).single()
        assertEquals(1 to 1, score.empty to score.emptyKept)
        assertEquals(0, score.suggested)
    }

    @Test fun `the same words need judging only once`() {
        var book = Book(listOf(transcript("t")), listOf(run("a", "t", gemma, "Peter anrufen" to 9, "Unsinn" to 3), run("b", "t", qwen, "peter anrufen" to 9, "Unsinn" to 3, "Neues" to 4)))
        book = Marks.wrong(Marks.right(book, "a", "a-0", "x1"), "a", "a-1")
        book = Marks.carryOver(book, "b")
        assertEquals(listOf(Verdict.RIGHT, Verdict.WRONG, null), book.run("b")!!.suggestions.map { it.verdict })
        assertEquals("x1", book.run("b")!!.suggestions[0].truth)
    }

    @Test fun `what a model calls done is scored apart from what it suggests`() {
        val wrongly = run("a", "t", gemma, "Peter anrufen" to 9).copy(done = listOf(Suggestion("d0", "Kuchen backen", 5), Suggestion("d1", "Rechnung zahlen", 12)))
        var book = Marks.right(Book(listOf(transcript("t")), listOf(wrongly)), "a", "a-0", "x1")
        assertTrue("marking what is done is optional", book.run("a")!!.judged)
        book = Marks.checked(Marks.wrong(Marks.right(book, "a", "d0", "x2"), "a", "d1"), "t", true)
        val score = Scores.of(book).single()
        assertEquals(listOf(1, 1, 2, 1), listOf(score.suggested, score.right, score.truths, score.found))
        assertEquals(listOf(2, 2, 1, 2), listOf(score.saidDone, score.saidDoneMarked, score.stillToDo, score.foundWithDone))
        book = Marks.carryOver(book.copy(runs = book.runs + run("b", "t", qwen, "Kuchen backen" to 5)), "b")
        assertEquals("what is really to be done is a right suggestion elsewhere", "x2", book.run("b")!!.suggestions[0].truth)
        book = Marks.wrong(Marks.removeRun(book, "b"), "a", "d0")
        assertEquals(listOf("x1"), book.transcript("t")!!.truths.map { it.id })
    }

    @Test fun `the report keeps private words out unless asked`() {
        var book = Book(listOf(transcript("t"), transcript("p", practice = true)), listOf(run("a", "t", gemma, "Geheime Aufgabe" to 9).copy(failures = listOf(Failure(Trouble.RUN_FAILED, Chip.GPU, 0, "bad input \"Geheime Zeile\" at {Geheim}\nGeheim")), done = listOf(Suggestion("d", "Geheim erledigt", 4)), repeat = Repeat(1, 1, 0, true, raw = listOf("Geheime Wiederholung")))))
        book = Marks.missed(Marks.right(book, "a", "a-0", "x1"), "t", "Geheimer Nachtrag", 3, "m")
        val device = Device("Pixel 8", "16", 7_500, "0.1", "LiteRT-LM 0.21.0")
        val plain = Report.write(book, device, withText = false)
        assertFalse(plain, "eheim" in plain)
        assertTrue(plain, "right 1/1 (100 %)" in plain && "said done 1, marked 0" in plain && "repeats with the same answer 0/1" in plain)
        val full = Report.write(book, device, withText = true)
        for (word in listOf("Geheimer Titel", "Geheime Zeile 20", "Geheime Aufgabe", "Geheimer Nachtrag", "Geheime Antwort", "Geheim erledigt", "Geheime Wiederholung")) assertTrue(word, word in full)
        assertFalse("Practice stays out", "\"transcript\": 2" in full)
    }
}
