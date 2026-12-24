package org.pocketlibre.todotest.models

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.pocketlibre.todotest.core.ModelSpec
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

sealed interface Held {
    data object Absent : Held
    data object Waiting : Held
    data class Loading(val done: Long) : Held
    data class Paused(val done: Long, val why: String?) : Held
    data class Checking(val done: Long) : Held
    data class Ready(val bytes: Long) : Held

    val busy get() = this is Waiting || this is Loading || this is Checking
}

/**
 * Fetches the model files one after the other. A stopped download goes on where it was, and a file only gets its
 * final name once its checksum is right.
 */
class Downloads(
    private val models: List<ModelSpec>,
    private val folder: File,
    private val caches: File,
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val free: () -> Long = { folder.usableSpace },
    private val patience: Long = 3_000,
) {
    private class Final(message: String) : IOException(message)

    private val turn = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    /** Reading from a silent connection doesn't notice that nobody wants it any more; ending the call does. */
    private val calls = ConcurrentHashMap<String, Call>()
    private val states = MutableStateFlow(models.associate { it.id to onDisk(it) })
    val held: StateFlow<Map<String, Held>> = states.asStateFlow()

    fun file(model: ModelSpec) = File(folder, model.file)
    fun cache(model: ModelSpec) = File(caches, model.id)
    private fun part(model: ModelSpec) = File(folder, model.file + ".part")

    private fun onDisk(model: ModelSpec): Held = when {
        file(model).length() == model.bytes -> Held.Ready(model.bytes + size(cache(model)))
        part(model).exists() -> Held.Paused(part(model).length(), null)
        else -> Held.Absent
    }

    private fun size(place: File) = place.walk().filter { it.isFile }.sumOf { it.length() }

    fun refresh() = states.update { now -> now.mapValues { (id, state) -> if (state is Held.Ready) onDisk(models.first { it.id == id }) else state } }

    private fun set(model: ModelSpec, state: Held) = states.update { it + (model.id to state) }

    @Synchronized
    fun start(model: ModelSpec) {
        if (jobs[model.id]?.isActive == true || states.value[model.id] is Held.Ready) return
        set(model, Held.Waiting)
        jobs[model.id] = scope.launch(Dispatchers.IO) {
            try {
                turn.withLock { fetch(model) }
                set(model, onDisk(model))
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                set(model, Held.Paused(part(model).length(), if (failure is Final) failure.message else "The connection was lost."))
            }
        }
    }

    @Synchronized
    fun pause(model: ModelSpec) {
        val job = jobs.remove(model.id) ?: return
        job.cancel()
        calls[model.id]?.cancel()
        scope.launch(Dispatchers.IO) {
            job.join()
            if (jobs[model.id] == null) set(model, onDisk(model))
        }
    }

    /** The file, what is left of a download, and what the runtime prepared from it. */
    @Synchronized
    fun delete(model: ModelSpec) {
        val job = jobs.remove(model.id)
        job?.cancel()
        calls[model.id]?.cancel()
        scope.launch(Dispatchers.IO) {
            job?.join()
            file(model).delete()
            part(model).delete()
            cache(model).deleteRecursively()
            set(model, Held.Absent)
        }
    }

    private suspend fun fetch(model: ModelSpec) {
        folder.mkdirs()
        val part = part(model)
        if (part.length() > model.bytes) part.delete()
        val missing = model.bytes - part.length()
        if (free() < missing + SPARE) throw Final("Not enough space. ${(missing + SPARE) / 1_000_000_000 + 1} GB have to be free.")
        var idle = 0
        while (part.length() < model.bytes) {
            val before = part.length()
            try {
                transfer(model, part)
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                // As long as something arrives it keeps trying; three attempts in a row without a byte are enough.
                idle = if (part.length() > before) 0 else idle + 1
                if (failure is Final || idle >= 3) throw failure
                delay(patience)
            }
        }
        set(model, Held.Checking(0))
        if (checksum(model, part) != model.sha256) {
            part.delete()
            throw Final("The file arrived damaged and was removed. Please download it again.")
        }
        if (!part.renameTo(file(model))) throw Final("The file could not be saved.")
    }

    private suspend fun transfer(model: ModelSpec, part: File) {
        val from = part.length()
        set(model, Held.Loading(from))
        val request = Request.Builder().url(model.url).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
        val call = client.newCall(request)
        calls[model.id] = call
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                val follows = response.code == 206 && response.header("Content-Range")?.startsWith("bytes $from-") == true
                when {
                    response.code in 500..599 || response.code == 429 -> throw IOException("HTTP ${response.code}")
                    !response.isSuccessful -> throw Final("The server refused the download (${response.code}).")
                }
                // A server that ignores the range sends everything again.
                FileOutputStream(part, follows).use { out ->
                    var done = if (follows) from else 0L
                    var shown = 0L
                    val input = response.body.byteStream()
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (done + count > model.bytes) throw Final("The file on the server is not the expected one.")
                        out.write(buffer, 0, count)
                        done += count
                        val now = System.nanoTime() / 1_000_000
                        if (now - shown > 250) {
                            set(model, Held.Loading(done))
                            shown = now
                        }
                    }
                }
            }
        } finally {
            calls.remove(model.id)
        }
        if (part.length() < model.bytes && part.length() == from) throw IOException("Nothing arrived")
    }

    private suspend fun checksum(model: ModelSpec, file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(4 * 1024 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                done += count
                set(model, Held.Checking(done))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** Left free for the runtime's own prepared files, which can be large on the GPU. */
        const val SPARE = 1_200_000_000L
    }
}
