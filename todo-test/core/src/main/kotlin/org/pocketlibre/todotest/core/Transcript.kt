package org.pocketlibre.todotest.core

import kotlinx.serialization.Serializable

enum class Language(val code: String) {
    GERMAN("de"), ITALIAN("it"), ENGLISH("en");

    companion object {
        fun of(code: String): Language? = entries.find { it.code == code.lowercase().take(2) }
    }
}

/** One spoken line. [number] counts from 1 over the whole transcript and is what the model answers with. */
@Serializable
data class Line(val number: Int, val text: String, val speaker: String? = null, val seconds: Int? = null)

/**
 * Turns pasted, shared or opened text into numbered lines. Knows Pochette's three text exports (plain, Markdown,
 * subtitles) and takes anything else as plain text.
 */
object TranscriptReader {
    private const val CLOCK = """(?:(\d{1,2}):)?(\d{1,3}):(\d{2})"""
    private val stamped = Regex("""^\[$CLOCK]\s*(.*)$""")
    private val markdownTurn = Regex("""^\*\*(.+?)\*\*\s*·\s*$CLOCK\s*$""")
    private val markdownTime = Regex("""^(?:\*\*)?$CLOCK(?:\*\*)?\s*$""")
    private val cueTime = Regex("""^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.]\d{3}\s*-->.*$""")
    private val named = Regex("""^([\p{Lu}][\p{L}\p{N}.'’\- ]{0,30}?):\s+(\S.*)$""")
    private val sentenceEnd = Regex("""(?<=[.!?…])\s+(?=[\p{Lu}¿¡"„«“(\d])""")

    private const val LONGEST_LINE = 320
    private const val WANTED_LINE = 160

