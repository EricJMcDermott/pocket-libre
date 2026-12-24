package org.pocketlibre.todotest.data

import android.content.res.AssetManager
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.TranscriptReader

/** Three invented conversations to try things out with. */
object Samples {
    private val files = mapOf(Language.GERMAN to "Küche in der Lindenstraße", Language.ITALIAN to "Festa di quartiere", Language.ENGLISH to "Garden shed")

    fun read(assets: AssetManager) = files.map { (language, title) ->
        val text = assets.open("practice/${language.code}.txt").use { it.readBytes().decodeToString() }
        Transcript("practice-${language.code}", title, language, 0, TranscriptReader.read(text), practice = true)
    }
}
