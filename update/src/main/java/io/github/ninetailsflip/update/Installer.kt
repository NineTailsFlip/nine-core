package io.github.ninetailsflip.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** [NineUpdates.install]: download, verify, PackageInstaller session, Android's answer. */
internal object Installer {
    private const val TAG = "NineUpdates"
    private const val ACTION_STATUS = "io.github.ninetailsflip.update.SESSION_STATUS"
    private const val DOWNLOAD_TIMEOUT_MS = 30_000
    private const val ANSWER_TIMEOUT_MINUTES = 10L
    private const val MAX_APK_BYTES = 512L shl 20
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun install(
        context: Context,
        app: UpdatableApp,
        info: UpdateInfo,
        abis: List<String>,
        progress: (Long, Long) -> Unit,
        cancelled: () -> Boolean,
    ): InstallOutcome {
        check(Looper.myLooper() != Looper.getMainLooper()) { "NineUpdates.install blocks: call it off the main thread" }
        val apk = info.apkFor(abis)
        refusal(app.versionCode, info, apk)?.let { return InstallOutcome.Failed(it) }
        val dir = File(context.cacheDir, "nine-updates").apply { mkdirs() }
        val file = File(dir, "${app.packageName}-${info.versionCode}.apk")
        try {
            download(apk!!, file, DOWNLOAD_TIMEOUT_MS, progress, cancelled)?.let { return it }
            if (cancelled()) return InstallOutcome.Cancelled
            return commit(context, app.packageName, file)
        } finally {
            file.delete()
        }
    }

    /** Why [info] can't be installed over [installedVersionCode] with [apk], or null if it can. */
    fun refusal(installedVersionCode: Long, info: UpdateInfo, apk: UpdateApk?): String? = when {
        !info.isNewerThan(installedVersionCode) -> "${info.versionName} isn't newer than the installed version"
        apk == null -> "${info.versionName} has no APK for this phone"
        !apk.url.startsWith("https://") -> "the APK isn't served over https"
        !SHA256.matches(apk.sha256) -> "update.json has no valid SHA-256 for the APK"
        else -> null
    }

    /** Downloads [apk] to [file] and checks it: null when it's the file update.json describes. */
    fun download(apk: UpdateApk, file: File, timeoutMs: Int, progress: (Long, Long) -> Unit, cancelled: () -> Boolean): InstallOutcome? {
        val connection = Http.open(apk.url, timeoutMs)
        try {
            val limit = if (apk.size > 0) apk.size else MAX_APK_BYTES
            val total = if (apk.size > 0) apk.size else connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            Http.body(connection).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) return InstallOutcome.Cancelled
                        val read = input.read(buffer)
                        if (read < 0) break
                        done += read
                        if (done > limit) return InstallOutcome.Failed("the download is larger than update.json says")
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        progress(done, total)
                    }
                }
            }
            if (apk.size > 0 && done != apk.size) return InstallOutcome.Failed("the download is incomplete")
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha != apk.sha256) return InstallOutcome.Failed("the download is damaged (checksum mismatch)")
            return null
        } catch (e: IOException) {
            Log.w(TAG, "download ${apk.url}", e)
            return InstallOutcome.Failed("couldn't download: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            (connection as? HttpURLConnection)?.disconnect()
        }
    }

    fun isAnswer(intent: Intent, sessionId: Int): Boolean =
        intent.hasExtra(PackageInstaller.EXTRA_STATUS) &&
            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId) == sessionId

    /** Android's answer to a session, as an outcome. */
    fun outcomeOf(status: Int, message: String?, confirm: Intent?, sessionId: Int): InstallOutcome = when (status) {
        PackageInstaller.STATUS_SUCCESS -> InstallOutcome.Installed
        PackageInstaller.STATUS_PENDING_USER_ACTION ->
            if (confirm != null) InstallOutcome.NeedsUser(confirm, sessionId)
            else InstallOutcome.Failed("Android wants a confirmation but offers no screen for it")
        PackageInstaller.STATUS_FAILURE_ABORTED -> InstallOutcome.Cancelled
        else -> InstallOutcome.Failed(
            listOfNotNull(
                when (status) {
                    // Most often: signed with another key (a debug build, or someone else's).
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "conflicts with the installed app"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "not compatible with this phone"
                    PackageInstaller.STATUS_FAILURE_INVALID -> "not a valid APK for this app"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "not enough storage"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked"
                    else -> "Android refused the update"
                },
                message?.takeIf { it.isNotBlank() },
            ).joinToString(": "),
        )
    }

    fun commit(context: Context, packageName: String, file: File): InstallOutcome {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            // The APK must be this package: an update.json can't install anything else.
            setAppPackageName(packageName)
            // Honoured with INSTALL_PACKAGES (Settings); without it Android asks the user
            // (STATUS_PENDING_USER_ACTION).
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // From an app store, not a downloaded file: keeps Android's "restricted settings"
            // (notification and accessibility access) open to the app.
            setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
        }
        val sessionId = try {
            installer.createSession(params)
        } catch (e: Exception) {
            Log.w(TAG, "createSession", e)
            return InstallOutcome.Failed("couldn't start the install: ${e.message ?: e.javaClass.simpleName}")
        }
        val action = "$ACTION_STATUS.$sessionId"
        val answers = LinkedBlockingQueue<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                // Android's answer always has a status and names the session.
                if (isAnswer(intent, sessionId)) answers.offer(intent)
            }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(action).setPackage(context.packageName),
                    // Mutable: Android adds the status to it.
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(callback.intentSender)
            }
            val answer = answers.poll(ANSWER_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                ?: return InstallOutcome.Failed("Android's installer didn't answer")
            return outcomeOf(
                answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
                answer.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                answer.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java),
                sessionId,
            )
        } catch (e: Exception) {
            Log.w(TAG, "install $packageName", e)
            runCatching { installer.abandonSession(sessionId) }
            return InstallOutcome.Failed("couldn't install: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