    fun read(raw: String): List<Line> {
        val rows = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trim() }
        val spoken = when {
            rows.any { cueTime.matches(it) } -> subtitles(rows)
            rows.any { stamped.matches(it) } -> stampedText(rows)
            rows.any { it == "## Transcript" } -> markdown(rows)
            else -> plain(rows)
        }
        return spoken.flatMap(::shorten).filter { it.text.isNotBlank() }
            .mapIndexed { index, line -> line.copy(number = index + 1) }
    }

    private fun seconds(hours: String, minutes: String, seconds: String) =
        (hours.toIntOrNull() ?: 0) * 3600 + minutes.toInt() * 60 + seconds.toInt()

    /** Title and date come before the first time stamp; a name stands on its own row above what that person said. */
    private fun stampedText(rows: List<String>): List<Line> {
        val out = mutableListOf<Line>()
        var speaker: String? = null
        var begun = false
        for ((index, row) in rows.withIndex()) {
            val match = stamped.matchEntire(row)
            when {
                match != null -> {
                    begun = true
                    val (h, m, s, text) = match.destructured
                    val inline = named.matchEntire(text)
                    out += Line(0, inline?.groupValues?.get(2) ?: text, inline?.groupValues?.get(1) ?: speaker, seconds(h, m, s))
                }
                row.isEmpty() -> Unit
                rows.getOrNull(index + 1)?.let(stamped::matches) == true && row.length <= 60 && (begun || rows.getOrNull(index - 1).isNullOrEmpty()) ->
                    speaker = row.removeSuffix(":")
                begun -> out[out.lastIndex] = out.last().let { it.copy(text = "${it.text} $row") }
            }
        }
        return out
    }

    /** Only the transcript section: the notes and tasks above it are not something anybody said. */
    private fun markdown(rows: List<String>): List<Line> {
        val out = mutableListOf<Line>()
        var speaker: String? = null
        var time: Int? = null
        for (row in rows.drop(rows.indexOf("## Transcript") + 1)) {
            if (row.startsWith("## ")) break
            val turn = markdownTurn.matchEntire(row)
            val bare = markdownTime.matchEntire(row)
            when {
                turn != null -> {
                    val (name, h, m, s) = turn.destructured
                    speaker = name
                    time = seconds(h, m, s)
                }
                bare != null -> {
                    val (h, m, s) = bare.destructured
                    speaker = null
                    time = seconds(h, m, s)
                }
                row.isNotEmpty() -> {
                    out += Line(0, row, speaker, time)
                    time = null
                }
            }
        }
        return out
    }

    private fun subtitles(rows: List<String>): List<Line> {
        val out = mutableListOf<Line>()
        var time: Int? = null
        var text = mutableListOf<String>()
        fun close() {
            if (time != null && text.isNotEmpty()) {
                val joined = text.joinToString(" ")
                val match = named.matchEntire(joined)
                out += Line(0, match?.groupValues?.get(2) ?: joined, match?.groupValues?.get(1), time)
            }
            time = null
            text = mutableListOf()
        }
        for (row in rows) {
            val cue = cueTime.matchEntire(row)
            when {
                cue != null -> {
                    close()
                    val (h, m, s) = cue.destructured
                    time = seconds(h, m, s)
                }
                row.isEmpty() -> close()
                time != null -> text += row
            }
        }
        close()
        return out
    }

    private fun plain(rows: List<String>): List<Line> {
        val names = rows.mapNotNull { named.matchEntire(it)?.groupValues?.get(1) }
        // "Remember: call Anna" is not a person called Remember. A name shows up more than once, or on most rows.
        val speakers = names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return rows.filter { it.isNotEmpty() }.map { row ->
            val match = named.matchEntire(row)
            if (match != null && match.groupValues[1] in speakers) Line(0, match.groupValues[2], match.groupValues[1])
            else Line(0, row)
        }
    }

    /** A pasted block of prose becomes lines of a sentence or two, so that a source line points at something. */
    private fun shorten(line: Line): List<Line> {
        if (line.text.length <= LONGEST_LINE) return listOf(line)
        val out = mutableListOf<String>()
        var current = StringBuilder()
        for (piece in line.text.split(sentenceEnd).flatMap(::hardWrap)) {
            if (current.isNotEmpty() && current.length + piece.length > WANTED_LINE) {
                out += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(piece)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out.mapIndexed { index, text -> line.copy(text = text, seconds = if (index == 0) line.seconds else null) }
    }

    private fun hardWrap(sentence: String): List<String> {
        if (sentence.length <= LONGEST_LINE) return listOf(sentence)
        val out = mutableListOf<String>()
        var current = StringBuilder()
        for (word in sentence.split(' ')) {
            if (current.isNotEmpty() && current.length + word.length + 1 > WANTED_LINE) {
                out += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }
}

/** A first guess from the commonest small words. It only presets a choice the person can change. */
object LanguageGuess {
    private val words = mapOf(
        Language.GERMAN to setOf("und", "der", "die", "das", "ich", "nicht", "ist", "wir", "ein", "eine", "zu", "es", "auf", "mit", "dass", "auch", "noch", "dann", "haben", "wird", "für", "den", "dem", "aber", "ja"),
        Language.ITALIAN to setOf("e", "il", "la", "che", "di", "non", "è", "un", "una", "per", "sono", "con", "ma", "anche", "poi", "allora", "questo", "abbiamo", "del", "della", "le", "gli", "ho", "ci", "si"),
        Language.ENGLISH to setOf("and", "the", "that", "is", "not", "we", "a", "to", "of", "it", "you", "with", "but", "also", "then", "this", "have", "for", "on", "will", "i", "was", "so", "just", "be"),
    )

    fun of(lines: List<Line>): Language? {
        val counts = words.mapValues { 0 }.toMutableMap()
        for (line in lines.take(400)) for (word in line.text.lowercase().split(Regex("""[^\p{L}]+"""))) {
            for ((language, known) in words) if (word in known) counts[language] = counts.getValue(language) + 1
        }
        val best = counts.maxBy { it.value }
        return best.key.takeIf { best.value > 0 && counts.values.count { it == best.value } == 1 }
    }
}
