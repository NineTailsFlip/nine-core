package io.github.ninetailsflip.update

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NineUpdatesDiscoveryTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun install(packageName: String, label: String, versionCode: Long, versionName: String, repo: String?) {
        val app = ApplicationInfo().apply {
            this.packageName = packageName
            nonLocalizedLabel = label
            if (repo != null) metaData = Bundle().apply { putString(NineUpdates.META_REPO, repo) }
        }
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                this.versionName = versionName
                longVersionCode = versionCode
                applicationInfo = app
            },
        )
    }

    @Before
    fun setUp() {
        install("io.github.ninetailsflip.w9", "W9", 7, "0.1.6", "NineTailsFlip/w9")
        install("io.github.ninetailsflip.g9", "G9", 12, "0.3.0", "ninetailsflip/g9")
        install("io.github.ninetailsflip.settings", "Settings", 3, "0.1.2", null)
        install("com.example.sneaky", "Sneaky", 1, "1.0", "someone-else/sneaky")
        install("com.example.broken", "Broken", 1, "1.0", "NineTailsFlip/../evil")
    }

    @Test
    fun `lists the apps that declare a Nine repository, by label`() {
        val apps = NineUpdates.installedApps(context)
        assertEquals(listOf("io.github.ninetailsflip.g9", "io.github.ninetailsflip.w9"), apps.map { it.packageName })
        assertEquals(
            UpdatableApp("io.github.ninetailsflip.w9", "W9", 7, "0.1.6", "NineTailsFlip/w9"),
            apps[1],
        )
        assertEquals("ninetailsflip/g9", apps[0].repo)
    }

    @Test
    fun `one app by package`() {
        assertEquals(12L, NineUpdates.installedApp(context, "io.github.ninetailsflip.g9")!!.versionCode)
        assertNull(NineUpdates.installedApp(context, "io.github.ninetailsflip.settings"))
        assertNull(NineUpdates.installedApp(context, "com.example.sneaky"))
        assertNull(NineUpdates.installedApp(context, "not.installed"))
    }

    @Test
    fun `only well-formed repositories of the Nine account`() {
        fun repo(value: String?) = NineUpdates.repoOf(value?.let { Bundle().apply { putString(NineUpdates.META_REPO, it) } })
        assertEquals("NineTailsFlip/tg9", repo("NineTailsFlip/tg9"))
        assertEquals("NineTailsFlip/tg9", repo(" NineTailsFlip/tg9 "))
        assertNull(repo(null))
        assertNull(repo(""))
        assertNull(repo("NineTailsFlip"))
        assertNull(repo("NineTailsFlip/tg9/extra"))
        assertNull(repo("https://github.com/NineTailsFlip/tg9"))
        assertNull(repo("someone/tg9"))
        assertNull(NineUpdates.repoOf(null))
    }

    @Test
    fun `release urls`() {
        assertEquals(
            "https://github.com/NineTailsFlip/w9/releases/latest/download/update.json",
            NineUpdates.updateJsonUrl("NineTailsFlip/w9"),
        )
        assertEquals("https://github.com/NineTailsFlip/w9/releases", NineUpdates.releasesUrl("NineTailsFlip/w9"))
    }
}
