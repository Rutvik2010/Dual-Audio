package app.dualaudio.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdate(val version: String, val apkUrl: String, val sizeBytes: Long)

sealed interface UpdateState {
    data object None : UpdateState
    data class Available(val update: AppUpdate) : UpdateState
    data class Downloading(val update: AppUpdate, val percent: Int) : UpdateState

    /** Downloaded: [confirm] opens Android's own "Update this app?" screen. */
    data class ReadyToInstall(val update: AppUpdate, val confirm: Intent) : UpdateState
    data class Failed(val update: AppUpdate, val message: String) : UpdateState
}

/** True when release [tag] (`v1.10.0`) is a higher version than [current] (`1.9.0`). */
fun isNewerVersion(tag: String, current: String): Boolean {
    fun parts(version: String) = Regex("\\d+(\\.\\d+)*").find(version)?.value.orEmpty()
        .split('.').map { it.toIntOrNull() ?: 0 }
    val a = parts(tag)
    val b = parts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val diff = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
        if (diff != 0) return diff > 0
    }
    return false
}

/**
 * Updates the app from GitHub Releases. The APK is streamed straight into a [PackageInstaller]
 * session, so Android itself rejects it unless it is this app signed with the same key.
 */
object AppUpdater {
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/Rutvik2010/Dual-Audio/releases/latest"
    private const val ACTION_INSTALL_STATUS = "app.dualaudio.INSTALL_STATUS"
    private const val CHECK_INTERVAL_MS = 60 * 60 * 1000L
    private const val TIMEOUT_MS = 15_000

    var state by mutableStateOf<UpdateState>(UpdateState.None)

    private var lastCheckMs = 0L
    private var receiverRegistered = false

    /**
     * Looks for a newer release. Safe to call on every app open: it asks GitHub at most once an
     * hour per app start, and stays silent when offline.
     */
    fun check(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (state != UpdateState.None || (lastCheckMs != 0L && now - lastCheckMs < CHECK_INTERVAL_MS)) return
        lastCheckMs = now
        val app = context.applicationContext
        Thread({
            try {
                val current = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                val update = fetchLatest()
                Log.i("DualAudio", "Update check: installed=$current, latest=${update?.version}")
                if (update != null && isNewerVersion(update.version, current)) {
                    state = UpdateState.Available(update)
                }
            } catch (e: Exception) {
                Log.i("DualAudio", "Update check failed: $e")
                lastCheckMs = 0L
            }
        }, "UpdateCheck").start()
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
    }

    /** The newest published release with an APK attached, or null when there is none. */
    private fun fetchLatest(): AppUpdate? {
        val connection = open(LATEST_RELEASE_URL)
        try {
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            val release = JSONObject(connection.inputStream.bufferedReader().readText())
            val assets = release.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.getString("name").endsWith(".apk", ignoreCase = true)) {
                    return AppUpdate(
                        version = release.getString("tag_name"),
                        apkUrl = asset.getString("browser_download_url"),
                        sizeBytes = asset.getLong("size")
                    )
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** Downloads [update] and hands it to Android, which then asks the user to confirm the install. */
    fun download(context: Context, update: AppUpdate) {
        if (state is UpdateState.Downloading) return
        state = UpdateState.Downloading(update, 0)
        val app = context.applicationContext
        registerStatusReceiver(app)
        Thread({
            val installer = app.packageManager.packageInstaller
            try {
                // Drop half-finished downloads left over from an earlier run.
                installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    setSize(update.sizeBytes)
                }
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    writeApk(session, update)
                    val intent = Intent(ACTION_INSTALL_STATUS).setPackage(app.packageName)
                    // Mutable: the installer adds the status and the confirmation screen to it.
                    val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(
                        PendingIntent.getBroadcast(
                            app, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable
                        ).intentSender
                    )
                }
            } catch (e: Exception) {
                Log.w("DualAudio", "Update download failed", e)
                state = UpdateState.Failed(update, "The download did not finish. Check your internet connection.")
            }
        }, "UpdateDownload").start()
    }

    private fun writeApk(session: PackageInstaller.Session, update: AppUpdate) {
        val connection = open(update.apkUrl)
        try {
            connection.inputStream.use { input ->
                session.openWrite("update.apk", 0, update.sizeBytes).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                        val percent = (total * 100 / update.sizeBytes.coerceAtLeast(1)).toInt().coerceAtMost(100)
                        if ((state as? UpdateState.Downloading)?.percent != percent) {
                            state = UpdateState.Downloading(update, percent)
                        }
                    }
                    if (total != update.sizeBytes) throw IOException("Got $total of ${update.sizeBytes} bytes")
                    session.fsync(output)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun registerStatusReceiver(app: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val update = when (val current = state) {
                    is UpdateState.Downloading -> current.update
                    is UpdateState.ReadyToInstall -> current.update
                    else -> return
                }
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.i("DualAudio", "Update install status=$status $detail")
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                state = when {
                    status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirm != null ->
                        UpdateState.ReadyToInstall(update, confirm)
                    status == PackageInstaller.STATUS_SUCCESS -> UpdateState.None
                    status == PackageInstaller.STATUS_FAILURE_ABORTED ->
                        UpdateState.Failed(update, "The update was not installed.")
                    else -> UpdateState.Failed(update, "Android could not install the update. ${detail.orEmpty()}")
                }
            }
        }
        ContextCompat.registerReceiver(
            app, receiver, IntentFilter(ACTION_INSTALL_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }
}
