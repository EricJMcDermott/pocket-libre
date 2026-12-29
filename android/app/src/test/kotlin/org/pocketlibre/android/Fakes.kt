package org.pocketlibre.android

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.android.asr.AudioDecoder
import org.pocketlibre.android.asr.SpeechEngine
import org.pocketlibre.android.asr.VoiceSeparator
import org.pocketlibre.android.data.AudioFacts
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.Db
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.Importer
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.Vault
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.Span
import org.pocketlibre.core.transcript.SpeakerTurn
import java.io.File

/** Seals by turning the text around, which is enough to notice when something was stored in the open. */
class PlainVault : Vault {
    override fun seal(plain: String) = "sealed:" + plain.reversed()
    override fun open(sealed: String) = sealed.takeIf { it.startsWith("sealed:") }?.removePrefix("sealed:")?.reversed()
}

/** The app's data layer on a temporary database. */
class Bench(settings: String = "settings") {
    val context: Context = ApplicationProvider.getApplicationContext()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = Room.inMemoryDatabaseBuilder(context, Db::class.java).addCallback(Db.Companion.FirstTags).build()
    val files = AudioStore(context)
    val library = Library(db, files)
    val vault = PlainVault()
    val prefs = Prefs(object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(settings, mode)
    }, vault)
    val importer = importer()
    val dao get() = library.dao

    /** Files are taken for 32 kbit/s audio; one that starts with "bad" can't be read. */
    fun importer() = Importer(library, files, { f ->
        if (f.readBytes().take(3) == "bad".toByteArray().toList()) throw ImportException("This isn't audio.")
        AudioFacts(f.length() / 4, "audio/mpeg")
    })

    suspend fun recording(id: String = Library.newId(), durationMs: Long = 60_000, title: String = "Talk"): Recording {
        val r = Recording(id, title, false, 1_700_000_000_000, 1, durationMs, "$id.mp3", 10, "sha$id", "audio/mpeg", Recording.FROM_FILE, "talk.mp3")
        files.audioFile(r).writeText("0123456789")
        library.add(r)
        return r
    }

    /** Work that still runs when the database goes fails with an error that JUnit puts down to some later test. */
    fun close() {
        runBlocking { withTimeoutOrNull(10_000) { scope.coroutineContext.job.cancelAndJoin() } ?: println("Bench: work goes on after the test") }
        db.close()
    }
}

suspend fun eventually(what: String, timeoutMs: Long = 10_000, check: suspend () -> Boolean) {
    try {
        withTimeout(timeoutMs) { while (!check()) delay(10) }
    } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Never happened: $what")
    }
}

/** Silence of the right length instead of real decoding. */
class SilentDecoder(private val durationMs: Long, private val fail: Boolean = false) : AudioDecoder {
    var runs = 0
    override suspend fun decode(source: File, pcm: File?, onProgress: suspend (Float) -> Unit): ByteArray {
        runs++
        if (fail) throw java.io.IOException("broken")
        pcm?.writeBytes(ByteArray((durationMs * PcmFile.SAMPLE_RATE / 1000 * 2).toInt()))
        return ByteArray(100) { 50 }
    }
}

/** Hears one sentence per call. [gate] holds it up before the given call; a [stubborn] one doesn't let itself be stopped there. */
class ScriptedEngine(private val spans: List<Span>, private val gateAt: Int = -1, private val gate: CompletableDeferred<Unit>? = null, private val stubborn: Boolean = false) : SpeechEngine {
    var calls = 0
    @Volatile var closed = false
    @Volatile private var inside = false
    /** The model was freed under a call that still used it, or used after that. Fatal on a phone. */
    @Volatile var misused = false
    @Volatile private var cancelled = false
    val waiting = CompletableDeferred<Unit>()
    override fun speech(pcm: FloatArray) = spans
    override fun languages(pcm: FloatArray) = mapOf("de" to 0.9f, "en" to 0.1f)
    override fun transcribe(pcm: FloatArray, language: String): ByteArray? {
        if (closed) misused = true
        inside = true
        try {
            val n = calls++
            if (n == gateAt) {
                waiting.complete(Unit)
                while (!gate!!.isCompleted && (stubborn || !cancelled)) Thread.sleep(5)
            }
            return if (cancelled) null else heard(pcm, language, n)
        } finally {
            inside = false
        }
    }

    private fun heard(pcm: FloatArray, language: String, n: Int): ByteArray {
        return native(language, Segment(200, pcm.size / 16L - 200, "$language sentence $n"))
    }
    override fun cancel() { cancelled = true }
    override fun ready() { cancelled = false }
    override fun close() { if (inside) misused = true; closed = true }
}

/** What the native bridge would return for [segments], with evenly spread word times. */
fun native(language: String, vararg segments: Segment): ByteArray = buildString {
    append("L\t$language\n")
    for (s in segments) {
        append("S\t${s.startMs}\t${s.endMs}\t0.01\t0.9\n")
        val words = s.text.split(' ')
        val step = (s.endMs - s.startMs) / words.size
        words.forEachIndexed { i, w -> append("W\t${s.startMs + i * step}\t${s.startMs + (i + 1) * step}\t0.9\t $w\n") }
    }
}.toByteArray()

class FixedVoices(private val turns: List<SpeakerTurn>) : VoiceSeparator {
    override suspend fun turns(pcm: PcmFile, onProgress: suspend (Float) -> Unit) = turns
}
