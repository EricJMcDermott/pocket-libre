package org.pocketlibre.android.ui

import org.pocketlibre.android.ui.ask.AskState
import org.pocketlibre.android.ui.ask.Bubble
import org.pocketlibre.android.ui.ask.Cite
import org.pocketlibre.android.ui.detail.DetailState
import org.pocketlibre.android.ui.detail.Line
import org.pocketlibre.android.ui.detail.Mark
import org.pocketlibre.android.ui.detail.Paragraph
import org.pocketlibre.android.ui.detail.SummaryEntry
import org.pocketlibre.android.ui.detail.SummaryView
import org.pocketlibre.android.ui.detail.Voice
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.library.Activity
import org.pocketlibre.android.ui.library.LibraryState
import org.pocketlibre.android.ui.library.LineKind
import org.pocketlibre.android.ui.library.RecordingRow
import org.pocketlibre.android.ui.search.Hit
import org.pocketlibre.android.ui.search.Result
import org.pocketlibre.android.ui.search.SearchState
import org.pocketlibre.android.ui.tasks.TaskItem
import kotlin.math.abs
import kotlin.math.sin

/** Invented conversations, for pictures in tests only. */
object Samples {
    val tags = listOf(Tag("personal", "Personal"), Tag("work", "Work"), Tag("house", "House"), Tag("book", "Book"))
    private fun on(vararg ids: String) = tags.map { it.copy(on = it.id in ids) }
    val library = LibraryState(
        groups = listOf(
            "Today" to listOf(
                RecordingRow("1", "Kitchen plans with Marta", "14:32 · 32 min · Personal · House", "The oak for the worktop arrives on the ninth, so the fitting moves to the week after."),
                RecordingRow("2", "Tuesday 11:05", "11:05 · 8 min", "Transcribing", LineKind.WORKING, 0.42f),
            ),
            "Yesterday" to listOf(
                RecordingRow("3", "Gespräch mit der Gärtnerei", "16:10 · 1 h 04 min", "Die Hecke braucht vor allem im ersten Sommer viel Wasser.", playing = true),
                RecordingRow("4", "Doctor, follow-up", "09:20 · 14 min · Personal", "Take the tablets with food, and come back in six weeks.", local = true),
            ),
            "12 December" to listOf(
                RecordingRow("5", "Chiamata con il falegname", "18:45 · 21 min · House", "Il tavolo è pronto, manca soltanto la vernice."),
                RecordingRow("6", "Saturday 10:12", "10:12 · 48 sec", "No speech in this one", LineKind.QUIET),
                RecordingRow("7", "Book club", "20:00 · 1 h 32 min", "There isn't enough free space on this phone.", LineKind.PROBLEM),
            ),
        ),
        paired = true, tags = tags,
    )
    val filtered = library.copy(
        groups = library.groups.map { (day, rows) -> day to rows.filter { "House" in it.meta }.map { it.copy(meta = it.meta.replace(" · House", "")) } }.filter { it.second.isNotEmpty() },
        tags = on("house"),
    )
    private val spoken = mapOf("1" to "English", "3" to "German", "4" to "English", "5" to "Italian", "7" to "English")
    /** Conversations in three languages, each with its name on it. */
    val mixed = library.copy(
        groups = library.groups.map { (day, rows) -> day to rows.map { r -> spoken[r.id]?.let { l -> r.copy(meta = r.meta.split(" · ").let { (it.take(2) + l + it.drop(2)).joinToString(" · ") }) } ?: r } },
        languages = listOf(Tag("de", "German"), Tag("it", "Italian"), Tag("en", "English")),
    )
    val german = library.copy(
        groups = library.groups.map { (day, rows) -> day to rows.filter { it.id == "3" } }.filter { it.second.isNotEmpty() }, languages = mixed.languages.map { it.copy(on = it.id == "de") },
    )
    val fetching = library.copy(activity = Activity("Fetching recording 2 of 3", 0.61f))

    private fun p(key: String, voice: Int, name: String, at: Long, vararg lines: String, opens: Boolean = true): Paragraph {
        var t = at
        return Paragraph(key, "v$voice", name, voice, opens, false, lines.mapIndexed { i, s -> Line("$key$i", t, t + 5_000, s, "v$voice").also { t += 5_200 } })
    }

