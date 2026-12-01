package io.github.ninetailsflip.update

import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class InstallerTest {
    private val context = RuntimeEnvironment.getApplication()
    private val dir = File.createTempFile("nine", "").apply { delete(); mkdirs() }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val goodSha = "b".repeat(64)
    private fun info(versionCode: Long, vararg apks: UpdateApk) = UpdateInfo("w9", versionCode, "0.$versionCode", "", apks.toList())
    private fun apk(url: String = "https://github.com/x/w9.apk", sha256: String = goodSha, abi: String = "universal") =
        UpdateApk(abi, url, 100, sha256)

    // ── Before anything is downloaded ──────────────────────────────────────────────────────────

    @Test
    fun `installs only something newer, for this phone, over https, with a checksum`() {
        val ok = info(8, apk())
        assertNull(Installer.refusal(7, ok, ok.apkFor(listOf("arm64-v8a"))))
        assertTrue(Installer.refusal(8, ok, ok.apkFor(listOf("arm64-v8a")))!!.contains("isn't newer"))
        assertTrue(Installer.refusal(9, ok, ok.apkFor(listOf("arm64-v8a")))!!.contains("isn't newer"))
        assertTrue(Installer.refusal(7, info(8), null)!!.contains("no APK"))
        assertTrue(Installer.refusal(7, ok, apk(url = "http://github.com/x/w9.apk"))!!.contains("https"))
        assertTrue(Installer.refusal(7, ok, apk(sha256 = "abc"))!!.contains("SHA-256"))
    }

    @Test
    fun `a refused update fails before any download`() {
        val app = UpdatableApp("io.github.ninetailsflip.w9", "W9", 8, "0.8", "NineTailsFlip/w9")
        var outcome: InstallOutcome? = null
        Thread { outcome = NineUpdates.install(context, app, info(8, apk())) }.apply { start(); join() }
        assertTrue((outcome as InstallOutcome.Failed).message.contains("isn't newer"))
    }

    @Test(expected = IllegalStateException::class)
    fun `never blocks the main thread`() {
        val app = UpdatableApp("io.github.ninetailsflip.w9", "W9", 7, "0.7", "NineTailsFlip/w9")
        NineUpdates.install(context, app, info(8, apk()))
    }

    // ── Downloading ────────────────────────────────────────────────────────────────────────────

    private val bytes = ByteArray(200_000) { (it % 251).toByte() }
    private val source = File(dir, "source.apk").apply { writeBytes(bytes) }
    private val target = File(dir, "target.apk")
    private fun served(size: Long = bytes.size.toLong(), sha256: String = sha(bytes)) =
        UpdateApk("universal", source.toURI().toString(), size, sha256)

    @Test
    fun `downloads and verifies the APK`() {
        val seen = mutableListOf<Pair<Long, Long>>()
        assertNull(Installer.download(served(), target, 1000, { done, total -> seen += done to total }, { false }))
        assertTrue(target.readBytes().contentEquals(bytes))
        assertEquals(bytes.size.toLong() to bytes.size.toLong(), seen.last())
        assertTrue(seen.zipWithNext().all { (a, b) -> a.first < b.first })
    }

    @Test
    fun `a damaged, short or long download is refused`() {
        val damaged = Installer.download(served(sha256 = "0".repeat(64)), target, 1000, { _, _ -> }, { false })
        assertTrue((damaged as InstallOutcome.Failed).message.contains("checksum"))
        val short = Installer.download(served(size = bytes.size + 1L), target, 1000, { _, _ -> }, { false })
        assertTrue((short as InstallOutcome.Failed).message.contains("incomplete"))
        val long = Installer.download(served(size = 1000), target, 1000, { _, _ -> }, { false })
        assertTrue((long as InstallOutcome.Failed).message.contains("larger"))
        val missing = Installer.download(served().copy(url = File(dir, "none.apk").toURI().toString()), target, 1000, { _, _ -> }, { false })
        assertTrue((missing as InstallOutcome.Failed).message.startsWith("couldn't download"))
    }

    @Test
    fun `a cancelled download stops`() {
        var chunks = 0
        val outcome = Installer.download(served(), target, 1000, { _, _ -> chunks++ }, { chunks >= 1 })
        assertEquals(InstallOutcome.Cancelled, outcome)
        assertEquals(1, chunks)
    }

    // ── Android's answer ───────────────────────────────────────────────────────────────────────

    @Test
    fun `android's answers become outcomes`() {
        assertEquals(InstallOutcome.Installed, Installer.outcomeOf(PackageInstaller.STATUS_SUCCESS, null, null, 1))
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")
        assertEquals(InstallOutcome.NeedsUser(confirm, 5), Installer.outcomeOf(PackageInstaller.STATUS_PENDING_USER_ACTION, null, confirm, 5))
        assertTrue(Installer.outcomeOf(PackageInstaller.STATUS_PENDING_USER_ACTION, null, null, 5) is InstallOutcome.Failed)
        assertEquals(InstallOutcome.Cancelled, Installer.outcomeOf(PackageInstaller.STATUS_FAILURE_ABORTED, "aborted", null, 1))
        assertEquals(
            InstallOutcome.Failed("conflicts with the installed app: INSTALL_FAILED_UPDATE_INCOMPATIBLE"),
            Installer.outcomeOf(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE", null, 1),
        )
        assertEquals(InstallOutcome.Failed("not enough storage"), Installer.outcomeOf(PackageInstaller.STATUS_FAILURE_STORAGE, " ", null, 1))
        assertEquals(InstallOutcome.Failed("Android refused the update"), Installer.outcomeOf(PackageInstaller.STATUS_FAILURE, null, null, 1))
    }

    /** Commits a file through [Installer.commit] on a worker thread and answers its session the
     *  way Android does, with [status] (and [extras]) on the session's status intent. Robolectric's
     *  own commit answers at once without a status, which the installer must ignore. */
    private fun commitAnswered(status: Int, extras: Intent.() -> Unit = {}): InstallOutcome? {
        val file = File(dir, "w9.apk").apply { writeBytes(ByteArray(1000) { 7 }) }
        var outcome: InstallOutcome? = null
        val worker = Thread { outcome = Installer.commit(context, "io.github.ninetailsflip.w9", file) }.apply { start() }
        val deadline = System.currentTimeMillis() + 10_000
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            // The worker's status receiver is up from before the commit until the answer.
            statusActions().firstOrNull()?.let { action ->
                val id = action.substringAfterLast('.').toInt()
                context.sendBroadcast(
                    Intent(action)
                        .setPackage(context.packageName)
                        .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
                        .putExtra(PackageInstaller.EXTRA_STATUS, status)
                        .apply(extras),
                )
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        worker.join(1000)
        return outcome
    }

    private fun statusActions(): List<String> = shadowOf(context).registeredReceivers.flatMap { wrapper ->
        (0 until wrapper.intentFilter.countActions()).map { wrapper.intentFilter.getAction(it) }
    }.filter { it.startsWith("io.github.ninetailsflip.update.SESSION_STATUS.") }

    private fun statusReceivers() = statusActions().size

    @Test
    fun `a committed session reports android's answer`() {
        assertEquals(InstallOutcome.Installed, commitAnswered(PackageInstaller.STATUS_SUCCESS))
        assertEquals(0, statusReceivers())
        // The session only takes an APK of the app being updated.
        assertEquals("io.github.ninetailsflip.w9", context.packageManager.packageInstaller.allSessions.single().appPackageName)
    }

    @Test
    fun `a session that needs the user hands over Android's screen`() {
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")
        val outcome = commitAnswered(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, confirm) }
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", (outcome as InstallOutcome.NeedsUser).confirm.action)
        assertTrue(outcome.sessionId > 0)
        assertEquals(0, statusReceivers())
    }

    @Test
    fun `a refused session reports why`() {
        val outcome = commitAnswered(PackageInstaller.STATUS_FAILURE_CONFLICT) {
            putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_UPDATE_INCOMPATIBLE")
        }
        assertEquals(InstallOutcome.Failed("conflicts with the installed app: INSTALL_FAILED_UPDATE_INCOMPATIBLE"), outcome)
        assertEquals(0, statusReceivers())
    }

    @Test
    fun `only android's answer for this session counts`() {
        fun answer(vararg extras: Pair<String, Int>) = Intent().apply { extras.forEach { (k, v) -> putExtra(k, v) } }
        assertTrue(Installer.isAnswer(answer(PackageInstaller.EXTRA_STATUS to 0, PackageInstaller.EXTRA_SESSION_ID to 4), 4))
        assertTrue(Installer.isAnswer(answer(PackageInstaller.EXTRA_STATUS to 0), 4))
        assertFalse(Installer.isAnswer(answer(PackageInstaller.EXTRA_STATUS to 0, PackageInstaller.EXTRA_SESSION_ID to 5), 4))
        assertFalse(Installer.isAnswer(answer(PackageInstaller.EXTRA_SESSION_ID to 4), 4))
        assertFalse(Installer.isAnswer(Intent(), 4))
    }

    @Test
    fun `without INSTALL_PACKAGES the user is asked`() {
        assertFalse(NineUpdates.canInstallWithoutUser(context))
    }
}
