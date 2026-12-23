package org.pocketlibre.android

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.asr.ModelSource
import org.pocketlibre.android.asr.WhisperEngine
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Closing the native engine while other threads are inside it. Freeing a model
 * in use ends the process here just as it did on a phone, so getting to the end
 * is most of the proof; docs/TESTING.md has the same run under AddressSanitizer,
 * which also notices a use that happens to go well.
 *
 * whisper.cpp's own test model is tiny and hears nothing, but computes all the same.
 */
@RunWith(RobolectricTestRunner::class)
class NativeCloseTest {
    @Before fun only() = assumeTrue(System.getProperty("native.tests") != null)

    private val models = File(System.getProperty("models.dir")!!)
    private val tiny = File(models, "../../whisper.cpp-1.9.6/models/for-tests-ggml-tiny.bin")
    private fun open() = WhisperEngine.open(null, System.getProperty("native.host.dir")!!, ModelSource.OnDisk(tiny), threads = 2, root = models)
    private val sound = FloatArray(16_000 * 20) { (Random.nextFloat() - 0.5f) * 0.2f }

    @Test fun `closing waits for a transcription that is running`() {
        val started = AtomicInteger()
        val failure = AtomicReference<Throwable>()
        repeat(40) { round ->
            val engine = open()
            val go = CountDownLatch(2)
            fun user(work: () -> Unit) = thread {
                go.countDown(); go.await()
                try {
                    while (true) { started.incrementAndGet(); work() }
                } catch (_: IOException) {
                    // Closed: the detectors say so.
                } catch (_: InterruptedException) {
                } catch (e: Throwable) { failure.set(e) }
            }
            // The app uses the recogniser from one thread at a time, and so does this.
            val hearing = user { if (engine.transcribe(sound, "de") == null) throw InterruptedException() else engine.languages(sound) }
            val looking = user { engine.speech(sound) }
            Thread.sleep((round % 8) * 15L)
            if (round % 4 == 0) engine.cancel()
            engine.close()
            listOf(hearing, looking).forEach { it.join(20_000); assertFalse("still inside", it.isAlive) }
        }
        assertNull(failure.get())
        assertTrue(started.get() >= 80)
    }

    @Test fun `closing ends a long call soon`() {
        val engine = open()
        val call = thread { engine.transcribe(FloatArray(16_000 * 600) { sound[it % sound.size] }, "de") }
        Thread.sleep(300)
        val since = System.nanoTime()
        engine.close()
        val seconds = (System.nanoTime() - since) / 1e9
        call.join(5_000)
        assertFalse(call.isAlive)
        assertTrue("$seconds s", seconds < 10)
    }

    @Test fun `a closed engine answers, and closing twice does nothing`() {
        val engine = open()
        engine.close()
        engine.close()
        engine.cancel()
        engine.ready()
        assertNull(engine.transcribe(sound, "de"))
        assertThrows(IOException::class.java) { engine.speech(sound) }
        assertThrows(IOException::class.java) { engine.languages(sound) }
    }

    @Test fun `a model goes on working after a call was stopped half-way`() {
        val engine = open()
        repeat(20) { round ->
            val call = thread { engine.transcribe(sound, "de") }
            Thread.sleep(round * 5L)
            engine.cancel()
            call.join(10_000)
            assertFalse(call.isAlive)
            engine.ready()
        }
        assertNotNull(engine.transcribe(sound, "de"))
        engine.close()
    }

    @Test fun `a cancel that comes too early still counts, until the next piece of work`() {
        val engine = open()
        engine.cancel()
        assertNull(engine.transcribe(sound, "de"))
        assertNull(engine.transcribe(sound, "de"))
        engine.ready()
        assertNotNull(engine.transcribe(sound, "de"))
        engine.close()
    }
}
