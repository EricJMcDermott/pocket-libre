package org.pocketlibre.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant

/**
 * Remembers how the app last came to grief, in its own storage only. Nothing is
 * sent anywhere; the person holding the phone can copy it.
 */
object CrashLog {
    private const val LIMIT = 24_000
    private var file: File? = null
    private var version = ""
    private val current = MutableStateFlow<Long?>(null)

    /** When the last one was written, or null when there is none. */
    val last: StateFlow<Long?> = current.asStateFlow()

    /** For background work: an error nobody expected ends that piece of work and not the whole app. */
    val handler = CoroutineExceptionHandler { _, e ->
        Log.e("PocketLibre", "background work failed", e)
        write("A background task failed; the app went on", describe(e))
    }

    fun install(context: Context) {
        open(context)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            write("The app stopped (thread ${thread.name})", describe(e))
            before?.uncaughtException(thread, e)
        }
    }

    internal fun open(context: Context) {
        version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
        file = File(File(context.filesDir, "crash").apply { mkdirs() }, "last.txt").also { f -> current.value = f.lastModified().takeIf { f.length() > 0 } }
    }

    fun read(): String? = runCatching { file?.readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    fun clear() {
        file?.delete()
        current.value = null
    }

    @Synchronized
    internal fun write(what: String, text: String, at: Long = System.currentTimeMillis()) {
        // This runs while the app is going down. It must not add a problem of its own.
        runCatching {
            val f = file ?: return
            f.writeText("Pochette $version, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n${Instant.ofEpochMilli(at)}\n$what\n\n$text".take(LIMIT))
            current.value = at
        }
    }

    /**
     * A stack trace without what the errors quote: a parser, for one, puts the
     * text it stumbled over into its message, and that can be a transcript.
     */
    internal fun describe(e: Throwable): String = buildString {
        var next: Throwable? = e
        val seen = HashSet<Throwable>()
        while (next != null && seen.add(next)) {
            if (next !== e) append("Caused by: ")
            append(next.javaClass.name)
            if (quotable(next)) next.message?.let { append(": ").append(it.lineSequence().first().take(300)) }
            append('\n')
            next.stackTrace.take(60).forEach { append("    at ").append(it).append('\n') }
            next = next.cause
        }
    }

    private fun quotable(e: Throwable) = e.javaClass.name.let { n ->
        n.startsWith("android.") || n.startsWith("org.pocketlibre.core.protocol.") ||
            e is IllegalStateException || e is SecurityException || e is NullPointerException || e is ClassCastException || e is IndexOutOfBoundsException || e is OutOfMemoryError || e is LinkageError
    }

    /**
     * What Android itself noted about the last time: a crash in native code, a
     * freeze, or being stopped for lack of memory never reach the handler above.
     */
    fun collect(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val seen = File(context.filesDir, "crash/seen")
            val until = runCatching { seen.readText().toLong() }.getOrDefault(0L)
            val all = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8)
            val exit = all.filter { it.timestamp > until }.firstNotNullOfOrNull { e -> reason(e)?.let { e to it } }
            all.maxOfOrNull { it.timestamp }?.let { seen.writeText(it.toString()) }
            val (e, why) = exit ?: return
            // The handler has already written this one, with the real trace.
            if (e.reason == ApplicationExitInfo.REASON_CRASH && (current.value ?: 0) > e.timestamp - 60_000) return
            write(why, "${e.description.orEmpty().take(300)}\nMemory ${e.pss / 1024} MB, importance ${e.importance}\n\n${mainThread(e)}", e.timestamp)
        }.onFailure { Log.w("PocketLibre", "no exit reasons", it) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun reason(e: ApplicationExitInfo): String? = when (e.reason) {
        ApplicationExitInfo.REASON_CRASH -> "The app stopped"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "The app stopped in native code (signal ${e.status})"
        ApplicationExitInfo.REASON_ANR -> "The app froze and Android stopped it"
        // Being cleared away while nobody uses it is normal.
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Android stopped the app because memory ran out".takeIf { e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE }
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android stopped the app for using too much"
        else -> null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun mainThread(e: ApplicationExitInfo): String {
        if (e.reason != ApplicationExitInfo.REASON_ANR) return ""
        return runCatching { e.traceInputStream?.bufferedReader()?.useLines { lines -> lines.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(80).joinToString("\n") } }.getOrNull().orEmpty()
    }
}
