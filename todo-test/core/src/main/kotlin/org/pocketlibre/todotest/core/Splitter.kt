package org.pocketlibre.todotest.core

/** What the model sees in one go. The first [repeated] lines were already in the part before. */
data class Part(val index: Int, val lines: List<Line>, val repeated: Int)

/**
 * Cuts a transcript at line borders into parts of about [tokens] tokens, each starting with the last lines of the one
 * before so that a to-do and its context are not torn apart.
 */
class Splitter(private val tokens: Int = 1_500, private val overlap: Int = 3) {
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
        /** Characters per token measured with these three models on German, Italian and English speech, rounded down. */
        private const val CHARACTERS_PER_TOKEN = 3.3

        fun estimate(line: Line): Int = (Prompt.render(line).length / CHARACTERS_PER_TOKEN).toInt() + 2
    }
}
