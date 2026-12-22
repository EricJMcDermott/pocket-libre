package org.pocketlibre.core.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns reply notifications into whole `MCU&…` messages.
 *
 * One notification can carry several messages back to back, and with a small
 * MTU one message can span several notifications. A notification that fills
 * the MTU may be continued, so its last message is [pending] until the next
 * notification arrives or [flush] is called after a short quiet time.
 */
class MessageAssembler {
    private val buffer = StringBuilder()

    val pending: Boolean get() = buffer.isNotEmpty()

    fun accept(data: ByteArray, maxPayload: Int): List<String> {
        val text = String(data, Charsets.ISO_8859_1).replace("\u0000", "")
        val out = mutableListOf<String>()
        // A boundary can only be told from a continuation once "MCU&" is seen,
        // and the marker itself can be cut in two; the buffer covers that too.
        buffer.append(text)
        val parts = split(buffer.toString())
        buffer.clear()
        val mayContinue = data.size >= maxPayload
        parts.forEachIndexed { i, part ->
            if (i == parts.lastIndex && mayContinue) buffer.append(part) else out += part.trim()
        }
        return out.filter { it.isNotEmpty() }
    }

    fun flush(): List<String> {
        val text = buffer.toString().trim()
        buffer.clear()
        return if (text.isEmpty()) emptyList() else listOf(text)
    }

    companion object {
        private val BOUNDARY = Regex("(?=MCU&)")
        fun split(text: String): List<String> = text.split(BOUNDARY).filter { it.isNotEmpty() }
    }
}

/** Every reply received, in order, so a reply that arrives early or on its own schedule is never lost. */
class MessageLog {
    private val messages = ArrayDeque<String>()
    private var base = 0
    private val version = MutableStateFlow(0)
    @Volatile private var closed = false

    @Synchronized
    fun add(text: String) {
        messages.addLast(text)
        while (messages.size > KEEP) {
            messages.removeFirst()
            base++
        }
        version.value++
    }

    @Synchronized
    fun mark(): Int = base + messages.size

    @Synchronized
    fun since(mark: Int): List<String> = messages.drop((mark - base).coerceAtLeast(0))

    @Synchronized
    fun close() {
        closed = true
        version.value++
    }

    /** The value of the first `MCU&<name>&<value>` (or bare `MCU&<name>`) after [mark]; null on timeout or disconnect. */
    suspend fun await(name: String, mark: Int, timeoutMs: Long, accept: (String) -> Boolean = { true }): String? =
        awaitMatch(mark, timeoutMs) { messages ->
            messages.firstNotNullOfOrNull { value(it, name)?.takeIf(accept) }
        }

    suspend fun <T : Any> awaitMatch(mark: Int, timeoutMs: Long, match: (List<String>) -> T?): T? =
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val seen = version.value
                match(since(mark))?.let { return@withTimeoutOrNull it }
                if (closed) return@withTimeoutOrNull null
                version.first { it != seen }
            }
            @Suppress("UNREACHABLE_CODE") null
        }

    companion object {
        private const val KEEP = 4000

        fun value(message: String, name: String): String? {
            val exact = "MCU&$name"
            return when {
                message == exact -> ""
                message.startsWith("$exact&") -> message.substring(exact.length + 1)
                else -> null
            }
        }
    }
}
