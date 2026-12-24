package org.pocketlibre.todotest.data

import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Failure
import org.pocketlibre.todotest.core.SaidDone
import org.pocketlibre.todotest.core.Trouble
import java.io.File

/** Everything the person has put in, in one file that never leaves the phone by itself. */
class Desk(file: File, scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true }
    private val store = AtomicFile(file)
    private val books: MutableStateFlow<Book>
    val book: StateFlow<Book>

    init {
        books = MutableStateFlow(settle(SaidDone.fill(read())))
        book = books.asStateFlow()
        // Compared with what was read, not counted: a change can come before this has started to listen.
        val known = books.value
        scope.launch(Dispatchers.IO) { books.dropWhile { it === known }.conflate().collect(::write) }
    }

    fun change(edit: (Book) -> Book) = books.update(edit)

    private fun read(): Book {
        if (!store.baseFile.exists()) return Book()
        val text = store.readFully().decodeToString()
        return runCatching { json.decodeFromString<Book>(text) }.getOrElse {
            // Marks took someone's time. An unreadable file is put aside, not overwritten.
            store.baseFile.copyTo(File(store.baseFile.path + ".unreadable"), overwrite = true)
            Book()
        }
    }

    private fun write(book: Book) {
        val out = store.startWrite()
        try {
            out.write(json.encodeToString(book).encodeToByteArray())
            store.finishWrite(out)
        } catch (failure: Throwable) {
            store.failWrite(out)
            throw failure
        }
    }

    /** A run that was going when the whole app was ended will not come back. */
    private fun settle(book: Book) = book.copy(
        runs = book.runs.map {
            if (it.finished != null) it
            else it.copy(finished = it.started, stopped = true, failures = it.failures + Failure(Trouble.INTERRUPTED, it.chip, it.parts.size))
        },
    )
}
