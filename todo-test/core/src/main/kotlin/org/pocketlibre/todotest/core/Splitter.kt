package org.pocketlibre.todotest.core

/** What the model sees in one go. The first [repeated] lines were already in the part before. */
data class Part(val index: Int, val lines: List<Line>, val repeated: Int)

/**
 * Cuts a transcript at line borders into parts of about [tokens] tokens, each starting with the last lines of the one
 * before so that a to-do and its context are not torn apart. The models would take parts twice as long, but then they
 * name only the first few to-dos.
 */
class Splitter(private val tokens: Int = 700, private val overlap: Int = 3) {
    fun split(lines: List<Line>): List<Part> {
        val parts = mutableListOf<Part>()
        var start = 0
        var repeated = 0
        while (start < lines.size) {
            var end = start
            var size = 0
            while (end < lines.size) {
                val next = estimate(lines[end])
                if (end > start + repeated && size + next > tokens) break
                size += next
                end++
            }
            parts += Part(parts.size, lines.subList(start, end), repeated)
            if (end == lines.size) break
            // Never so much overlap that a part would bring nothing new.
            repeated = minOf(overlap, end - start - repeated)
            start = end - repeated
        }
        return parts
    }

    companion object {
        /** Measured with these three models: 2.9 to 3.1 for spoken German and English, Italian a little more. */
        private const val CHARACTERS_PER_TOKEN = 3.0

        fun estimate(line: Line): Int = (Prompt.render(line).length / CHARACTERS_PER_TOKEN).toInt() + 2
    }
}
