package org.pocketlibre.todotest.run

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Part
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Vitals

/** Talks to [ModelService] and notices when its process dies. */
class ProcessLink(private val context: Context, private val path: (ModelSpec) -> String, private val cache: (ModelSpec) -> String) : ModelLink {
    private sealed interface Event {
        class Reply(val what: Int, val data: Bundle) : Event
        data object Died : Event
    }

    private var service: Messenger? = null
    private var pid = 0
    private var bound = false
    @Volatile private var expected = CompletableDeferred<Event>()
    @Volatile override var vitals = Vitals()
        private set

    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            val data = message.data
            if (message.what == Wire.VITALS) vitals += Wire.json.decodeFromString<Vitals>(data.getString(Wire.TEXT)!!)
            else expected.complete(Event.Reply(message.what, Bundle(data)))
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val messenger = Messenger(binder)
            service = messenger
            runCatching { messenger.send(Message.obtain(null, Wire.HELLO).also { it.replyTo = inbox }) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            expected.complete(Event.Died)
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
    }

    override suspend fun load(model: ModelSpec, chip: Chip): Long {
        expected = CompletableDeferred()
        bound = context.bindService(Intent(context, ModelService::class.java), connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        if (!bound) throw ModelGone(Trouble.LOAD_FAILED, "Android did not start the model process")
        pid = answer(Wire.HELLO, Trouble.LOAD_FAILED).getInt(Wire.PID)
        val data = Bundle().apply {
            putString(Wire.PATH, path(model))
            putString(Wire.CACHE, cache(model))
            putBoolean(Wire.GPU, chip == Chip.GPU)
        }
        return ask(Wire.LOAD, data, Trouble.LOAD_FAILED).getLong(Wire.TOOK)
    }

    override suspend fun find(part: Part, language: Language): Found {
        val question = Wire.Question(part.index, part.lines, part.repeated, language)
        val data = Bundle().apply { putString(Wire.TEXT, Wire.json.encodeToString(question)) }
        val reply = Wire.json.decodeFromString<Wire.Reply>(ask(Wire.FIND, data, Trouble.RUN_FAILED).getString(Wire.TEXT)!!)
        return Found(reply.result, reply.todos)
    }

    private suspend fun ask(what: Int, data: Bundle, otherwise: Trouble): Bundle {
        expected = CompletableDeferred()
        // If the process is already gone, onServiceDisconnected has been or will be called.
        val sent = service?.let { runCatching { it.send(Message.obtain(null, what).also { m -> m.data = data }) }.isSuccess } ?: false
        if (!sent) throw death()
        return answer(what, otherwise)
    }

    private suspend fun answer(what: Int, otherwise: Trouble): Bundle = when (val event = expected.await()) {
        is Event.Died -> throw death()
        is Event.Reply -> if (event.what == what) event.data else throw ModelGone(otherwise, event.data.getString(Wire.TEXT))
    }

    /** Android writes down why a process ended, but not always at once. */
    private suspend fun death(): ModelGone {
        val manager = context.getSystemService(ActivityManager::class.java)
        repeat(10) {
            val exit = manager.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull()?.takeIf { pid != 0 }
            if (exit != null) {
                val kind = if (exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY) Trouble.OUT_OF_MEMORY else Trouble.CRASHED
                return ModelGone(kind, "Exit reason ${exit.reason}, status ${exit.status}" + exit.description?.let { ", $it" }.orEmpty())
            }
            delay(200)
        }
        return ModelGone(Trouble.CRASHED, "The model process ended")
    }

    /** Unbound first, so that Android doesn't start the process again; then ended, so that its memory is free at once. */
    override suspend fun close() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        if (pid != 0) Process.killProcess(pid)
        repeat(20) {
            if (pid == 0 || !java.io.File("/proc/$pid").exists()) return
            delay(100)
        }
    }
}
