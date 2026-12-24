package org.pocketlibre.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.pocketlibre.core.audio.Mp3Inspector
import org.pocketlibre.core.transcript.*
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class TranscriptTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun words(start: Long, text: String, step: Long = 400) =
        text.split(" ").mapIndexed { i, w -> Word(start + i * step, start + i * step + step - 50, " $w") }
    private fun segment(start: Long, text: String): Segment = words(start, text).let { Segment(start, it.last().endMs, text, it) }

    @Test fun `windows cover all speech and fit whisper`() {
        val r = Random(5)
        repeat(300) {
            var t = 0L
            val speech = List(r.nextInt(1, 30)) { val s = t + r.nextLong(100, 20_000); val e = s + r.nextLong(200, 90_000); t = e; Span(s, e) }
            val w = WindowPlanner.plan(speech, t)
            assertTrue(w.all { it.endMs - it.startMs <= WindowPlanner.MAX_WINDOW_MS && it.endMs > it.startMs })
            for (s in speech) {
                var at = s.startMs
                for (x in w) if (x.startMs <= at && x.endMs > at) at = x.endMs
                assertTrue("speech until ${s.endMs} covered to $at", at >= s.endMs)
            }
            w.zipWithNext().forEach { (a, b) -> assertEquals((a.endMs - b.startMs).coerceAtLeast(0), b.overlapMs) }
        }
        assertEquals(emptyList<Window>(), WindowPlanner.plan(emptyList(), 60_000))
    }

    @Test fun `the seam keeps every word once`() {
        val left = listOf(segment(20_000, "we should talk about the new budget for the spring campaign"))
        val right = listOf(segment(22_050, "the new budget for the spring campaign and then decide on a date"))
        val (a, b) = BoundaryMerger.merge(left, right, 22_000, 25_000)
        assertEquals("we should talk about the new budget for the spring campaign and then decide on a date", (a + b).joinToString(" ") { it.text })
    }

    @Test fun `a seam without shared words is cut in the middle`() {
        val (a, b) = BoundaryMerger.merge(listOf(segment(0, "aa bb cc dd ee ff")), listOf(segment(1200, "gg hh ii jj kk")), 1200, 2400)
        val all = (a + b).flatMap { it.words }
        assertEquals(all.sortedBy { it.startMs }, all)
        assertEquals(all.map { it.text }.distinct(), all.map { it.text })
    }

    @Test fun `times stay in order when two windows disagree about them`() {
        fun s(vararg w: Triple<Long, Long, String>) = Segment(w.first().first, w.last().second, w.joinToString("") { it.third }.trim(), w.map { Word(it.first, it.second, it.third) })
        val before = listOf(s(Triple(20_000, 25_600, " We should ask again.")), s(Triple(26_900, 27_300, " Right"), Triple(27_300, 27_900, " after"), Triple(27_900, 28_000, " lunch.")))
        val after = listOf(s(Triple(25_900, 26_100, " Right"), Triple(26_100, 26_500, " after"), Triple(26_500, 26_800, " lunch.")), s(Triple(26_850, 27_500, " What"), Triple(27_500, 29_000, " now?")))
        val (a, b) = BoundaryMerger.merge(before, after, 25_000, 28_000)
        val all = a + b
        assertEquals("We should ask again. Right after lunch. What now?", all.joinToString(" ") { it.text })
        assertTrue(all.zipWithNext().all { (x, y) -> x.startMs <= y.startMs })
        assertTrue(all.all { g -> g.startMs <= g.endMs && g.words.all { it.startMs in g.startMs..g.endMs } && g.words.zipWithNext().all { (x, y) -> x.startMs <= y.startMs } })
    }

    @Test fun `a phrase said again a moment later is not taken for the seam`() {
        fun s(at: Long, text: String) = Segment(at, at + 1200, text, text.split(' ').mapIndexed { i, w -> Word(at + i * 400, at + i * 400 + 400, " $w") })
        val (a, b) = BoundaryMerger.merge(listOf(s(24_700, "right after lunch"), s(26_200, "we said so")), listOf(s(26_200, "we said"), s(28_000, "right after lunch")), 25_000, 28_000)
        assertEquals("right after lunch we said right after lunch", (a + b).joinToString(" ") { it.text }.replace(" so", ""))
    }

    private fun said(at: Long, text: String, wordMs: Long = 300) = Segment(at, at + text.split(' ').size * wordMs, text, text.split(' ').mapIndexed { i, w -> Word(at + i * wordMs, at + (i + 1) * wordMs, " $w") })
    private fun joined(left: List<Segment>, right: List<Segment>) = BoundaryMerger.merge(left, right, 22_000, 25_000).let { (a, b) -> (a + b).joinToString(" ") { it.text } }

    @Test fun `a sentence said twice within the overlap stays there twice`() {
        // Said at 21.9 and again 1.5 seconds later. However much of it the two windows caught, both stay.
        val first = said(21_900, "that is not true")
        val again = said(23_400, "that is not true")
        val next = said(25_300, "let me explain")
        val whole = "that is not true that is not true let me explain"
        assertEquals("both windows heard both", whole, joined(listOf(first, again), listOf(first, again, next)))
        assertEquals("the second window starts with the second one", whole, joined(listOf(first, again), listOf(again, next)))
        assertEquals("the first window ends with the first one", whole, joined(listOf(first), listOf(first, again, next)))
        assertEquals("each heard its own", whole, joined(listOf(first), listOf(again, next)))
        assertEquals("a little apart", whole, joined(listOf(first, again), listOf(said(24_000, "that is not true"), next)))
    }

    @Test fun `a word torn by the cut doesn't hide the seam`() {
        assertEquals("we meet on Monday at nine in the office", joined(listOf(said(22_500, "we meet on Monday at ni")), listOf(said(22_300, "me we meet on Monday at nine in the office"))))
    }

    @Test fun `words shared somewhere in the middle are no seam`() {
        val all = joined(listOf(said(22_100, "it is red and small and old")), listOf(said(22_100, "but it is blue now and then")))
        assertEquals("cut in the middle", "it is red and small and then", all)
    }

    @Test fun `made-up text goes, real thanks stay`() {
        fun s(t: String, no: Float = 0f, c: Float = 0.9f) = Segment(0, 1000, t, noSpeech = no, confidence = c)
        val kept = HallucinationFilter.clean(listOf(
            s("[Music]"), s("..."), s("Untertitel der Amara.org-Community"), s("Vielen Dank fürs Zuschauen!", 0.6f), s("Thank you."),
            s("Sì, sì."), s("ja genau"), s("ja genau"), s("ja genau"), s("ja genau"),
        )).map { it.text }
        assertEquals(listOf("Thank you.", "Sì, sì.", "ja genau", "ja genau"), kept)
    }

    @Test fun `native records parse with offsets`() {
        val r = NativeTranscript.parse("L\tde\nS\t100\t900\t0.1\t0.8\nW\t100\t500\t0.9\t Grüß\nW\t500\t1200\t0.9\t Gott\n".toByteArray(), 10_000, 60_000)
        assertEquals("de", r.language)
        assertEquals("Grüß Gott", r.segments.single().text)
        assertEquals(10_100, r.segments.single().startMs)
        assertEquals(10_900, r.segments.single().words.last().endMs)
    }

    @Test fun `languages in use win close calls only`() {
        val mine = listOf("de", "it", "en")
        assertEquals("de", LanguageChooser.choose(mapOf("nl" to 0.5f, "de" to 0.4f), mine))
        assertEquals("fr", LanguageChooser.choose(mapOf("fr" to 0.9f, "it" to 0.04f), mine))
        assertNull(LanguageChooser.choose(emptyMap(), mine))
    }

    @Test fun `a turn change splits a segment at the word`() {
        val s = segment(0, "have you sent it yes this morning")
        val out = SpeakerAssigner.assign(listOf(s), listOf(SpeakerTurn(0, 1580, 0), SpeakerTurn(1590, 3000, 1)))
        assertEquals(listOf("have you sent it" to 0, "yes this morning" to 1), out.map { it.segment.text to it.speaker })
        assertEquals(s.text, out.joinToString(" ") { it.segment.text })
    }

    @Test fun `one stray word does not change the speaker, no voice stays unknown`() {
        val s = segment(0, "one two three four five")
        assertEquals(1, SpeakerAssigner.assign(listOf(s), listOf(SpeakerTurn(0, 3000, 0), SpeakerTurn(810, 1140, 1))).size)
        assertNull(SpeakerAssigner.assign(listOf(s), listOf(SpeakerTurn(60_000, 61_000, 0))).single().speaker)
        assertTrue(SpeakerAssigner.assign(listOf(s), listOf(SpeakerTurn(0, 3000, 0), SpeakerTurn(0, 2900, 1))).single().overlap)
    }

    @Test fun `voices are linked across stretches, and within one only when they are the same`() {
        val r = Random(3)
        fun v(base: FloatArray) = FloatArray(16) { base[it] + r.nextFloat() * 0.1f }
        val p = FloatArray(16) { if (it < 8) 1f else 0f }; val q = FloatArray(16) { if (it < 8) 0f else 1f }
        val m = VoiceLinker.link(listOf(
            VoiceLinker.Voice(0, 0, v(p), 9000), VoiceLinker.Voice(0, 1, v(q), 9000),
            VoiceLinker.Voice(1, 0, v(q), 9000), VoiceLinker.Voice(1, 1, v(p), 9000), VoiceLinker.Voice(1, 2, v(FloatArray(16) { i -> if (i in 4..11) 1f else 0f }), 900),
            VoiceLinker.Voice(1, 3, v(p), 900)))
        assertEquals(m[0 to 0], m[1 to 1]); assertEquals(m[0 to 1], m[1 to 0])
        assertNotEquals(m[1 to 1], m[1 to 2]); assertNotEquals(m[1 to 0], m[1 to 2])
        assertEquals("one voice that was split is whole again", m[1 to 1], m[1 to 3])
        assertEquals(listOf(0, 1), renumberBySpeakingOrder(listOf(SpeakerTurn(5, 6, 0), SpeakerTurn(0, 1, 7))).map { it.speaker })
    }

    @Test fun `resampling keeps length and pitch whatever the chunks`() {
        for (rate in listOf(8000, 16000, 22050, 44100, 48000)) for (channels in 1..2) {
            val frames = rate * 2
            val data = ShortArray(frames * channels) { (sin(2 * PI * 440 * (it / channels) / rate) * 12000).toInt().toShort() }
            val out = ArrayList<Short>()
            val m = MonoResampler(rate, channels) { s, n -> for (i in 0 until n) out += s[i] }
            val r = Random(rate); var at = 0
            while (at < frames) { val n = minOf(r.nextInt(1, 3000), frames - at); m.accept(ShortBuffer.wrap(data, at * channels, n * channels)); at += n }
            m.finish()
            assertTrue("$rate/$channels gave ${out.size}", abs(out.size - 32000) <= 2)
            val crossings = (1 until out.size).count { (out[it - 1] < 0) != (out[it] < 0) }
            assertTrue("$rate/$channels: $crossings crossings", abs(crossings - 1760) <= 4)
            assertTrue(out.max() in 11000..12100)
        }
    }

    @Test fun `pcm file reads the asked stretch and peaks fit the bars`() {
        val f = tmp.newFile(); f.writeBytes(ByteArray(64_000) { if (it % 2 == 1) 0x40 else 0 })
        PcmFile(f).use { assertEquals(2000, it.durationMs); assertEquals(8000, it.read(1500, 9999).size); assertEquals(0.5f, it.read(0, 10)[0], 0.001f) }
        val m = PeakMeter(); m.accept(ShortArray(16_001) { 8000 }, 16_001)
        val p = m.finish(); assertEquals(21, p.size); assertEquals(40, PeakMeter.bars(p, 40).size)
        assertTrue(PeakMeter.bars(ByteArray(0), 5).all { it == 0f })
    }

    private fun mp3(frames: Int) = ByteArray(frames * 144).also { d ->
        Random(1).nextBytes(d)
        for (i in d.indices) if (d[i] == 0xFF.toByte()) d[i] = 0
        for (f in 0 until frames) byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x48, 0xC4.toByte()).copyInto(d, f * 144)
    }

    @Test fun `mp3 walk finds damage`() {
        val f = tmp.newFile()
        f.writeBytes(mp3(100)); Mp3Inspector.inspect(f).let { assertEquals(100, it.frames); assertEquals(0, it.breaks); assertEquals(3600, it.durationMs); assertEquals(1, it.channels) }
        f.writeBytes(mp3(100).copyOf(100 * 144 - 50)); Mp3Inspector.inspect(f).let { assertEquals(99, it.frames); assertEquals(94, it.trailing) }
        f.writeBytes(mp3(50) + ByteArray(31) + mp3(50)); assertEquals(1, Mp3Inspector.inspect(f).breaks)
        f.writeBytes(ByteArray(5000)); assertFalse(Mp3Inspector.inspect(f).playable)
        f.writeBytes(ByteArray(0)); assertFalse(Mp3Inspector.inspect(f).playable)
    }
}
