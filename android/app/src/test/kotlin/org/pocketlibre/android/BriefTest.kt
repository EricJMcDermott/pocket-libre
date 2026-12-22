package org.pocketlibre.android

import org.junit.Assert.*
import org.junit.Test
import org.pocketlibre.android.data.SummaryRow
import org.pocketlibre.android.data.TaskRow
import org.pocketlibre.android.ui.detail.brief
import org.pocketlibre.android.ui.detail.sameWords

class BriefTest {
    private fun line(text: String, vararg segments: String) = """{"text":"$text","segmentIds":[${segments.joinToString { "\"$it\"" }}]}"""
    private fun task(text: String, segment: String?) = TaskRow(text, "r", segment, null, text, false, 0, 0)
    private val times = mapOf("a" to 1_000L, "b" to 2_000L, "c" to 3_000L)
    private val row = SUMMARY.copy(
        decisions = "[${line("The hedge is planted in March", "a")},${line("Anna sends the price list on Friday", "b")}]",
        questions = "[${line("Which kind of hedge?", "c")}]",
        actions = "[${line("Send the price list on Friday, Anna", "b")},${line("Call the nursery", "a")},${line("Call the nursery", "c")}]",
    )

    @Test fun `nothing is said twice`() {
        val s = brief(row, emptyList(), times, false)
        assertEquals("the one that is also an action is only that", listOf("The hedge is planted in March", "Which kind of hedge?"), s.points.map { it.text })
        assertEquals(listOf(false, true), s.points.map { it.open })
        assertEquals(listOf("Send the price list on Friday, Anna", "Call the nursery"), s.actions.map { it.text })
        assertEquals(2_000L, s.actions[0].timeMs)
    }

    @Test fun `what is a task already isn't suggested, even after it was reworded`() {
        assertEquals(listOf("Call the nursery"), brief(row, listOf(task("send the price list on friday Anna!", null)), times, false).actions.map { it.text })
        assertEquals(listOf("Call the nursery"), brief(row, listOf(task("Prices", "b")), times, false).actions.map { it.text })
        assertEquals("something else stays apart", 2, brief(row, listOf(task("Buy milk", null)), times, false).actions.size)
    }

    @Test fun `alike means nearly every word`() {
        assertTrue(sameWords("Preis für die Hecke schicken", "Den Preis für die Hecke schicken"))
        assertFalse(sameWords("Call Marta", "Call Paul"))
        assertFalse(sameWords("Order the oak for the worktop", "Order the taps for the bathroom"))
    }
}

private val SUMMARY = SummaryRow("s", "r", 1, "m", 0, "They talked about the garden.", "[]", "[]", "[]")