    val voices = listOf(Voice("v0", "Marta", true, 0), Voice("v1", "Speaker 2", false, 1))
    val paragraphs = listOf(
        p("a", 0, "Marta", 2_000, "So the oak for the worktop arrives on the ninth.", "That means we can't fit it before the week after, and I'd rather not rush it."),
        p("b", 1, "Speaker 2", 21_000, "That's fine with us.", "We are away until the fourteenth anyway.", "Could you tell me by Friday what the taps will cost?"),
        p("c", 0, "Marta", 48_000, "Yes, I'll send you the price by Friday.", "And have a think about the handles, brass or steel. Brass gets darker with time, which I like, but not everybody does."),
        p("d", 1, "Speaker 2", 83_000, "Brass, I think. It goes with the lamp.", "Let me ask Paul first, though."),
        p("e", 0, "Marta", 104_000, "Take your time. We only have to order them at the end of the month."),
    )
    val tasks = listOf(
        TaskItem("t1", "Ask Paul about the brass handles", false, "Listen at 1:28", "1", 88_000),
        TaskItem("t2", "Measure the window side again", true, null, "1", null),
    )
    val detail = DetailState(
        id = "1", title = "Kitchen plans with Marta", meta = "22 December 2026, 14:32 · 32 min", durationMs = 1_931_000, positionMs = 52_000,
        note = "Fitting in the week of the 14th.\nBring the sample of the floor tile next time.",
        paragraphs = paragraphs, voices = voices, marks = listOf(Mark("m1", 48_000, "Price for the taps"), Mark("m2", 932_000, "")), tasks = tasks,
        complete = true, spoken = "English", startOnNotes = true, tags = on("personal", "house"),
    )
    /** Someone thinking aloud on a walk. */
    val solo = DetailState(
        id = "1", title = "Walk by the canal", meta = "21 December 2026, 08:12 · 4 min", durationMs = 246_000, positionMs = 52_000,
        paragraphs = listOf(
            p("a", 0, "Speaker 1", 0, "The second chapter starts too late.", "What people want to know is why she came back, and that's on page forty now."),
            p("b", 0, "Speaker 1", 22_000, "So move the letter to the front, and let the house be quiet for a while. No weather, no furniture.", opens = false),
            p("c", 0, "Speaker 1", 48_000, "The brother only needs one scene.", "He's in the kitchen, he makes coffee, and he doesn't ask. That says more than the whole argument did.", opens = false),
            p("d", 0, "Speaker 1", 81_000, "And call the archive on Monday about the photographs.", opens = false),
        ),
        voices = listOf(Voice("v0", "Speaker 1", false, 0)), complete = true, spoken = "English", tags = on("book"),
    )
    /** Paragraphs as long as they get, with the word looked for at the end of one far down. */
    val long = solo.copy(paragraphs = List(30) { i ->
        p("l$i", 0, "Speaker 1", i * 60_000L, *Array(11) { "This is sentence ${it + 1} of paragraph ${i + 1}, about the book." }, if (i == 20) "And here is the canal." else "So it goes on.", opens = i == 0)
    })
    val summarized = detail.copy(
        summary = SummaryView(
            "Marta and the customer planned the last steps for the kitchen. The worktop goes in once everyone is back, and only the handles are left to choose.",
            listOf(
                SummaryEntry("The oak arrives on the ninth; the worktop is fitted after the fourteenth.", 2_000, "a0"),
                SummaryEntry("The handles are ordered at the end of the month.", 104_000, "e0"),
                SummaryEntry("Brass or steel for the handles?", 83_000, "d0", open = true),
            ),
            listOf(SummaryEntry("Send the price of the taps by Friday", 48_000, "c0"), SummaryEntry("Bring a sample of the floor tile", 1_204_000, "f0")), false,
        ),
    )
    val peaks = ByteArray(1500) { i -> ((abs(sin(i * 0.031)) * 0.55 + abs(sin(i * 0.37)) * 0.45) * (if ((i / 90) % 4 == 3) 0.12 else 1.0) * 220).toInt().toByte() }

    val asked = AskState(
        about = "About “Kitchen plans with Marta”",
        bubbles = listOf(
            Bubble("1", true, "What did we agree about the deadline?"),
            Bubble("2", false, "The worktop is fitted in the week after the oak arrives on the ninth [s1, s2]. Marta sends the price of the taps by Friday [s6].\n\nNothing was fixed for the handles; they only have to be ordered at the end of the month [s10].",
                mapOf("s1" to Cite("1", 2_000, null), "s2" to Cite("1", 7_200, null), "s6" to Cite("1", 48_000, null), "s10" to Cite("1", 104_000, null))),
        ),
    )
    val found = SearchState(
        "bras",
        listOf(
            Result("1", "Kitchen plans with Marta", "Today, 14:32", listOf(Hit(null, "Task", "Ask Paul about the \u0001brass\u0002 handles"), Hit(53_200, null, "And have a think about the handles, \u0001brass\u0002 or steel. \u0001Brass\u0002 gets darker with time"), Hit(83_000, null, "\u0001Brass\u0002, I think. It goes with the lamp."))),
            Result("9", "Flea market", "3 December, 10:40", listOf(Hit(612_000, null, "two \u0001brass\u0002 candle holders for fifteen"))),
        ),
    )

    private fun onPocket(name: String, s: Int, title: String, meta: String, here: Boolean = true) = org.pocketlibre.android.ui.recorder.OnPocket(org.pocketlibre.core.protocol.RemoteRecording(name.take(8), name, s), title, meta, here)
    val onPocket = org.pocketlibre.android.ui.recorder.OnPocketView(
        listOf(
            onPocket("20261222133200", 1931, "Kitchen plans with Marta", "22 December 2026, 14:32 · 32 min"),
            onPocket("20261221071200", 246, "Walk by the canal", "21 December 2026, 08:12 · 4 min"),
            onPocket("20261218160500", 3900, "Gespräch mit der Gärtnerei", "18 December 2026, 17:05 · 1 h 05 min"),
            onPocket("20261217090000", 65, "17 December 2026, 10:00", "1 min", here = false),
        ), waiting = 2,
    )
}
