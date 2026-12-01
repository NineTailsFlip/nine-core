package io.github.ninetailsflip.update

import android.util.Log
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.json.JSONException

/** The decision behind [NineUpdates.check] and [NineUpdates.checkAll], apart from the network. */
internal object Checks {
    private const val TAG = "NineUpdates"

    /** [fetch] returns update.json's text, or null when there's no such file. */
    fun resultFor(installedVersionCode: Long, fetch: () -> String?): CheckResult = try {
        val info = fetch()?.let { UpdateInfo.parse(it) }
        if (info != null && info.isNewerThan(installedVersionCode)) CheckResult.Available(info) else CheckResult.UpToDate(info)
    } catch (e: JSONException) {
        CheckResult.Failed("not an update.json: ${e.message}")
    } catch (e: Exception) {
        Log.i(TAG, "check failed: $e")
        CheckResult.Failed(e.message ?: e.javaClass.simpleName)
    }

    fun all(apps: List<UpdatableApp>, parallelism: Int, fetch: (String) -> String?): List<AppCheck> {
        if (apps.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(parallelism.coerceIn(1, apps.size))
        try {
            val tasks = apps.map { app ->
                Callable { AppCheck(app, resultFor(app.versionCode) { fetch(NineUpdates.updateJsonUrl(app.repo)) }) }
            }
            return pool.invokeAll(tasks).zip(apps).map { (future, app) ->
                try {
                    future.get()
                } catch (e: Exception) {
                    AppCheck(app, CheckResult.Failed(e.message ?: e.javaClass.simpleName))
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}

/** Plain downloads with timeouts, following GitHub's redirects to its release storage. */
internal object Http {
    private const val USER_AGENT = "NineTailsFlip-updater"
    private const val MAX_TEXT_BYTES = 1L shl 20

    fun open(url: String, timeoutMs: Int): URLConnection = URL(url).openConnection().apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        setRequestProperty("User-Agent", USER_AGENT)
        if (this is HttpURLConnection) instanceFollowRedirects = true
    }

    /** The response's body; throws FileNotFoundException for a 404, IOException for other errors. */
    fun body(connection: URLConnection): InputStream {
        if (connection is HttpURLConnection) {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw FileNotFoundException(connection.url.toString())
            if (code !in 200..299) throw IOException("HTTP $code")
        }
        return connection.getInputStream()
    }

    /** [url]'s text, or null when there's no such file (no release yet, or none with it). */
    fun textOrNull(url: String, timeoutMs: Int): String? {
        val connection = open(url, timeoutMs)
        try {
            val bytes = try {
                body(connection).use { readAtMost(it, MAX_TEXT_BYTES) }
            } catch (_: FileNotFoundException) {
                return null
            }
            return bytes.toString(Charsets.UTF_8)
        } finally {
            (connection as? HttpURLConnection)?.disconnect()
        }
    }

    private fun readAtMost(input: InputStream, limit: Long): ByteArray {
        val bytes = input.readNBytes((limit + 1).toInt())
        if (bytes.size > limit) throw IOException("response larger than $limit bytes")
        return bytes
    }
}
