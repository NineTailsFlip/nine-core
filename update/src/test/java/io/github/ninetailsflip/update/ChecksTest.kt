package io.github.ninetailsflip.update

import java.io.File
import java.io.IOException
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChecksTest {
    private fun json(versionCode: Long, versionName: String) =
        """{"app": "w9", "versionCode": $versionCode, "versionName": "$versionName", "notes": "",
            "apks": [{"abi": "universal", "url": "https://x/w9.apk", "size": 10, "sha256": "${"a".repeat(64)}"}]}"""

    private fun app(name: String, versionCode: Long) =
        UpdatableApp("io.github.ninetailsflip.$name", name.uppercase(), versionCode, "0.1", "NineTailsFlip/$name")

    @Test
    fun `newer is available, the same or older is up to date`() {
        val newer = Checks.resultFor(7) { json(8, "0.1.7") }
        assertEquals("0.1.7", (newer as CheckResult.Available).info.versionName)
        assertEquals(8L, (Checks.resultFor(8) { json(8, "0.1.7") } as CheckResult.UpToDate).latest!!.versionCode)
        assertTrue(Checks.resultFor(9) { json(8, "0.1.7") } is CheckResult.UpToDate)
    }

    @Test
    fun `no release yet is up to date, not a failure`() {
        assertEquals(CheckResult.UpToDate(null), Checks.resultFor(1) { null })
    }

    @Test
    fun `no answer or a broken file is a failure`() {
        val offline = Checks.resultFor(1) { throw IOException("timeout") }
        assertEquals(CheckResult.Failed("timeout"), offline)
        assertTrue((Checks.resultFor(1) { "<html>" } as CheckResult.Failed).message.startsWith("not an update.json"))
        assertTrue(Checks.resultFor(1) { """{"versionCode": 2}""" } is CheckResult.Failed)
    }

    @Test
    fun `checks every app, in order, each on its own`() {
        val apps = listOf(app("w9", 7), app("g9", 3), app("tg9", 10), app("o9", 1))
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val results = Checks.all(apps, parallelism = 3) { url ->
            asked += url
            when {
                "/w9/" in url -> json(8, "0.1.7")
                "/g9/" in url -> json(3, "0.3.0")
                "/tg9/" in url -> throw IOException("no network")
                else -> null
            }
        }
        assertEquals(apps, results.map { it.app })
        assertTrue(results[0].result is CheckResult.Available)
        assertTrue(results[1].result is CheckResult.UpToDate)
        assertEquals(CheckResult.Failed("no network"), results[2].result)
        assertEquals(CheckResult.UpToDate(null), results[3].result)
        assertEquals(apps.map { NineUpdates.updateJsonUrl(it.repo) }.sorted(), asked.sorted())
        assertEquals(emptyList<AppCheck>(), Checks.all(emptyList(), 4) { error("not asked") })
    }

    @Test
    fun `a missing file is no release`() {
        val dir = File.createTempFile("nine", "").apply { delete(); mkdirs() }
        val file = File(dir, "update.json").apply { writeText(json(2, "0.2")) }
        assertEquals(json(2, "0.2"), Http.textOrNull(file.toURI().toString(), 1000))
        assertNull(Http.textOrNull(File(dir, "missing.json").toURI().toString(), 1000))
        dir.deleteRecursively()
    }
}
