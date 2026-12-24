package org.pocketlibre.todotest

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.models.Downloads
import org.pocketlibre.todotest.models.Held
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

class DownloadsTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val data = Random(1).nextBytes(3_000_000)
    private val ranges = mutableListOf<String?>()
    private var answer: (from: Int) -> MockResponse = ::rest

    private fun model(id: String = "m", sha: String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }) =
        ModelSpec(id, id, "", "", "", "", "a/b", "r", "$id.litertlm", data.size.toLong(), sha)

    private fun rest(from: Int) = MockResponse.Builder().code(if (from > 0) 206 else 200)
        .apply { if (from > 0) addHeader("Content-Range", "bytes $from-${data.size - 1}/${data.size}") }
        .body(Buffer().write(data, from, data.size - from)).build()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                synchronized(ranges) { ranges += range }
                return answer(range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0)
            }
        }
        server.start()
    }

    @After fun end() { scope.cancel(); server.close() }

    private val models get() = File(folder.root, "models")

    private fun downloads(vararg specs: ModelSpec, free: Long = 1L shl 40): Downloads {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }).build()
        return Downloads(specs.toList(), models, File(folder.root, "prepared"), client, scope, { free }, patience = 10)
    }

    private fun Downloads.wait(id: String = "m", until: (Held) -> Boolean): Held {
        val end = System.currentTimeMillis() + 10_000
        while (!until(held.value.getValue(id))) { check(System.currentTimeMillis() < end) { "still ${held.value}" }; Thread.sleep(5) }
        return held.value.getValue(id)
    }

    @Test fun `a file arrives whole and only then has its name`() {
        val downloads = downloads(model())
        downloads.start(model())
        assertTrue(downloads.held.value.getValue("m").busy)
        downloads.wait { it is Held.Ready }
        assertArrayEquals(data, downloads.file(model()).readBytes())
        assertFalse(File(models, "m.litertlm.part").exists())
    }

    @Test fun `a dropped connection goes on where it was`() {
        var first = true
        answer = { from -> if (first) { first = false; rest(from).newBuilder().onResponseBody(SocketEffect.ShutdownConnection).build() } else rest(from) }
        val downloads = downloads(model())
        downloads.start(model())
        downloads.wait { it is Held.Ready }
        assertArrayEquals(data, downloads.file(model()).readBytes())
        assertTrue("$ranges", ranges.size >= 2 && ranges.last()!!.removePrefix("bytes=").removeSuffix("-").toInt() > 0)
    }

    @Test fun `pause, restart of the app, continue`() {
        answer = { from -> if (from == 0) rest(0).newBuilder().throttleBody(200_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS).build() else rest(from) }
        val downloads = downloads(model())
        downloads.start(model())
        downloads.wait { it is Held.Loading && File(models, "m.litertlm.part").length() > 300_000 }
        downloads.pause(model())
        val paused = downloads.wait { it is Held.Paused } as Held.Paused
        assertTrue(paused.done in 300_000 until data.size && paused.why == null)
        val later = downloads(model())
        assertEquals(paused, later.held.value["m"])
        later.start(model())
        later.wait { it is Held.Ready }
        assertArrayEquals(data, later.file(model()).readBytes())
        assertEquals("bytes=${paused.done}-", ranges.last())
    }

    @Test fun `a server that ignores the range does not spoil the file`() {
        models.mkdirs()
        File(models, "m.litertlm.part").writeBytes(data.copyOf(1_000_000))
        answer = { rest(0) }
        val downloads = downloads(model())
        downloads.start(model())
        downloads.wait { it is Held.Ready }
        assertArrayEquals(data, downloads.file(model()).readBytes())
    }

    @Test fun `a wrong checksum never becomes a model`() {
        val wrong = model(sha = "00")
        val downloads = downloads(wrong)
        downloads.start(wrong)
        val state = downloads.wait { it is Held.Paused } as Held.Paused
        assertTrue(state.why!!.contains("damaged") && state.done == 0L)
        assertEquals(emptyList<String>(), models.list()!!.toList())
    }

    @Test fun `refusals and lost connections end with a reason, and too little space is said before anything loads`() {
        answer = { MockResponse(code = 403) }
        downloads(model()).run { start(model()); assertTrue((wait { it is Held.Paused } as Held.Paused).why!!.contains("403")) }
        ranges.clear()
        answer = { MockResponse(code = 503) }
        downloads(model()).run { start(model()); assertEquals("The connection was lost.", (wait { it is Held.Paused } as Held.Paused).why) }
        assertEquals(3, ranges.size)
        ranges.clear()
        downloads(model(), free = 1_000_000).run { start(model()); assertTrue((wait { it is Held.Paused } as Held.Paused).why!!.startsWith("Not enough space")) }
        assertEquals(0, ranges.size)
    }

    @Test fun `two wait for each other, and delete takes everything with it`() {
        val a = model("a")
        val b = model("b")
        val downloads = downloads(a, b)
        downloads.start(a)
        downloads.start(b)
        downloads.wait("a") { it is Held.Ready }
        downloads.wait("b") { it is Held.Ready }
        downloads.cache(a).mkdirs()
        File(downloads.cache(a), "x").writeText("12345")
        downloads.refresh()
        assertEquals(Held.Ready(data.size + 5L), downloads.held.value["a"])
        downloads.delete(a)
        downloads.wait("a") { it is Held.Absent }
        assertFalse(downloads.file(a).exists() || downloads.cache(a).exists())
        assertTrue(downloads.file(b).exists())
    }
}
