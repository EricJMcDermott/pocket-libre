package org.pocketlibre.todotest.run

import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Part
import org.pocketlibre.todotest.core.PartResult
import org.pocketlibre.todotest.core.Todo
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Vitals

data class Found(val result: PartResult, val todos: List<Todo>)

/** The model stopped working. [kind] says how, as far as Android tells. */
class ModelGone(val kind: Trouble, message: String?) : Exception(message)

/** One model in memory, somewhere else. */
interface ModelLink {
    /** Milliseconds it took. */
    suspend fun load(model: ModelSpec, chip: Chip): Long
    suspend fun find(part: Part, language: Language): Found
    val vitals: Vitals
    suspend fun close()
}
