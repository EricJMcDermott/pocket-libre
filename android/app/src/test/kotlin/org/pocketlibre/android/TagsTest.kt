package org.pocketlibre.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.Db
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.RecordingTag
import org.pocketlibre.android.data.TagRow
import org.pocketlibre.android.recorder.RecorderState
import org.pocketlibre.android.ui.library.libraryState
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TagsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun names(tags: List<TagRow>) = tags.map { it.name }

    /** A database exactly as 1.0.x made it, from the schema that version was built with. */
    private fun old(name: String): SQLiteDatabase {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        val schema = JSONObject(File("schemas/org.pocketlibre.android.data.Db/1.json").readText()).getJSONObject("database")
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        fun org.json.JSONArray.each(use: (Int) -> Unit) = repeat(length(), use)
        val entities = schema.getJSONArray("entities")
        entities.each { i ->
            val e = entities.getJSONObject(i)
            fun sql(s: String) = db.execSQL(s.replace("\${TABLE_NAME}", e.getString("tableName")))
            sql(e.getString("createSql"))
            e.optJSONArray("indices")?.let { all -> all.each { n -> sql(all.getJSONObject(n).getString("createSql")) } }
        }
        val setup = schema.getJSONArray("setupQueries")
        setup.each { db.execSQL(setup.getString(it)) }
        db.version = 1
        return db
    }

    @Test fun `updating from 1_0 keeps everything and adds the two tags`() = runBlocking {
        old("update.db").use { db ->
            db.execSQL(
                "INSERT INTO recording (id, title, titled, startedAt, createdAt, durationMs, fileName, sizeBytes, sha256, mime, source, originalName, verified, keepLocal, " +
                    "revision, transcriptComplete, speakersLabeled, silent, excerpt, positionMs, note, noteUpdatedAt) VALUES " +
                    "('r1', 'Gärtnerei', 1, 5, 6, 60000, 'r1.mp3', 10, 'sha', 'audio/mpeg', 'file', 'talk.mp3', 1, 0, 3, 1, 1, 0, 'Die Hecke', 1234, 'Mulch bestellen', 7)",
            )
            db.execSQL("INSERT INTO segment VALUES ('s1', 'r1', 3, 0, 0, 1900, 'Die Hecke braucht Wasser.', 'Die Ecke braucht Wasser.', 1, 'v1', 1, 0, '')")
            db.execSQL("INSERT INTO speaker VALUES ('v1', 'r1', 1, 'Marta')")
            db.execSQL("INSERT INTO task VALUES ('t1', 'r1', 's1', 0, 'Schlauch holen', 1, 8, 9)")
            db.execSQL("INSERT INTO search (recordingId, kind, refId, timeMs, body) VALUES ('r1', 'segment', 's1', 0, 'Die Hecke braucht Wasser.')")
        }

        val db = Db.open(context, "update.db")
        val library = Library(db, org.pocketlibre.android.data.AudioStore(context))
        val r = library.dao.recording("r1")!!
        assertEquals(listOf("Gärtnerei", "Mulch bestellen", "r1.mp3", 1234L, 3), listOf(r.title, r.note, r.fileName, r.positionMs, r.revision))
        val line = library.dao.segments("r1", 3).single()
        assertEquals(listOf("Die Hecke braucht Wasser.", "Die Ecke braucht Wasser.", "v1", true), listOf(line.text, line.machineText, line.speakerId, line.edited))
        assertEquals("Marta", library.dao.speakers("r1").single().name)
        assertEquals("Schlauch holen" to true, library.dao.tasksOf("r1").single().let { it.text to it.done })
        assertEquals(1, library.search("hecke").size)

        assertEquals(listOf("Personal", "Work"), names(library.dao.allTags()))
        library.setTag("r1", "work", true)
        library.deleteTag("personal")
        db.close()

        val again = Db.open(context, "update.db")
        assertEquals("a deleted tag stays deleted", listOf("Work"), names(again.library().allTags()))
        assertEquals(listOf(RecordingTag("r1", "work")), again.library().recordingTags().first())
        again.close()
    }

    @Test fun `a new library starts with the same two tags`() = runBlocking {
        val db = Db.open(context, "new.db")
        assertEquals(listOf("Personal", "Work"), names(db.library().allTags()))
        db.close()
    }

    @Test fun `tags are added once, whatever their case, and never empty`() = runBlocking {
        val b = Bench()
        val garden = b.library.addTag("  Garden \n plans ")!!
        assertEquals("Garden plans", garden.name)
        assertEquals(garden, b.library.addTag("GARDEN PLANS"))
        assertEquals("work", b.library.addTag("work")!!.id)
        assertNull(b.library.addTag("   "))
        assertEquals(30, b.library.addTag("x".repeat(80))!!.name.length)
        assertEquals(4, b.dao.allTags().size)
        b.close()
    }

    @Test fun `deleting a tag leaves the recording alone, and can be undone`() = runBlocking {
        val b = Bench()
        val r = b.recording("r1"); b.recording("r2")
        val tag = b.library.addTag("Garden", "r1")!!
        b.library.setTag("r1", "work", true)
        b.library.setTag("r1", "work", true)
        val before = b.dao.recording("r1")
        assertEquals(listOf("Work", "Garden"), names(b.dao.tagsOf("r1")))
        assertEquals(listOf("r1"), b.library.search("garden").map { it.recording.id })

        val had = b.library.deleteTag(tag.id)
        assertEquals(listOf("r1"), had)
        assertEquals(before, b.dao.recording("r1"))
        assertTrue(b.files.audioFile(r).exists())
        assertEquals(listOf("Work"), names(b.dao.tagsOf("r1")))
        assertTrue(b.library.search("garden").isEmpty())

        b.library.restoreTag(tag, had + "gone")
        assertEquals(listOf("Work", "Garden"), names(b.dao.tagsOf("r1")))
        assertEquals(1, b.library.search("garden").size)

        b.library.setTag("r1", "work", false)
        assertEquals(listOf("Garden"), names(b.dao.tagsOf("r1")))
        assertTrue(b.library.search("work").isEmpty())
        b.close()
    }

    @Test fun `deleting a recording leaves the tag`() = runBlocking {
        val b = Bench()
        b.recording("r1")
        b.library.setTag("r1", "work", true)
        b.library.delete("r1", false)
        assertEquals(emptyList<RecordingTag>(), b.dao.recordingTags().first())
        assertEquals(2, b.dao.allTags().size)
        b.close()
    }

    @Test fun `the library shows only what is tagged`() {
        fun r(id: String) = Recording(id, id, true, 1_700_000_000_000, 1, 60_000, "$id.mp3", 10, id, "audio/mpeg", Recording.FROM_FILE, "a.mp3")
        val tags = listOf(TagRow("personal", "Personal", 0), TagRow("work", "Work", 1))
        val links = listOf(RecordingTag("a", "work"), RecordingTag("a", "personal"), RecordingTag("b", "personal"))
        fun state(filter: String?, chosen: Set<String> = emptySet(), recordings: List<Recording> = listOf(r("a"), r("b"), r("c"))) =
            libraryState(recordings, emptyList(), null, RecorderState(), null, chosen, tags, links, filter)
        fun ids(filter: String?) = state(filter).groups.flatMap { it.second }.map { it.id }

        assertEquals(listOf("a", "b", "c"), ids(null))
        assertEquals(listOf("a"), ids("work"))
        assertEquals("a filter that was deleted shows everything", 3, ids("deleted").size)
        assertTrue(state(null).groups.first().second.first().meta.endsWith("Personal · Work"))
        val only = state("work", setOf("a", "b"))
        assertTrue("not the one everything has", only.groups.first().second.first().meta.endsWith("· Personal"))
        assertEquals("hidden recordings aren't selected", setOf("a"), only.selection)
        assertEquals(listOf(false, true), only.tags.map { it.on })
        assertTrue("nothing to filter yet", state(null, recordings = emptyList()).tags.isEmpty())
    }

    @Test fun `languages appear once there are several, and filter together with tags`() {
        fun r(id: String, chosen: String?, heard: String?) =
            Recording(id, id, true, 1_700_000_000_000, 1, 60_000, "$id.mp3", 10, id, "audio/mpeg", Recording.FROM_FILE, "a.mp3", language = chosen, detectedLanguage = heard)
        val mixed = listOf(r("a", null, "en"), r("b", null, "de"), r("c", "it", "de"), r("d", null, null))
        val tags = listOf(TagRow("work", "Work", 0))
        fun state(recordings: List<Recording>, language: String? = null, tag: String? = null) =
            libraryState(recordings, emptyList(), null, RecorderState(), null, setOf("a", "b"), tags, listOf(RecordingTag("a", "work"), RecordingTag("b", "work")), tag, language)
        fun org.pocketlibre.android.ui.library.LibraryState.rows() = groups.flatMap { it.second }
        fun org.pocketlibre.android.ui.library.LibraryState.metas() = rows().associate { it.id to it.meta }

        val one = state(listOf(r("a", null, "de"), r("b", "de", "en"), r("d", null, null)))
        assertTrue("one language needs no filter", one.languages.isEmpty())
        assertTrue("and no names", one.metas().values.none { "German" in it })

        val all = state(mixed)
        assertEquals("the chosen one counts, not the one that was heard", listOf("German", "Italian", "English"), all.languages.map { it.name })
        assertTrue(all.metas().getValue("a").endsWith("· English · Work"))
        assertTrue(all.metas().getValue("c").endsWith("· Italian"))
        assertTrue("not known yet", all.metas().getValue("d").endsWith("min"))

        val german = state(mixed, "de")
        assertEquals(listOf("b"), german.rows().map { it.id })
        assertTrue("every row would say the same", "German" !in german.metas().getValue("b"))
        assertEquals(listOf(true, false, false), german.languages.map { it.on })
        assertEquals("hidden recordings aren't selected", setOf("b"), german.selection)

        assertEquals(listOf("a", "b"), state(mixed, tag = "work").rows().map { it.id })
        assertTrue("both have to fit", state(mixed, "it", "work").rows().isEmpty())
        assertEquals("a language that is gone shows everything", 4, state(mixed, "fr").rows().size)
    }
}
