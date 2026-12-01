package io.github.ninetailsflip.update

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log

/** An installed app that updates from GitHub Releases: it says so in its manifest with
 *  [NineUpdates.META_REPO]. */
data class UpdatableApp(
    val packageName: String,
    val label: String,
    val versionCode: Long,
    val versionName: String,
    /** "owner/name" on GitHub, e.g. "NineTailsFlip/w9". */
    val repo: String,
)

/** What a check found for one app. */
sealed interface CheckResult {
    /** Nothing newer. [latest] is the release found, or null when the repository has no release
     *  with an update.json yet. */
    data class UpToDate(val latest: UpdateInfo?) : CheckResult

    /** [info] has a higher versionCode than what's installed. */
    data class Available(val info: UpdateInfo) : CheckResult

    /** No answer, or not an update.json: no network, a timeout, a server error. */
    data class Failed(val message: String) : CheckResult
}

/** One app and what its check found. */
data class AppCheck(val app: UpdatableApp, val result: CheckResult)

/** How an install ended. */
sealed interface InstallOutcome {
    /** Android installed it. */
    data object Installed : InstallOutcome

    /** Android wants the user to confirm (the caller doesn't hold INSTALL_PACKAGES): start
     *  [confirm] (with FLAG_ACTIVITY_NEW_TASK from a non-activity context). What the user
     *  decides isn't reported back: read the app again with [NineUpdates.installedApp], or watch
     *  [sessionId] with a PackageInstaller.SessionCallback. */
    data class NeedsUser(val confirm: Intent, val sessionId: Int) : InstallOutcome

    /** The caller's `cancelled` said stop, or the user cancelled Android's dialog. */
    data object Cancelled : InstallOutcome

    /** Not installed; [message] says why, in a line fit for the screen. */
    data class Failed(val message: String) : InstallOutcome
}

/** Updating the Nine apps from one place: the phone's Settings.
 *
 *  An app that updates from GitHub declares its repository in its manifest, inside
 *  `<application>`:
 *
 *  ```xml
 *  <meta-data android:name="nine.update.repo" android:value="NineTailsFlip/w9" />
 *  ```
 *
 *  Settings lists those apps ([installedApps]), checks their latest releases ([check],
 *  [checkAll]) and installs what's newer ([install]). Platform-signed apps (Settings, Lock,
 *  Setup) don't declare it: they update with the ROM.
 *
 *  Only repositories of [OWNERS] count: Settings installs with INSTALL_PACKAGES, without asking,
 *  so a third-party app can't point it at a repository of its own choosing. (Android would still
 *  refuse an APK signed with another key, or for another package.)
 *
 *  [check], [checkAll] and [install] block: call them off the main thread. They need INTERNET;
 *  [installedApps] needs QUERY_ALL_PACKAGES (or the packages in `<queries>`); [install] needs
 *  INSTALL_PACKAGES to install without the user, else REQUEST_INSTALL_PACKAGES and the user's
 *  confirmation. */
object NineUpdates {
    /** The `<meta-data>` name an updatable app declares its "owner/name" GitHub repository with. */
    const val META_REPO = "nine.update.repo"

    /** GitHub accounts whose repositories [installedApps] accepts, compared ignoring case. */
    val OWNERS: Set<String> = setOf("NineTailsFlip")

    const val TIMEOUT_MS = 15_000
    const val PARALLEL_CHECKS = 4

    /** A day: for a caller's own schedule, with [isCheckDue]. */
    const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private const val TAG = "NineUpdates"
    private val REPO = Regex("^([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))/([A-Za-z0-9._-]{1,100})$")

    // ── Discovery ───────────────────────────────────────────────────────────────────────────

    /** Every installed app that declares [META_REPO] with a repository of [OWNERS], by label. */
    @SuppressLint("QueryPermissionsNeeded") // The caller, Settings, holds QUERY_ALL_PACKAGES.
    fun installedApps(context: Context): List<UpdatableApp> {
        val pm = context.packageManager
        return pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            .mapNotNull { toUpdatable(pm, it) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it: UpdatableApp -> it.label }.thenBy { it.packageName })
    }

    /** [packageName] as installed now, or null when it isn't installed or doesn't update from
     *  GitHub. */
    fun installedApp(context: Context, packageName: String): UpdatableApp? {
        val pm = context.packageManager
        val info = try {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        return toUpdatable(pm, info)
    }

    /** The repository [metaData] declares, if it's a well-formed "owner/name" of [OWNERS]. */
    fun repoOf(metaData: Bundle?): String? {
        val value = metaData?.getString(META_REPO)?.trim() ?: return null
        val match = REPO.matchEntire(value) ?: return null
        return value.takeIf { OWNERS.any { owner -> owner.equals(match.groupValues[1], ignoreCase = true) } }
    }

    private fun toUpdatable(pm: PackageManager, info: PackageInfo): UpdatableApp? {
        val app = info.applicationInfo ?: return null
        val declared = app.metaData?.getString(META_REPO) ?: return null
        val repo = repoOf(app.metaData)
        if (repo == null) {
            Log.w(TAG, "${info.packageName}: ignoring $META_REPO=\"$declared\"")
            return null
        }
        return UpdatableApp(
            packageName = info.packageName,
            label = app.loadLabel(pm).toString(),
            versionCode = info.longVersionCode,
            versionName = info.versionName.orEmpty(),
            repo = repo,
        )
    }

    // ── Checking ────────────────────────────────────────────────────────────────────────────

    /** The repository's releases page, for "more" links. */
    fun releasesUrl(repo: String): String = "https://github.com/$repo/releases"

    /** The latest release's update.json. A plain download, not GitHub's API, so it isn't counted
     *  against the API's rate limit. */
    fun updateJsonUrl(repo: String): String = "https://github.com/$repo/releases/latest/download/update.json"

    /** The latest release of [repo], or null when it has none with an update.json. Blocking.
     *  @throws java.io.IOException without an answer; org.json.JSONException for a broken file. */
    fun latest(repo: String, timeoutMs: Int = TIMEOUT_MS): UpdateInfo? =
        Http.textOrNull(updateJsonUrl(repo), timeoutMs)?.let { UpdateInfo.parse(it) }

    /** Whether [app]'s latest release is newer than what's installed. Blocking. */
    fun check(app: UpdatableApp, timeoutMs: Int = TIMEOUT_MS): CheckResult =
        Checks.resultFor(app.versionCode) { Http.textOrNull(updateJsonUrl(app.repo), timeoutMs) }

    /** [check] for each of [apps], [parallelism] at a time; the results in [apps]' order. Blocking. */
    fun checkAll(apps: List<UpdatableApp>, parallelism: Int = PARALLEL_CHECKS, timeoutMs: Int = TIMEOUT_MS): List<AppCheck> =
        Checks.all(apps, parallelism) { url -> Http.textOrNull(url, timeoutMs) }

    // ── Installing ──────────────────────────────────────────────────────────────────────────

    /** Whether [install] goes through without the user: the caller holds INSTALL_PACKAGES. */
    fun canInstallWithoutUser(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.INSTALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    /** Downloads [info]'s APK for this phone, checks its SHA-256 and size, and installs it over
     *  [app] through a PackageInstaller session. Blocking, until Android answers; never on the main
     *  thread. [progress] (bytes so far, total or -1) runs on the calling thread; [cancelled] is
     *  asked while downloading. */
    fun install(
        context: Context,
        app: UpdatableApp,
        info: UpdateInfo,
        progress: (done: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): InstallOutcome = Installer.install(context.applicationContext, app, info, Build.SUPPORTED_ABIS.toList(), progress, cancelled)
}
