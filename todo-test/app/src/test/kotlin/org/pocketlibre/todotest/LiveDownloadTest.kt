package org.pocketlibre.todotest

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.models.Downloads
import org.pocketlibre.todotest.models.Held
import java.io.File
import java.io.RandomAccessFile

/**
 * Finishes real downloads from Hugging Face, whose links redirect to another server. Needs a folder with the complete
 * files: TODOTEST_LIVE_MODELS=/path ./gradlew :app:testDebugUnitTest --tests '*LiveDownloadTest'
 */
class LiveDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `every model resumes at the real server and passes its checksum`() {
        val complete = System.getenv("TODOTEST_LIVE_MODELS")?.let(::File)
        assumeTrue(complete != null)
        for (model in Models.all) {
            val place = folder.newFolder(model.id)
            val part = File(place, model.file + ".part")
            File(complete, model.file).copyTo(part)
            RandomAccessFile(part, "rw").use { it.setLength(model.bytes - 3_000_000) }
            val scope = CoroutineScope(Job() + Dispatchers.Default)
            val downloads = Downloads(listOf(model), place, folder.newFolder(), OkHttpClient(), scope)
            downloads.start(model)
            val end = System.currentTimeMillis() + 120_000
            while (downloads.held.value.getValue(model.id).busy) { check(System.currentTimeMillis() < end) { "still ${downloads.held.value}" }; Thread.sleep(100) }
            assertEquals(Held.Ready(model.bytes), downloads.held.value.getValue(model.id))
            scope.cancel()
            place.deleteRecursively()
        }
    }
}
