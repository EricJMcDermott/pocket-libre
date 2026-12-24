package org.pocketlibre.todotest.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    @Test fun `Pochette's text export loses its title and date and keeps names and times`() {
        val lines = TranscriptReader.read("Kitchen plans\n12 December 2026 · 12:04\n\nMarta\n[0:48] I'll call the plumber.\n[0:52] On Monday.\n\nEric\n[1:02:09] Good.\n")
        assertEquals(listOf(1, 2, 3), lines.map { it.number })
        assertEquals(listOf("Marta", "Marta", "Eric"), lines.map { it.speaker })
        assertEquals(listOf(48, 52, 3729), lines.map { it.seconds })
        assertEquals("I'll call the plumber.", lines[0].text)
    }

    @Test fun `without names the title is not mistaken for a speaker`() {
        val lines = TranscriptReader.read("Küche\n12. Dezember 2026 · 3:04\n\n[0:01] Hallo.\n[0:03] Na?")
        assertEquals(listOf(null, null), lines.map { it.speaker })
        assertEquals(2, lines.size)
    }

    @Test fun `Markdown notes and tasks above the transcript are left out`() {
        val lines = TranscriptReader.read("# Kitchen\n\n## Tasks\n\n- [ ] Buy paint\n\n## Transcript\n\n**Marta** · 0:48\nI'll call.\nOn Monday.\n\n**Eric** · 1:05\nGood.\n")
        assertEquals(listOf("I'll call.", "On Monday.", "Good."), lines.map { it.text })
        assertEquals(listOf("Marta", "Marta", "Eric"), lines.map { it.speaker })
        assertEquals(48, lines[0].seconds)
    }

    @Test fun `subtitles become lines`() {
        val lines = TranscriptReader.read("1\r\n00:00:48,000 --> 00:00:51,200\r\nMarta: I'll call\r\nthe plumber.\r\n\r\n2\r\n00:01:02,000 --> 00:01:03,000\r\nGood.\r\n")
        assertEquals(listOf("I'll call the plumber.", "Good."), lines.map { it.text })
        assertEquals(listOf("Marta", null), lines.map { it.speaker })
        assertEquals(listOf(48, 62), lines.map { it.seconds })
    }

    @Test fun `a colon alone does not make a speaker`() {
        assertEquals(listOf(null, null), TranscriptReader.read("Remember: call Anna.\nAnd then we go.").map { it.speaker })
        assertEquals(listOf("Anna", "Ben", "Anna", "Ben"), TranscriptReader.read("Anna: Hi.\nBen: Hi.\nAnna: So.\nBen: Yes.").map { it.speaker })
    }

    @Test fun `one long block is cut into lines that can be pointed at, and nothing is lost`() {
        val block = (1..60).joinToString(" ") { "Das ist der Satz mit der Nummer $it, und er ist nicht kurz." }
        val lines = TranscriptReader.read(block)
        assertTrue(lines.size > 15 && lines.all { it.text.length <= 320 })
        assertEquals(block, lines.joinToString(" ") { it.text })
        val endless = "wort ".repeat(400).trim()
        assertEquals(endless, TranscriptReader.read(endless).joinToString(" ") { it.text })
        assertTrue(TranscriptReader.read(endless).all { it.text.length <= 320 })
    }

    @Test fun `nothing in, nothing out`() {
        assertEquals(emptyList<Line>(), TranscriptReader.read(" \n\n"))
        assertNull(LanguageGuess.of(emptyList()))
    }

    @Test fun `language is guessed from small words`() {
        fun guess(text: String) = LanguageGuess.of(TranscriptReader.read(text))
        assertEquals(Language.GERMAN, guess("Ich rufe morgen den Installateur an, und dann sehen wir, ob das noch geht."))
        assertEquals(Language.ITALIAN, guess("Domani chiamo l'idraulico e poi vediamo se la cosa si può ancora fare."))
        assertEquals(Language.ENGLISH, guess("I'll call the plumber tomorrow and then we will see if it is still possible."))
    }

    @Test fun `parts cover every line, repeat only the overlap and stay near the limit`() {
        val lines = (1..400).map { Line(it, "Das hier ist eine ganz gewöhnliche Zeile mit ein paar Wörtern, Nummer $it.") }
        val parts = Splitter().split(lines)
        assertTrue(parts.size > 4)
        assertEquals(lines, parts.flatMap { it.lines.drop(it.repeated) })
        assertEquals(0, parts[0].repeated)
        assertTrue(parts.drop(1).all { it.repeated == 3 })
        assertTrue(parts.all { part -> part.lines.sumOf { Splitter.estimate(it) } <= 1_500 })
    }

    @Test fun `a line longer than a part still moves on`() {
        val lines = (1..5).map { Line(it, "wort ".repeat(2_000)) }
        val parts = Splitter().split(lines)
        assertEquals(lines, parts.flatMap { it.lines.drop(it.repeated) })
    }
}
