package org.pocketlibre.todotest.run

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.Part
import org.pocketlibre.todotest.core.PartResult
import org.pocketlibre.todotest.core.Todo
import org.pocketlibre.todotest.core.Vitals
import org.pocketlibre.todotest.engine.TodoModel
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What goes back and forth between the app and the process that holds the model. */
internal object Wire {
    const val HELLO = 1
    const val LOAD = 2
    const val FIND = 3
    const val FAILED = 4
    const val VITALS = 5
    const val PID = "pid"
    const val TEXT = "text"
    const val PATH = "path"
    const val CACHE = "cache"
    const val GPU = "gpu"
    const val TOOK = "took"

    @Serializable data class Question(val index: Int, val lines: List<Line>, val repeated: Int, val language: Language)
    @Serializable data class Reply(val result: PartResult, val todos: List<Todo>)

    val json = Json
}

/** Runs in its own process. It keeps nothing: when the app lets go of it, everything is gone. */
class ModelService : Service() {
    private val work = Executors.newSingleThreadExecutor()
    private val watch = Executors.newSingleThreadScheduledExecutor()
    private var model: TodoModel? = null
    @Volatile private var vitals = Vitals()
    @Volatile private var client: Messenger? = null

    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            val data = Bundle(message.data)
            val back = message.replyTo
            when (message.what) {
                Wire.HELLO -> {
                    client = back
                    say(Wire.HELLO, Bundle().apply { putInt(Wire.PID, Process.myPid()) })
                }
                Wire.LOAD -> work.execute { guarded { load(data) } }
                Wire.FIND -> work.execute { guarded { find(data) } }
            }
        }
    })

    override fun onCreate() {
        super.onCreate()
        watch.scheduleWithFixedDelay({ runCatching(::measure) }, 0, 1, TimeUnit.SECONDS)
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun guarded(block: () -> Unit) = try {
        block()
    } catch (failure: Throwable) {
        say(Wire.FAILED, Bundle().apply { putString(Wire.TEXT, "${failure.javaClass.simpleName}: ${failure.message}".take(2_000)) })
    }

    private fun load(data: Bundle) {
        val cache = data.getString(Wire.CACHE)!!.also { File(it).mkdirs() }
        val loaded = TodoModel.load(data.getString(Wire.PATH)!!, data.getBoolean(Wire.GPU), cache)
        model = loaded
        measure()
        say(Wire.LOAD, Bundle().apply { putLong(Wire.TOOK, loaded.loadMilliseconds) })
    }

    private fun find(data: Bundle) {
        val question = Wire.json.decodeFromString<Wire.Question>(data.getString(Wire.TEXT)!!)
        val part = Part(question.index, question.lines, question.repeated)
        val reply = checkNotNull(model) { "No model is loaded" }.find(part, question.language)
        measure()
        val result = PartResult(
            part.index, part.lines.size, reply.milliseconds, reply.readTokens, reply.writtenTokens,
            reply.readPerSecond, reply.writtenPerSecond, reply.answer.faults, reply.raw,
        )
        say(Wire.FIND, Bundle().apply { putString(Wire.TEXT, Wire.json.encodeToString(Wire.Reply(result, reply.answer.todos))) })
    }

    @Synchronized
    private fun measure() {
        val own = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val all = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)
        vitals += Vitals(
            peakMb = own.totalPss / 1024,
            peakGraphicsMb = (own.getMemoryStat("summary.graphics")?.toIntOrNull() ?: 0) / 1024,
            lowestFreeMb = (all.availMem / (1024 * 1024)).toInt(),
            hottest = getSystemService(PowerManager::class.java).currentThermalStatus,
        )
        say(Wire.VITALS, Bundle().apply { putString(Wire.TEXT, Wire.json.encodeToString(vitals)) })
    }

    private fun say(what: Int, data: Bundle) {
        try {
            client?.send(Message.obtain(null, what).also { it.data = data })
        } catch (_: RemoteException) {
            // The app is gone; so will this process be.
        }
    }
}
