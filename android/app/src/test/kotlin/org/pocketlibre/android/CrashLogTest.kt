package org.pocketlibre.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CrashLogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun open() { CrashLog.open(context); CrashLog.clear() }
    @After fun close() { Thread.setDefaultUncaughtExceptionHandler(before); CrashLog.clear() }

    @Test fun `a crash is written down and still ends the app`() {
        var passed: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> passed = e }
        assertNull(CrashLog.read())
        assertNull(CrashLog.last.value)
        CrashLog.install(context)
        val e = IllegalStateException("called from a wrong thread", RuntimeException("inside"))
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), e)
        assertSame("Android gets to do what it does", e, passed)
        val text = CrashLog.read()!!
        assertTrue(text, "called from a wrong thread" in text && "CrashLogTest" in text && "Caused by: java.lang.RuntimeException" in text && "Android" in text)
        CrashLog.open(context)
        assertNotNull("still there after a restart", CrashLog.last.value)
        CrashLog.clear()
        assertNull(CrashLog.read())
        assertNull(CrashLog.last.value)
    }

    @Test fun `what people said isn't in it`() {
        val broken = runCatching { kotlinx.serialization.json.Json.parseToJsonElement("""{"text": "my secret diary", oops""") }.exceptionOrNull()!!
        assertTrue("the message does quote it", "secret" in broken.message.orEmpty())
        val text = CrashLog.describe(IllegalStateException("outer", broken))
        assertFalse(text, "secret" in text)
        assertTrue("outer" in text && broken.javaClass.name in text)
    }

    @Test fun `background work that fails is noted and nothing else stops`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CrashLog.handler)
        scope.launch { error("nobody expected this") }.join()
        assertTrue("the app went on" in CrashLog.read()!!)
        var ran = false
        scope.launch { ran = true }.join()
        assertTrue(ran)
    }
}
