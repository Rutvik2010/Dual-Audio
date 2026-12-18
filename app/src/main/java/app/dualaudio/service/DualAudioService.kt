package app.dualaudio.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import app.dualaudio.MainActivity
import app.dualaudio.audio.DualOutputDispatcher
import app.dualaudio.audio.LocalAudioPlayer
import app.dualaudio.audio.OnAudioChunkCapturedListener
import app.dualaudio.audio.OnBridgeReceiverListener
import app.dualaudio.audio.OutputDevices
import app.dualaudio.audio.PlaybackCaptureEngine
import app.dualaudio.audio.WifiAudioBridgeClient
import app.dualaudio.audio.WifiAudioBridgeServer
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.AudioCaptureStateCodec
import app.dualaudio.data.CaptureMode
import app.dualaudio.data.MirrorRoute
import app.dualaudio.data.SettingsPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Foreground service that owns the whole audio pipeline so playback keeps running while the app is
 * in the background or the screen is off.
 *
 * Background-safety checklist implemented here:
 *  - Foreground service with the correct `mediaProjection` / `mediaPlayback` types, started
 *    *before* `getMediaProjection()` (required on Android 14+).
 *  - Partial wake lock for the whole session so the CPU is not suspended.
 *  - `START_STICKY` + persisted local-file session so playback resumes if the process is killed.
 *  - `stopWithTask=false` + `onTaskRemoved` so swiping the app away does not stop the audio.
 *  - A watchdog that re-opens the AudioRecord if the system tears it down mid-session.
 */
class DualAudioService : Service(), OnAudioChunkCapturedListener {

    private var mediaProjection: MediaProjection? = null
    private var captureEngine: PlaybackCaptureEngine? = null
    private var localPlayer: LocalAudioPlayer? = null
    // Swapped on the main thread while the audio thread reads it.
    @Volatile
    private var dualOutputDispatcher: DualOutputDispatcher? = null
    private var wifiBridgeServer: WifiAudioBridgeServer? = null
    private var bridgeReceiverClient: WifiAudioBridgeClient? = null
    private var receiverChunkCounter = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var chunkCounter = 0
    private var currentWiredDelayMs = SettingsPreferences.DEFAULT_WIRED_DELAY_MS
    private var currentWiredVolumePercent = SettingsPreferences.DEFAULT_WIRED_VOLUME_PERCENT
    private var currentThirdVolumePercent = 100

    private var sessionMode = CaptureMode.IDLE
    private var foregroundStarted = false
    private var mediaSession: MediaSession? = null
    private var localFileName: String? = null
    private var lastSavedLocalPosMs = -1L
    private var lastNotifiedLocalPaused: Boolean? = null
    private var lastMediaDurationMs = -1L
    private var currentNotificationSubtitle = "Playing"
    private var currentFgsType = 0
    private var activeRoute = MirrorRoute.BLUETOOTH_ONLY
    private var activeStatusLabel = "Playing"
    private var activeDevice1Id: Int? = null
    private var activeDevice2Id: Int? = null
    private var activeDevice3Id: Int? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var initialDeviceCallbackPending = false
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null

    @Volatile
    private var pausedForCall = false

    /** True when the call, not the user, paused the local file, so it should resume afterwards. */
    private var resumeLocalAfterCall = false

    /** The music app plays Wired itself and we only feed Bluetooth, so Wired cannot be held back. */
    private var wiredPlaysNatively = false

    @Volatile
    private var wiredIsSecondOutput = false

    @Volatile
    private var lastAudibleElapsedMs = 0L

    private var silenceHintShown = false

    private val routeRefreshRunnable = Runnable { refreshAudioRoutesIfNeeded() }

    @Volatile
    private var lastChunkElapsedMs = 0L

    private var restartInProgress = false

    @Volatile
    private var restartAttempts = 0

    /** Earliest time (elapsed realtime) at which another recovery attempt may run. */
    @Volatile
    private var nextRecoveryAtMs = 0L

    /**
     * Incremented every time a projection session is created or torn down. A callback whose
     * generation is stale is ignored, so a late `onStop()` from an old session can never kill a
     * freshly started one.
     */
    private var projectionGeneration = 0
    private var projectionCallback: MediaProjection.Callback? = null

    private fun createProjectionCallback(generation: Int) = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            if (generation != projectionGeneration) {
                Log.i("DualAudio", "Ignoring stale MediaProjection.onStop (generation $generation)")
                return
            }
            Log.w("DualAudio", "MediaProjection was stopped by Android or the user.")
            finishSession(
                status = "Capture stopped",
                error = "Android stopped sharing the sound. Tap Start to carry on."
            )
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            super.onCapturedContentVisibilityChanged(isVisible)
            Log.i("DualAudio", "MediaProjection.Callback.onCapturedContentVisibilityChanged: isVisible=$isVisible")
        }
    }

    /**
     * Detects a silently-dead capture session (the usual symptom when the screen turns off and the
     * OEM's audio HAL drops the playback-capture input) and re-opens the AudioRecord.
     */
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (sessionMode != CaptureMode.IDLE) {
                val am = getSystemService(AudioManager::class.java)
                if (am != null) {
                    handleAudioModeChanged(am.mode)
                }
            }
            if (sessionMode == CaptureMode.SYSTEM_CAPTURE) {
                val now = SystemClock.elapsedRealtime()
                val last = lastChunkElapsedMs
                if (last > 0L && now - last > STALL_TIMEOUT_MS) {
                    attemptCaptureRecovery()
                } else if (!pausedForCall &&
                    !silenceHintShown &&
                    lastAudibleElapsedMs > 0L &&
                    now - lastAudibleElapsedMs > SILENCE_HINT_TIMEOUT_MS
                ) {
                    silenceHintShown = true
                    updateState {
                        it.copy(statusMessage = AudioCaptureState.STATUS_SILENT)
                    }
                }
            }
            if (sessionMode != CaptureMode.IDLE) {
                // The wake lock has a finite timeout; re-arm it so very long sessions (and sessions
                // that outlive the 12h cap) never let the CPU suspend mid-playback.
                if (wakeLock?.isHeld != true) {
                    Log.w("DualAudio", "Wake lock is no longer held; re-acquiring")
                    acquireWakeLock()
                }
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
            }
        }
    }

    private val sleepRunnable = Runnable {
        Log.i("DualAudio", "Sleep timer ended the session")
        pauseOtherApps()
        finishSession("Sleep timer ended", null)
    }

    private fun setSleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepRunnable)
        if (minutes <= 0 || sessionMode == CaptureMode.IDLE) {
            updateState { it.copy(sleepAtMs = null) }
            return
        }
        val delayMs = minutes * 60_000L
        // The session holds a wake lock, so this fires on time with the screen off.
        mainHandler.postDelayed(sleepRunnable, delayMs)
        updateState { it.copy(sleepAtMs = SystemClock.elapsedRealtime() + delayMs) }
    }

    /** Taking audio focus for good makes the music app pause; otherwise it plays on after we stop. */
    private fun pauseOtherApps() {
        val am = getSystemService(AudioManager::class.java) ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).build()
        am.requestAudioFocus(request)
        am.abandonAudioFocusRequest(request)
    }

    private val connectedClients = CopyOnWriteArraySet<Messenger>()

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_REGISTER_CLIENT -> {
                    msg.replyTo?.let { client ->
                        connectedClients.add(client)
                        sendStateToClient(client, _captureState.value)
                    }
                }

                MSG_UNREGISTER_CLIENT -> {
                    msg.replyTo?.let { connectedClients.remove(it) }
                }

                MSG_SET_WIRED_DELAY -> setWiredDelay(msg.arg1)
                MSG_SET_WIRED_VOLUME -> setWiredVolume(msg.arg1)
                MSG_SET_THIRD_VOLUME -> setThirdVolume(msg.arg1)
                MSG_SET_BT_VOLUME -> updateState { it.copy(bluetoothVolumePercent = msg.arg1) }
                MSG_SET_BT_MAIN_STATUS -> updateState { it.copy(isBluetoothMain = msg.arg1 != 0) }
                MSG_STOP_SESSION -> finishSession("Stopped", null)
                MSG_SET_SLEEP_TIMER -> setSleepTimer(msg.arg1)
                MSG_TOGGLE_PAUSE -> toggleLocalFilePause()
                MSG_SEEK_TO -> {
                    val targetMs = msg.data?.getLong(EXTRA_SEEK_MS, 0L) ?: 0L
                    seekLocalFileTo(targetMs)
                }
                else -> super.handleMessage(msg)
            }
        }
    }

    private val serviceMessenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder = serviceMessenger.binder

    private fun updateState(transform: (AudioCaptureState) -> AudioCaptureState) {
        val next = _captureState.updateAndGet(transform)
        if (connectedClients.isEmpty()) return
        for (client in connectedClients) {
            sendStateToClient(client, next)
        }
    }

    private fun sendStateToClient(client: Messenger, state: AudioCaptureState) {
        val msg = Message.obtain(null, MSG_STATE_UPDATE).apply {
            data = AudioCaptureStateCodec.toBundle(state)
        }
        try {
            client.send(msg)
        } catch (_: RemoteException) {
            connectedClients.remove(client)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        currentWiredDelayMs = SettingsPreferences.getWiredDelayMs(this)
        currentWiredVolumePercent = SettingsPreferences.getWiredVolumePercent(this)
        updateState {
            it.copy(
                wiredDelayMs = currentWiredDelayMs,
                wiredVolumePercent = currentWiredVolumePercent,
                mirrorRoute = SettingsPreferences.getMirrorRoute(this)
            )
        }
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_WIRED_DELAY -> {
                val delayMs = intent.getIntExtra(EXTRA_DELAY_MS, currentWiredDelayMs)
                setWiredDelay(delayMs)
            }

            ACTION_SET_WIRED_VOLUME -> {
                val volumePercent = intent.getIntExtra(EXTRA_VOLUME_PERCENT, currentWiredVolumePercent)
                setWiredVolume(volumePercent)
            }

            ACTION_START_SYSTEM_CAPTURE -> {
                applyStartAudioExtras(intent)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                Log.i("DualAudio", "onStartCommand ACTION_START_SYSTEM_CAPTURE resultCode=$resultCode")
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val mirrorRouteName = intent.getStringExtra(EXTRA_MIRROR_ROUTE) ?: MirrorRoute.BLUETOOTH_ONLY.name
                val mirrorRoute = try {
                    MirrorRoute.valueOf(mirrorRouteName)
                } catch (_: Exception) {
                    MirrorRoute.BLUETOOTH_ONLY
                }

                if (resultCode != 0 && resultData != null) {
                    val subtitle = when (mirrorRoute) {
                        MirrorRoute.BLUETOOTH_ONLY -> "Playing to both headphones"
                        MirrorRoute.WIRED_ONLY -> "Playing to both headphones"
                        MirrorRoute.BOTH_OUTPUTS -> "Playing to both headphones"
                        MirrorRoute.DUAL_BLUETOOTH -> "Playing to both headphones"
                        MirrorRoute.TRIPLE_OUTPUT -> "Playing to all three headphones"
                        MirrorRoute.WIFI_BRIDGE -> "Sharing with another phone"
                    }
                    val started = startForegroundServiceWithNotification(
                        contentSubtitle = subtitle,
                        fgsType = mediaProjectionFgsType()
                    )
                    if (started) {
                        initSystemCapture(resultCode, resultData, mirrorRoute)
                    }
                } else {
                    Log.w("DualAudio", "No MediaProjection token received; stopping service.")
                    startForegroundServiceWithNotification(
                        contentSubtitle = "Capture cancelled",
                        fgsType = playbackFgsType()
                    )
                    finishSession(
                        status = "Capture permission missing",
                        error = "Android didn't give permission to share the sound. Tap Start to try again."
                    )
                }
            }

            ACTION_START_LOCAL_FILE -> {
                applyStartAudioExtras(intent)
                val fileUriString = intent.getStringExtra(EXTRA_FILE_URI)
                val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "Audio file"
                val routeName = intent.getStringExtra(EXTRA_MIRROR_ROUTE) ?: MirrorRoute.BOTH_OUTPUTS.name
                val localRoute = try {
                    MirrorRoute.valueOf(routeName)
                } catch (_: Exception) {
                    MirrorRoute.BOTH_OUTPUTS
                }
                if (fileUriString != null) {
                    val started = startForegroundServiceWithNotification(
                        contentSubtitle = "Playing: $fileName",
                        fgsType = playbackFgsType()
                    )
                    if (started) {
                        initLocalFilePlayback(Uri.parse(fileUriString), fileName, localRoute)
                    }
                } else {
                    Log.w("DualAudio", "No file URI received; stopping service.")
                    finishSession("Stopped", null)
                }
            }

            ACTION_START_WIFI_RECEIVER -> {
                val url = intent.getStringExtra(EXTRA_BRIDGE_URL).orEmpty().trim()
                val shownUrl = url.substringBefore("/?pin=")
                if (url.isNotEmpty()) {
                    val started = startForegroundServiceWithNotification(
                        contentSubtitle = "Joining: $shownUrl",
                        fgsType = playbackFgsType()
                    )
                    if (started) {
                        initWifiReceiver(url, shownUrl)
                    }
                } else {
                    finishSession("Stopped", "Enter the link from the other phone first.")
                }
            }

            ACTION_STOP -> {
                Log.i("DualAudio", "onStartCommand ACTION_STOP")
                finishSession("Stopped", null)
            }

            ACTION_TOGGLE_PAUSE -> {
                toggleLocalFilePause()
            }

            ACTION_SEEK_TO -> {
                val targetMs = intent.getLongExtra(EXTRA_SEEK_MS, 0L)
                seekLocalFileTo(targetMs)
            }

            null -> {
                // The system restarted the service after killing the process. A MediaProjection
                // token cannot be recovered without a new consent dialog, but local-file playback
                // can be resumed transparently.
                if (sessionMode != CaptureMode.IDLE) {
                    // A session is already live; a duplicate restart intent must not disturb it.
                    Log.i("DualAudio", "Ignoring null restart intent while a session is active")
                    return START_STICKY
                }
                Log.i("DualAudio", "Service restarted with null intent; checking for resumable session")
                val last = SettingsPreferences.getLastLocalFile(this)
                if (last != null) {
                    val (uriString, fileName, savedRoute) = last
                    val savedPosMs = SettingsPreferences.getLastLocalPositionMs(this)
                    val started = startForegroundServiceWithNotification(
                        contentSubtitle = "Resuming: $fileName",
                        fgsType = playbackFgsType()
                    )
                    if (started) {
                        initLocalFilePlayback(
                            Uri.parse(uriString),
                            fileName,
                            savedRoute,
                            initialPositionMs = savedPosMs
                        )
                    }
                } else {
                    // Nothing to resume. A sticky restart of a former foreground service must still
                    // enter the foreground state promptly; otherwise Android can kill the process
                    // with "Context.startForegroundService() did not then call Service.startForeground()".
                    startForegroundServiceWithNotification(
                        contentSubtitle = "No active session",
                        fgsType = playbackFgsType()
                    )
                    finishSession(status = "Stopped", error = null)
                }
            }
        }
        return START_STICKY
    }

    /**
     * Called when the user swipes the app out of recents. The service deliberately keeps running:
     * `android:stopWithTask="false"` plus a foreground notification means audio is not interrupted.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i("DualAudio", "onTaskRemoved: keeping playback alive in the background (mode=$sessionMode)")
        if (sessionMode != CaptureMode.IDLE) {
            // Re-assert foreground state so OEM task managers keep the audio pipeline alive.
            startForegroundServiceWithNotification(
                contentSubtitle = currentNotificationSubtitle,
                fgsType = currentFgsType.takeIf { it != 0 } ?: playbackFgsType()
            )
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun applyStartAudioExtras(intent: Intent) {
        if (intent.hasExtra(EXTRA_DELAY_MS)) {
            currentWiredDelayMs = intent.getIntExtra(EXTRA_DELAY_MS, currentWiredDelayMs)
        }
        if (intent.hasExtra(EXTRA_VOLUME_PERCENT)) {
            currentWiredVolumePercent = intent.getIntExtra(EXTRA_VOLUME_PERCENT, currentWiredVolumePercent)
        }
        if (intent.hasExtra(EXTRA_THIRD_VOLUME_PERCENT)) {
            currentThirdVolumePercent = intent.getIntExtra(EXTRA_THIRD_VOLUME_PERCENT, currentThirdVolumePercent)
        }
        if (intent.hasExtra(EXTRA_BT_VOLUME_PERCENT)) {
            val btVol = intent.getIntExtra(EXTRA_BT_VOLUME_PERCENT, _captureState.value.bluetoothVolumePercent)
            updateState { it.copy(bluetoothVolumePercent = btVol) }
        }
    }

    fun setWiredDelay(delayMs: Int) {
        currentWiredDelayMs = delayMs
        dualOutputDispatcher?.setWiredDelay(dispatcherDelayMs())
        updateState { it.copy(wiredDelayMs = delayMs) }
    }

    // Delaying Bluetooth when Wired is already ahead would only push the two further apart.
    private fun dispatcherDelayMs(): Int = if (wiredPlaysNatively) 0 else currentWiredDelayMs

    fun setWiredVolume(volumePercent: Int) {
        currentWiredVolumePercent = volumePercent
        dualOutputDispatcher?.setWiredVolume(volumePercent)
        updateState { it.copy(wiredVolumePercent = volumePercent) }
    }

    fun setThirdVolume(volumePercent: Int) {
        currentThirdVolumePercent = volumePercent
        dualOutputDispatcher?.setThirdVolume(volumePercent)
        updateState { it.copy(thirdVolumePercent = volumePercent) }
    }

    private fun mediaProjectionFgsType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
    }

    private fun playbackFgsType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
    }

    private fun startForegroundServiceWithNotification(contentSubtitle: String, fgsType: Int): Boolean {
        currentNotificationSubtitle = contentSubtitle
        currentFgsType = fgsType
        val notification = buildForegroundNotification(contentSubtitle)
        Log.i("DualAudio", "startForegroundServiceWithNotification fgsType=$fgsType")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fgsType != 0) {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
            return true
        } catch (e: Exception) {
            Log.e("DualAudio", "startForeground failed", e)
            updateState {
                it.copy(
                    isRunning = false,
                    errorMessage = "Android didn't let Dual Audio start: ${e.message}"
                )
            }
            stopSelf()
            return false
        }
    }

    private fun initSystemCapture(resultCode: Int, resultData: Intent, mirrorRoute: MirrorRoute) {
        Log.i("DualAudio", "initSystemCapture mirrorRoute=$mirrorRoute")
        stopAudioSession(status = "Starting…")

        val mpManager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            mpManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e("DualAudio", "Failed to getMediaProjection", e)
            null
        }

        if (projection == null) {
            Log.e("DualAudio", "MediaProjection is null!")
            finishSession(
                status = "Capture failed",
                error = "Android couldn't share the sound. Tap Start to try again."
            )
            return
        }

        Log.i("DualAudio", "Registering projectionCallback...")
        // Android 14+ explicitly requires registering a callback before start
        projectionGeneration++
        val callback = createProjectionCallback(projectionGeneration)
        projectionCallback = callback
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        mediaProjection = projection

        acquireWakeLock()
        startDualOutputDispatcher(mirrorRoute)

        val engine = PlaybackCaptureEngine(projection, this)
        captureEngine = engine
        engine.start()
        if (!engine.isRecording) {
            finishSession(
                status = "Capture failed",
                error = _captureState.value.errorMessage ?: "Dual Audio couldn't pick up the sound. Tap Start to try again."
            )
            return
        }
        Log.i("DualAudio", "PlaybackCaptureEngine started!")

        val statusText = currentNotificationSubtitle

        sessionMode = CaptureMode.SYSTEM_CAPTURE
        activeRoute = mirrorRoute
        activeStatusLabel = statusText
        lastAudibleElapsedMs = SystemClock.elapsedRealtime()
        silenceHintShown = false
        pausedForCall = false
        registerRuntimeWatchers()
        startMediaSession("Dual Audio", statusText)
        // Re-post notification now that MediaSession is active so MediaStyle attaches the token.
        startForegroundServiceWithNotification(currentNotificationSubtitle, currentFgsType)
        lastChunkElapsedMs = SystemClock.elapsedRealtime()
        restartAttempts = 0
        restartInProgress = false
        nextRecoveryAtMs = 0L
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)

        updateState {
            it.copy(
                mode = CaptureMode.SYSTEM_CAPTURE,
                isRunning = true,
                mirrorRoute = mirrorRoute,
                wiredDelayMs = currentWiredDelayMs,
                wiredVolumePercent = currentWiredVolumePercent,
                statusMessage = statusText,
                errorMessage = null
            )
        }
    }

    private fun initLocalFilePlayback(
        uri: Uri,
        fileName: String,
        requestedRoute: MirrorRoute = MirrorRoute.BOTH_OUTPUTS,
        initialPositionMs: Long = 0L
    ) {
        stopAudioSession(status = "Starting…")

        val effectiveRoute = when (requestedRoute) {
            MirrorRoute.DUAL_BLUETOOTH,
            MirrorRoute.TRIPLE_OUTPUT,
            MirrorRoute.WIFI_BRIDGE -> requestedRoute
            else -> MirrorRoute.BOTH_OUTPUTS
        }

        acquireWakeLock()
        startDualOutputDispatcher(effectiveRoute, isLocalFile = true)

        sessionMode = CaptureMode.LOCAL_FILE
        activeRoute = effectiveRoute
        localFileName = fileName
        lastSavedLocalPosMs = initialPositionMs
        lastNotifiedLocalPaused = false
        lastMediaDurationMs = -1L
        activeStatusLabel = "Playing $fileName"
        lastAudibleElapsedMs = SystemClock.elapsedRealtime()
        silenceHintShown = false
        pausedForCall = false
        SettingsPreferences.saveLastLocalFile(this, uri.toString(), fileName, effectiveRoute)
        if (initialPositionMs > 0L) {
            SettingsPreferences.saveLastLocalPositionMs(this, initialPositionMs)
        }
        startMediaSession(fileName, "Dual Audio")
        startForegroundServiceWithNotification(currentNotificationSubtitle, currentFgsType)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)

        val player = LocalAudioPlayer(this, uri, this, initialPositionMs = initialPositionMs)
        localPlayer = player

        updateState {
            it.copy(
                mode = CaptureMode.LOCAL_FILE,
                isRunning = true,
                mirrorRoute = effectiveRoute,
                wiredDelayMs = currentWiredDelayMs,
                wiredVolumePercent = currentWiredVolumePercent,
                thirdVolumePercent = currentThirdVolumePercent,
                selectedLocalFileName = fileName,
                localDurationMs = 0L,
                localPositionMs = initialPositionMs,
                isLocalPaused = false,
                statusMessage = "Playing $fileName",
                errorMessage = null
            )
        }

        // Last, so a file that fails at once or a call already in progress is not overwritten above.
        player.start()
        registerRuntimeWatchers()
    }

    private fun initWifiReceiver(url: String, shownUrl: String) {
        stopAudioSession(status = "Connecting…")
        acquireWakeLock()

        sessionMode = CaptureMode.WIFI_RECEIVER
        receiverChunkCounter = 0
        activeStatusLabel = "Listening to $shownUrl"
        pausedForCall = false
        startMediaSession("Listening to another phone", shownUrl)
        startForegroundServiceWithNotification("Connecting: $shownUrl", currentFgsType)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)

        updateState {
            it.copy(
                mode = CaptureMode.WIFI_RECEIVER,
                isRunning = true,
                bridgeUrl = shownUrl,
                bridgeClientCount = 0,
                statusMessage = "Connecting to $shownUrl…",
                errorMessage = null
            )
        }

        val client = WifiAudioBridgeClient(
            rawUrl = url,
            listener = object : OnBridgeReceiverListener {
                override fun onBridgeConnected(displayUrl: String) {
                    mainHandler.post {
                        if (sessionMode != CaptureMode.WIFI_RECEIVER) return@post
                        activeStatusLabel = "Listening to $displayUrl"
                        currentNotificationSubtitle = "Listening: $displayUrl"
                        if (foregroundStarted && !pausedForCall) {
                            val nm = getSystemService(NotificationManager::class.java)
                            nm?.notify(NOTIFICATION_ID, buildForegroundNotification(currentNotificationSubtitle))
                        }
                        updateState {
                            it.copy(
                                bridgeUrl = displayUrl,
                                statusMessage = if (pausedForCall) it.statusMessage else activeStatusLabel,
                                errorMessage = null
                            )
                        }
                    }
                }

                override fun onBridgePcm(bytesWritten: Int, peakAmplitude: Float) {
                    lastChunkElapsedMs = SystemClock.elapsedRealtime()
                    receiverChunkCounter++
                    if (receiverChunkCounter % 20 == 0) {
                        updateState { current ->
                            current.copy(
                                totalBytesProcessed = current.totalBytesProcessed + (bytesWritten.toLong() * 20),
                                peakAmplitude = peakAmplitude
                            )
                        }
                    }
                }

                override fun onBridgeDisconnected(reason: String?) {
                    mainHandler.post {
                        if (sessionMode == CaptureMode.WIFI_RECEIVER) {
                            finishSession(
                                status = "Disconnected",
                                error = reason
                            )
                        }
                    }
                }
            }
        )
        bridgeReceiverClient = client
        client.start()
        registerRuntimeWatchers()
    }

    private fun startDualOutputDispatcher(mirrorRoute: MirrorRoute, isLocalFile: Boolean = false) {
        val am = getSystemService(AudioManager::class.java)
        val devices = OutputDevices.list(am)
        wiredPlaysNatively = false
        wiredIsSecondOutput = false

        if (mirrorRoute == MirrorRoute.TRIPLE_OUTPUT) {
            val triple = OutputDevices.resolveTripleOutputs(am, devices)
            val activeSysId = if (isLocalFile) null else triple.activeSystemDevice?.id

            val dispatcher = DualOutputDispatcher(
                context = this,
                device1 = triple.wired?.info,
                device2 = triple.bluetooth1?.info,
                device3 = triple.bluetooth2?.info,
                mirrorRoute = MirrorRoute.TRIPLE_OUTPUT,
                initialDelayMs = currentWiredDelayMs,
                initialVolume1Percent = currentWiredVolumePercent,
                // Bluetooth 1 already follows the system media volume; scaling it here would apply it twice.
                initialVolume2Percent = 100,
                initialVolume3Percent = currentThirdVolumePercent,
                activeSystemDeviceId = activeSysId,
                forceAllTracks = isLocalFile
            )
            dispatcher.start()
            dualOutputDispatcher = dispatcher
            activeDevice1Id = triple.wired?.id
            activeDevice2Id = triple.bluetooth1?.id
            activeDevice3Id = triple.bluetooth2?.id

            updateState {
                it.copy(
                    mirrorRoute = MirrorRoute.TRIPLE_OUTPUT,
                    wiredDeviceId = triple.wired?.id,
                    bluetoothDeviceId = triple.bluetooth1?.id,
                    secondBluetoothDeviceId = triple.bluetooth2?.id,
                    primaryDeviceName = cleanDeviceName(triple.wired, "Wired Output"),
                    mirroredDeviceName = cleanDeviceName(triple.bluetooth1, "Bluetooth 1"),
                    secondBluetoothDeviceName = cleanDeviceName(triple.bluetooth2, "Bluetooth 2"),
                    isBluetoothMain = OutputDevices.isBluetoothMainOutput(am)
                )
            }
            return
        }

        // Dynamically resolve real-time active roles at mirror start: (Main Device, Mirrored Device)
        if (mirrorRoute == MirrorRoute.WIFI_BRIDGE) {
            val activeDev = OutputDevices.getActiveMediaOutputDevice(am, devices)
            val bridge = wifiBridgeServer ?: WifiAudioBridgeServer(
                onClientCountChanged = { count ->
                    mainHandler.post {
                        updateState { it.copy(bridgeClientCount = count) }
                    }
                }
            ).also { wifiBridgeServer = it }
            val bridgeUrl = bridge.start()

            val dispatcher = DualOutputDispatcher(
                context = this,
                device1 = activeDev?.info,
                device2 = null,
                mirrorRoute = MirrorRoute.WIFI_BRIDGE,
                initialDelayMs = currentWiredDelayMs,
                initialVolume1Percent = 100,
                initialVolume2Percent = currentWiredVolumePercent,
                forceAllTracks = isLocalFile,
                wifiBridge = bridge
            )
            dispatcher.start()
            dualOutputDispatcher = dispatcher
            activeDevice1Id = activeDev?.id
            activeDevice2Id = null
            activeDevice3Id = null

            val hostName = cleanDeviceName(activeDev, "Host Audio")
            updateState {
                it.copy(
                    mirrorRoute = mirrorRoute,
                    wiredDeviceId = if (activeDev?.kind == app.dualaudio.audio.OutputKind.WIRED) activeDev.id else null,
                    bluetoothDeviceId = if (activeDev?.kind == app.dualaudio.audio.OutputKind.BLUETOOTH) activeDev.id else null,
                    secondBluetoothDeviceId = null,
                    primaryDeviceName = hostName,
                    mirroredDeviceName = "Another phone",
                    secondBluetoothDeviceName = null,
                    bridgeUrl = bridgeUrl,
                    bridgeClientCount = bridge.clientCount(),
                    isBluetoothMain = OutputDevices.isBluetoothMainOutput(am)
                )
            }
            return
        }

        val roles = OutputDevices.resolveActiveRoles(am, devices, mirrorRoute)
        val mainDev = roles.first
        val mirrorDev = roles.second
        wiredPlaysNatively = !isLocalFile && mirrorRoute != MirrorRoute.BOTH_OUTPUTS &&
            mainDev?.kind == app.dualaudio.audio.OutputKind.WIRED
        wiredIsSecondOutput = mirrorDev?.kind == app.dualaudio.audio.OutputKind.WIRED

        val dispatcher = DualOutputDispatcher(
            context = this,
            device1 = mainDev?.info,
            device2 = mirrorDev?.info,
            mirrorRoute = mirrorRoute,
            initialDelayMs = dispatcherDelayMs(),
            // The app fader drives the second output; the first follows the system media volume.
            initialVolume1Percent = if (mirrorDev != null) 100 else currentWiredVolumePercent,
            initialVolume2Percent = currentWiredVolumePercent,
            forceAllTracks = isLocalFile
        )
        dispatcher.start()
        dualOutputDispatcher = dispatcher
        activeDevice1Id = mainDev?.id
        activeDevice2Id = mirrorDev?.id
        activeDevice3Id = null

        val mainCleanName = cleanDeviceName(mainDev, "Main Audio")
        val mirrorCleanName = cleanDeviceName(mirrorDev, "Mirrored Stream")

        updateState {
            it.copy(
                mirrorRoute = mirrorRoute,
                wiredDeviceId = if (mainDev?.kind == app.dualaudio.audio.OutputKind.WIRED) mainDev.id else mirrorDev?.id,
                bluetoothDeviceId = if (mainDev?.kind == app.dualaudio.audio.OutputKind.BLUETOOTH) mainDev.id else mirrorDev?.id,
                secondBluetoothDeviceId = null,
                primaryDeviceName = mainCleanName,
                mirroredDeviceName = mirrorCleanName,
                secondBluetoothDeviceName = null,
                isBluetoothMain = OutputDevices.isBluetoothMainOutput(am)
            )
        }
    }

    private fun cleanDeviceName(dev: app.dualaudio.audio.OutputDevice?, fallback: String): String {
        return dev?.let {
            if (it.productName.isNotBlank() && it.productName != "Default Audio Device") it.productName.trim()
            else it.typeName
        } ?: fallback
    }

    /** Stops the audio pipeline and resets the observable state. */
    private fun stopAudioSession(status: String = "Stopped", error: String? = null) {
        Log.i("DualAudio", "stopAudioSession called (status=$status, error=$error)")
        sessionMode = CaptureMode.IDLE
        pausedForCall = false
        resumeLocalAfterCall = false
        silenceHintShown = false
        activeDevice1Id = null
        activeDevice2Id = null
        activeDevice3Id = null
        unregisterRuntimeWatchers()
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(sleepRunnable)
        restartInProgress = false
        restartAttempts = 0
        nextRecoveryAtMs = 0L

        // Invalidate any in-flight MediaProjection callback before we tear the session down.
        projectionGeneration++

        captureEngine?.stop()
        captureEngine = null

        localPlayer?.stop()
        localPlayer = null

        dualOutputDispatcher?.stop()
        dualOutputDispatcher = null

        wifiBridgeServer?.stop()
        wifiBridgeServer = null

        bridgeReceiverClient?.stop()
        bridgeReceiverClient = null

        mediaProjection?.let { projection ->
            projectionCallback?.let { callback ->
                try {
                    projection.unregisterCallback(callback)
                } catch (_: Exception) {
                }
            }
            try {
                projection.stop()
            } catch (_: Exception) {
            }
        }
        projectionCallback = null
        mediaProjection = null

        releaseWakeLock()
        releaseMediaSession()
        SettingsPreferences.clearLastLocalFile(this)
        localFileName = null
        lastSavedLocalPosMs = -1L
        lastNotifiedLocalPaused = null
        lastMediaDurationMs = -1L

        updateState {
            it.copy(
                mode = CaptureMode.IDLE,
                isRunning = false,
                peakAmplitude = 0f,
                wiredTelemetry = null,
                bluetoothTelemetry = null,
                thirdTelemetry = null,
                primaryDeviceName = null,
                mirroredDeviceName = null,
                secondBluetoothDeviceName = null,
                secondBluetoothDeviceId = null,
                selectedLocalFileName = null,
                localDurationMs = 0L,
                localPositionMs = 0L,
                isLocalPaused = false,
                bridgeUrl = null,
                bridgeClientCount = 0,
                statusMessage = status,
                errorMessage = error,
                sleepAtMs = null
            )
        }
    }

    /** Ends the whole session (pipeline + foreground notification + service). */
    private fun finishSession(status: String, error: String?) {
        stopAudioSession(status = status, error = error)
        if (foregroundStarted) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun attemptCaptureRecovery() {
        if (restartInProgress) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextRecoveryAtMs) return

        val engine = captureEngine
        if (engine == null) {
            finishSession("Stopped", "Android stopped sharing the sound. Tap Start to carry on.")
            return
        }

        restartInProgress = true
        restartAttempts++
        // Exponential backoff (8s, 16s, 32s, then capped at 60s) so a device that never delivers
        // audio is not hammered, while a one-off HAL glitch still recovers quickly.
        val shift = (restartAttempts - 1).coerceIn(0, 3)
        val backoffMs = (RECOVERY_BACKOFF_BASE_MS shl shift).coerceAtMost(RECOVERY_BACKOFF_MAX_MS)
        nextRecoveryAtMs = now + backoffMs

        Log.w(
            "DualAudio",
            "Watchdog: no audio for ${STALL_TIMEOUT_MS}ms — reopening AudioRecord " +
                "(attempt $restartAttempts)"
        )
        updateState {
            it.copy(statusMessage = "Getting the sound back…")
        }

        Thread({
            val recovered = try {
                engine.restart()
            } catch (e: Exception) {
                Log.e("DualAudio", "Capture recovery failed", e)
                false
            }
            mainHandler.post {
                restartInProgress = false

                if (captureEngine !== engine) {
                    // The session ended while we were recovering: never leave a zombie AudioRecord.
                    if (recovered) engine.stop()
                    return@post
                }

                if (recovered) {
                    lastChunkElapsedMs = SystemClock.elapsedRealtime()
                    updateState {
                        it.copy(statusMessage = activeStatusLabel, errorMessage = null)
                    }
                } else {
                    updateState {
                        it.copy(
                            statusMessage = activeStatusLabel,
                            errorMessage = "The sound keeps cutting out. Tap Stop, then Start again."
                        )
                    }
                }
            }
        }, "DualAudioCaptureRecovery").start()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "DualAudio::StreamingWakeLock"
            )?.apply {
                setReferenceCounted(false)
                acquire(MAX_SESSION_MS)
            }
        } catch (e: Exception) {
            Log.e("DualAudio", "Could not acquire wake lock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                }
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun registerRuntimeWatchers() {
        unregisterRuntimeWatchers()
        val am = getSystemService(AudioManager::class.java) ?: return

        initialDeviceCallbackPending = true
        val devCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (initialDeviceCallbackPending) {
                    initialDeviceCallbackPending = false
                    return
                }
                scheduleRouteRefresh()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                scheduleRouteRefresh()
            }
        }
        audioDeviceCallback = devCallback
        am.registerAudioDeviceCallback(devCallback, mainHandler)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = AudioManager.OnModeChangedListener { mode ->
                handleAudioModeChanged(mode)
            }
            modeChangedListener = modeListener
            am.addOnModeChangedListener(mainExecutor, modeListener)
        }
        handleAudioModeChanged(am.mode)
    }

    private fun unregisterRuntimeWatchers() {
        mainHandler.removeCallbacks(routeRefreshRunnable)
        val am = getSystemService(AudioManager::class.java) ?: return
        audioDeviceCallback?.let { cb ->
            try {
                am.unregisterAudioDeviceCallback(cb)
            } catch (_: Exception) {
            }
        }
        audioDeviceCallback = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeChangedListener?.let { listener ->
                try {
                    am.removeOnModeChangedListener(listener)
                } catch (_: Exception) {
                }
            }
        }
        modeChangedListener = null
    }

    private fun scheduleRouteRefresh() {
        // A receiver has no dispatcher to re-route; Android moves its single track by itself.
        if (sessionMode == CaptureMode.IDLE || sessionMode == CaptureMode.WIFI_RECEIVER) return
        mainHandler.removeCallbacks(routeRefreshRunnable)
        mainHandler.postDelayed(routeRefreshRunnable, ROUTE_REFRESH_DEBOUNCE_MS)
    }

    private fun refreshAudioRoutesIfNeeded() {
        if (sessionMode == CaptureMode.IDLE) return
        val am = getSystemService(AudioManager::class.java) ?: return
        val devices = OutputDevices.list(am)
        val isLocal = sessionMode == CaptureMode.LOCAL_FILE

        if (isLocal) {
            val hasExternalNow = OutputDevices.firstWired(devices) != null ||
                OutputDevices.firstBluetooth(devices) != null
            val active1WasExternal = activeDevice1Id != null &&
                devices.none { it.id == activeDevice1Id && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (!hasExternalNow &&
                (activeDevice2Id != null || activeDevice3Id != null || active1WasExternal) &&
                (resumeLocalAfterCall || localPlayer?.isPlaybackPaused() == false)
            ) {
                resumeLocalAfterCall = false
                localPlayer?.pause()
                Log.i("DualAudio", "External audio output disconnected during local playback; pausing automatically")
            }
        }

        val (newId1, newId2, newId3) = when (activeRoute) {
            MirrorRoute.TRIPLE_OUTPUT -> {
                val triple = OutputDevices.resolveTripleOutputs(am, devices)
                Triple(triple.wired?.id, triple.bluetooth1?.id, triple.bluetooth2?.id)
            }
            MirrorRoute.WIFI_BRIDGE -> {
                val activeDev = OutputDevices.getActiveMediaOutputDevice(am, devices)
                Triple(activeDev?.id, null, null)
            }
            else -> {
                val roles = OutputDevices.resolveActiveRoles(am, devices, activeRoute)
                Triple(roles.first?.id, roles.second?.id, null)
            }
        }

        if (newId1 == activeDevice1Id && newId2 == activeDevice2Id && newId3 == activeDevice3Id) {
            updateState { it.copy(isBluetoothMain = OutputDevices.isBluetoothMainOutput(am)) }
            return
        }

        Log.i(
            "DualAudio",
            "Audio devices changed mid-stream ($activeDevice1Id,$activeDevice2Id,$activeDevice3Id -> $newId1,$newId2,$newId3); re-routing"
        )
        dualOutputDispatcher?.stop()
        dualOutputDispatcher = null
        startDualOutputDispatcher(activeRoute, isLocalFile = isLocal)
        if (!pausedForCall) {
            updateState { it.copy(statusMessage = activeStatusLabel) }
        }
    }

    private fun handleAudioModeChanged(mode: Int) {
        if (sessionMode == CaptureMode.IDLE) return
        val inCall = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        if (inCall && !pausedForCall) {
            pausedForCall = true
            Log.i("DualAudio", "Phone/VoIP call active (mode=$mode); pausing output dispatch")
            bridgeReceiverClient?.muted = true
            if (sessionMode == CaptureMode.LOCAL_FILE) {
                // Really pause the file, otherwise it keeps running silently and the call skips part of it.
                resumeLocalAfterCall = localPlayer?.isPlaybackPaused() == false
                localPlayer?.pause()
            } else {
                updateMediaSessionState(PlaybackState.STATE_PAUSED)
            }
            if (foregroundStarted) {
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, buildForegroundNotification(AudioCaptureState.STATUS_IN_CALL))
            }
            updateState { it.copy(statusMessage = AudioCaptureState.STATUS_IN_CALL, peakAmplitude = 0f) }
        } else if (!inCall && pausedForCall) {
            pausedForCall = false
            Log.i("DualAudio", "Call ended (mode=$mode); resuming output dispatch")
            bridgeReceiverClient?.muted = false
            if (sessionMode != CaptureMode.LOCAL_FILE) {
                updateMediaSessionState(PlaybackState.STATE_PLAYING)
            } else if (resumeLocalAfterCall) {
                resumeLocalAfterCall = false
                localPlayer?.resume()
            }
            if (foregroundStarted) {
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, buildForegroundNotification(currentNotificationSubtitle))
            }
            scheduleRouteRefresh()
            updateState { it.copy(statusMessage = activeStatusLabel) }
        }
    }

    private fun updateMediaSessionState(
        state: Int,
        positionMs: Long = PlaybackState.PLAYBACK_POSITION_UNKNOWN
    ) {
        val session = mediaSession ?: return
        val actions = if (sessionMode == CaptureMode.LOCAL_FILE) {
            PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SEEK_TO
        } else {
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE
        }
        try {
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, positionMs, if (state == PlaybackState.STATE_PLAYING) 1.0f else 0f)
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    private fun toggleLocalFilePause() {
        if (sessionMode != CaptureMode.LOCAL_FILE) return
        val player = localPlayer ?: return
        if (pausedForCall) return
        val paused = player.togglePause()
        if (!paused) {
            lastAudibleElapsedMs = SystemClock.elapsedRealtime()
            lastChunkElapsedMs = lastAudibleElapsedMs
        }
    }

    private fun seekLocalFileTo(targetMs: Long) {
        if (sessionMode != CaptureMode.LOCAL_FILE) return
        val player = localPlayer ?: return
        player.seekTo(targetMs.coerceAtLeast(0L))
    }

    override fun onPlaybackProgress(positionMs: Long, durationMs: Long, isPaused: Boolean) {
        val handleProgress = {
            if (sessionMode == CaptureMode.LOCAL_FILE) {
                val safePos = positionMs.coerceAtLeast(0L)
                val safeDur = durationMs.coerceAtLeast(0L)
                val label = localFileName ?: "Audio file"
                val statusText = if (isPaused) {
                    "Paused: $label"
                } else {
                    "Playing $label"
                }
                activeStatusLabel = statusText

                updateState { current ->
                    current.copy(
                        localPositionMs = safePos,
                        localDurationMs = safeDur,
                        isLocalPaused = isPaused,
                        peakAmplitude = if (isPaused) 0f else current.peakAmplitude,
                        statusMessage = if (pausedForCall) current.statusMessage else statusText
                    )
                }

                // Persist playback position roughly every 2s (and immediately on pause/seek jumps)
                // so a sticky process restart can resume near where the listener left off.
                if (lastSavedLocalPosMs < 0L || isPaused || kotlin.math.abs(safePos - lastSavedLocalPosMs) >= 2_000L) {
                    lastSavedLocalPosMs = safePos
                    SettingsPreferences.saveLastLocalPositionMs(this, safePos)
                }

                val session = mediaSession
                if (session != null && safeDur > 0L && safeDur != lastMediaDurationMs) {
                    lastMediaDurationMs = safeDur
                    try {
                        session.setMetadata(
                            MediaMetadata.Builder()
                                .putString(MediaMetadata.METADATA_KEY_TITLE, label)
                                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Dual Audio")
                                .putLong(MediaMetadata.METADATA_KEY_DURATION, safeDur)
                                .build()
                        )
                    } catch (_: Exception) {
                    }
                }

                val playbackState = when {
                    pausedForCall || isPaused -> PlaybackState.STATE_PAUSED
                    else -> PlaybackState.STATE_PLAYING
                }
                updateMediaSessionState(playbackState, safePos)

                if (lastNotifiedLocalPaused != isPaused && !pausedForCall) {
                    lastNotifiedLocalPaused = isPaused
                    currentNotificationSubtitle = if (isPaused) "Paused: $label" else "Playing: $label"
                    if (foregroundStarted) {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm?.notify(NOTIFICATION_ID, buildForegroundNotification(currentNotificationSubtitle))
                    }
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            handleProgress()
        } else {
            mainHandler.post(handleProgress)
        }
    }

    override fun onAudioChunk(buffer: ByteArray, length: Int, peakAmplitude: Float) {
        lastChunkElapsedMs = SystemClock.elapsedRealtime()
        if (restartAttempts != 0) {
            restartAttempts = 0
            nextRecoveryAtMs = 0L
        }

        if (pausedForCall) {
            return
        }

        if (peakAmplitude > 0.002f) {
            lastAudibleElapsedMs = lastChunkElapsedMs
            if (silenceHintShown) {
                silenceHintShown = false
                mainHandler.post {
                    if (sessionMode != CaptureMode.IDLE && !pausedForCall) {
                        updateState { it.copy(statusMessage = activeStatusLabel) }
                    }
                }
            }
        }

        // Dispatch chunk to active output queues
        dualOutputDispatcher?.dispatchChunk(buffer, 0, length)

        chunkCounter++
        // Throttle UI/StateFlow updates to ~10 times per second to keep CPU and video playback buttery smooth
        if (chunkCounter % 20 == 0) {
            val telemetry = dualOutputDispatcher?.getTripleTelemetry()?.let {
                if (wiredIsSecondOutput) Triple(it.second, it.first, it.third) else it
            }
            updateState { current ->
                current.copy(
                    totalBytesProcessed = current.totalBytesProcessed + (length.toLong() * 20),
                    peakAmplitude = peakAmplitude,
                    wiredTelemetry = telemetry?.first ?: current.wiredTelemetry,
                    bluetoothTelemetry = telemetry?.second ?: current.bluetoothTelemetry,
                    thirdTelemetry = telemetry?.third ?: current.thirdTelemetry
                )
            }
        }
    }

    override fun onCaptureError(message: String) {
        updateState { it.copy(errorMessage = message) }
    }

    override fun onPlaybackCompleted() {
        // Called from the decoder thread: bounce to the main thread before tearing the session down.
        // The player instance is captured so a new file started during the drain window is not
        // killed by the previous file's completion callback.
        val finishedPlayer = localPlayer
        mainHandler.post {
            if (sessionMode != CaptureMode.LOCAL_FILE || localPlayer !== finishedPlayer) return@post
            // Let the AudioTrack queues (and the latency delay line) drain before stopping, so the
            // last fraction of a second is not cut off.
            mainHandler.postDelayed({
                if (sessionMode == CaptureMode.LOCAL_FILE && localPlayer === finishedPlayer) {
                    // Keep the reason when decoding failed; a new session clears it.
                    val error = _captureState.value.errorMessage
                    finishSession(if (error == null) "Playback finished" else "Playback failed", error)
                }
            }, PLAYBACK_DRAIN_MS)
        }
    }

    override fun onDestroy() {
        Log.i("DualAudio", "DualAudioService onDestroy called")
        // Only reset the observable state when a session is still live. If finishSession() already
        // ran, keep its status/error message so the UI can explain why playback stopped.
        if (sessionMode != CaptureMode.IDLE || captureEngine != null || localPlayer != null) {
            stopAudioSession()
        } else {
            mainHandler.removeCallbacks(watchdogRunnable)
            releaseWakeLock()
        }
        if (foregroundStarted) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            foregroundStarted = false
        }
        if (activeInstance == this) {
            activeInstance = null
        }
        connectedClients.clear()
        releaseMediaSession()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows what is playing, with a stop button"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startMediaSession(title: String, subtitle: String) {
        releaseMediaSession()
        try {
            val isLocal = sessionMode == CaptureMode.LOCAL_FILE
            val initialActions = if (isLocal) {
                PlaybackState.ACTION_STOP or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SEEK_TO
            } else {
                PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE
            }
            val session = MediaSession(this, "DualAudioSession").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onStop() {
                        finishSession("Stopped", null)
                    }

                    override fun onPlay() {
                        if (sessionMode == CaptureMode.LOCAL_FILE && !pausedForCall) {
                            localPlayer?.resume()
                            lastAudibleElapsedMs = SystemClock.elapsedRealtime()
                            lastChunkElapsedMs = lastAudibleElapsedMs
                        }
                    }

                    override fun onPause() {
                        if (sessionMode == CaptureMode.LOCAL_FILE) {
                            resumeLocalAfterCall = false
                            localPlayer?.pause()
                        } else {
                            finishSession("Stopped", null)
                        }
                    }

                    override fun onSeekTo(pos: Long) {
                        if (sessionMode == CaptureMode.LOCAL_FILE) {
                            seekLocalFileTo(pos)
                        }
                    }
                }, mainHandler)
                setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                        .build()
                )
                setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(initialActions)
                        .setState(
                            PlaybackState.STATE_PLAYING,
                            if (isLocal) 0L else PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                            1.0f
                        )
                        .build()
                )
                isActive = true
            }
            mediaSession = session
        } catch (e: Exception) {
            Log.w("DualAudio", "Could not start MediaSession", e)
        }
    }

    private fun releaseMediaSession() {
        val session = mediaSession ?: return
        mediaSession = null
        try {
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                    .build()
            )
            session.isActive = false
            session.release()
        } catch (_: Exception) {
        }
    }

    @SuppressLint("UnspecifiedImmutableFlag")
    private fun buildForegroundNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, DualAudioService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Stop",
            stopPendingIntent
        ).build()

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Dual Audio is on")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        val isLocalSession = sessionMode == CaptureMode.LOCAL_FILE
        if (isLocalSession) {
            val isPaused = localPlayer?.isPlaybackPaused() == true
            val toggleIntent = Intent(this, DualAudioService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            val togglePendingIntent = PendingIntent.getService(
                this,
                2,
                toggleIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val toggleAction = Notification.Action.Builder(
                Icon.createWithResource(
                    this,
                    if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
                ),
                if (isPaused) "Resume" else "Pause",
                togglePendingIntent
            ).build()
            builder.addAction(toggleAction)
        }
        builder.addAction(stopAction)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        mediaSession?.sessionToken?.let { token ->
            val mediaStyle = Notification.MediaStyle().setMediaSession(token)
            if (isLocalSession) {
                mediaStyle.setShowActionsInCompactView(0, 1)
            } else {
                mediaStyle.setShowActionsInCompactView(0)
            }
            builder.setStyle(mediaStyle)
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "dual_audio_playback_channel"
        const val NOTIFICATION_ID = 4001

        const val ACTION_START_SYSTEM_CAPTURE = "app.dualaudio.START_SYSTEM_CAPTURE"
        const val ACTION_START_LOCAL_FILE = "app.dualaudio.START_LOCAL_FILE"
        const val ACTION_START_WIFI_RECEIVER = "app.dualaudio.START_WIFI_RECEIVER"
        const val ACTION_STOP = "app.dualaudio.STOP"
        const val ACTION_TOGGLE_PAUSE = "app.dualaudio.TOGGLE_PAUSE"
        const val ACTION_SEEK_TO = "app.dualaudio.SEEK_TO"
        const val ACTION_SET_WIRED_DELAY = "app.dualaudio.SET_WIRED_DELAY"
        const val ACTION_SET_WIRED_VOLUME = "app.dualaudio.SET_WIRED_VOLUME"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_FILE_URI = "extra_file_uri"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_MIRROR_ROUTE = "extra_mirror_route"
        const val EXTRA_DELAY_MS = "extra_delay_ms"
        const val EXTRA_VOLUME_PERCENT = "extra_volume_percent"
        const val EXTRA_THIRD_VOLUME_PERCENT = "extra_third_volume_percent"
        const val EXTRA_BT_VOLUME_PERCENT = "extra_bt_volume_percent"
        const val EXTRA_BRIDGE_URL = "extra_bridge_url"
        const val EXTRA_SEEK_MS = "extra_seek_ms"

        private const val MSG_REGISTER_CLIENT = 1
        private const val MSG_UNREGISTER_CLIENT = 2
        private const val MSG_STATE_UPDATE = 3
        private const val MSG_SET_WIRED_DELAY = 4
        private const val MSG_SET_WIRED_VOLUME = 5
        private const val MSG_SET_THIRD_VOLUME = 6
        private const val MSG_SET_BT_VOLUME = 7
        private const val MSG_SET_BT_MAIN_STATUS = 8
        private const val MSG_STOP_SESSION = 9
        private const val MSG_TOGGLE_PAUSE = 10
        private const val MSG_SEEK_TO = 11
        private const val MSG_SET_SLEEP_TIMER = 12

        private const val WATCHDOG_INTERVAL_MS = 2_000L
        private const val STALL_TIMEOUT_MS = 5_000L
        private const val SILENCE_HINT_TIMEOUT_MS = 10_000L
        private const val ROUTE_REFRESH_DEBOUNCE_MS = 350L
        private const val RECOVERY_BACKOFF_BASE_MS = 8_000L
        private const val RECOVERY_BACKOFF_MAX_MS = 60_000L
        private const val PLAYBACK_DRAIN_MS = 900L
        private const val MAX_SESSION_MS = 12 * 60 * 60 * 1000L

        @Volatile
        private var activeInstance: DualAudioService? = null

        private val _captureState = MutableStateFlow(AudioCaptureState())
        val captureState: StateFlow<AudioCaptureState> = _captureState.asStateFlow()

        @Volatile
        private var serviceBoundMessenger: Messenger? = null
        private var isClientBound = false

        private val clientReplyMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what == MSG_STATE_UPDATE) {
                    val state = AudioCaptureStateCodec.fromBundle(msg.data)
                    _captureState.value = state
                } else {
                    super.handleMessage(msg)
                }
            }
        })

        private val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val messenger = Messenger(service)
                serviceBoundMessenger = messenger
                // A reused :audio process still has old settings cached, so send ours before it
                // answers with its state.
                sendToService(MSG_SET_WIRED_DELAY, arg1 = _captureState.value.wiredDelayMs)
                sendToService(MSG_SET_WIRED_VOLUME, arg1 = _captureState.value.wiredVolumePercent)
                sendToService(MSG_REGISTER_CLIENT, replyTo = clientReplyMessenger)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                serviceBoundMessenger = null
            }
        }

        fun bindClient(context: Context) {
            if (isClientBound) return
            val intent = Intent(context, DualAudioService::class.java)
            try {
                isClientBound = context.applicationContext.bindService(
                    intent,
                    serviceConnection,
                    Context.BIND_AUTO_CREATE
                )
            } catch (e: Exception) {
                Log.w("DualAudio", "bindClient failed", e)
            }
        }

        fun unbindClient(context: Context) {
            if (!isClientBound) return
            sendToService(MSG_UNREGISTER_CLIENT, replyTo = clientReplyMessenger)
            try {
                context.applicationContext.unbindService(serviceConnection)
            } catch (_: Exception) {
            }
            isClientBound = false
            serviceBoundMessenger = null
        }

        private fun sendToService(
            what: Int,
            arg1: Int = 0,
            replyTo: Messenger? = null,
            data: Bundle? = null
        ): Boolean {
            val messenger = serviceBoundMessenger ?: return false
            val msg = Message.obtain(null, what, arg1, 0).apply {
                this.replyTo = replyTo
                if (data != null) {
                    this.data = data
                }
            }
            return try {
                messenger.send(msg)
                true
            } catch (_: RemoteException) {
                serviceBoundMessenger = null
                false
            }
        }

        fun toggleLocalPause(context: Context) {
            if (sendToService(MSG_TOGGLE_PAUSE)) {
                return
            }
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun seekLocalTo(context: Context, positionMs: Long) {
            val safeMs = positionMs.coerceAtLeast(0L)
            _captureState.update { it.copy(localPositionMs = safeMs) }
            val payload = Bundle().apply { putLong(EXTRA_SEEK_MS, safeMs) }
            if (sendToService(MSG_SEEK_TO, data = payload)) {
                return
            }
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_SEEK_TO
                putExtra(EXTRA_SEEK_MS, safeMs)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun setWiredDelay(context: Context, delayMs: Int) {
            _captureState.update { it.copy(wiredDelayMs = delayMs) }
            activeInstance?.setWiredDelay(delayMs)
            sendToService(MSG_SET_WIRED_DELAY, arg1 = delayMs)
        }

        fun setWiredVolume(context: Context, volumePercent: Int) {
            _captureState.update { it.copy(wiredVolumePercent = volumePercent) }
            activeInstance?.setWiredVolume(volumePercent)
            sendToService(MSG_SET_WIRED_VOLUME, arg1 = volumePercent)
        }

        fun setThirdVolume(context: Context, volumePercent: Int) {
            _captureState.update { it.copy(thirdVolumePercent = volumePercent) }
            activeInstance?.setThirdVolume(volumePercent)
            sendToService(MSG_SET_THIRD_VOLUME, arg1 = volumePercent)
        }

        /** Stops playback after [minutes]; 0 turns the timer off. */
        fun setSleepTimer(minutes: Int) {
            sendToService(MSG_SET_SLEEP_TIMER, arg1 = minutes)
        }

        fun updateBluetoothVolume(percent: Int) {
            _captureState.update { it.copy(bluetoothVolumePercent = percent) }
            sendToService(MSG_SET_BT_VOLUME, arg1 = percent)
        }

        fun updateBluetoothMainStatus(isBluetoothMain: Boolean) {
            _captureState.update { it.copy(isBluetoothMain = isBluetoothMain) }
            sendToService(MSG_SET_BT_MAIN_STATUS, arg1 = if (isBluetoothMain) 1 else 0)
        }

        fun startSystemCapture(
            context: Context,
            resultCode: Int,
            data: Intent,
            mirrorRoute: MirrorRoute = MirrorRoute.BLUETOOTH_ONLY
        ) {
            val current = _captureState.value
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_START_SYSTEM_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_MIRROR_ROUTE, mirrorRoute.name)
                putExtra(EXTRA_DELAY_MS, current.wiredDelayMs)
                putExtra(EXTRA_VOLUME_PERCENT, current.wiredVolumePercent)
                putExtra(EXTRA_THIRD_VOLUME_PERCENT, current.thirdVolumePercent)
                putExtra(EXTRA_BT_VOLUME_PERCENT, current.bluetoothVolumePercent)
            }
            context.startForegroundService(intent)
        }

        fun startLocalFile(
            context: Context,
            uri: Uri,
            fileName: String,
            mirrorRoute: MirrorRoute = MirrorRoute.BOTH_OUTPUTS
        ) {
            val current = _captureState.value
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_START_LOCAL_FILE
                putExtra(EXTRA_FILE_URI, uri.toString())
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_MIRROR_ROUTE, mirrorRoute.name)
                putExtra(EXTRA_DELAY_MS, current.wiredDelayMs)
                putExtra(EXTRA_VOLUME_PERCENT, current.wiredVolumePercent)
                putExtra(EXTRA_THIRD_VOLUME_PERCENT, current.thirdVolumePercent)
                putExtra(EXTRA_BT_VOLUME_PERCENT, current.bluetoothVolumePercent)
            }
            context.startForegroundService(intent)
        }

        fun startWifiReceiver(
            context: Context,
            url: String
        ) {
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_START_WIFI_RECEIVER
                putExtra(EXTRA_BRIDGE_URL, url.trim())
            }
            context.startForegroundService(intent)
        }

        /**
         * Stops the active session even while the UI is bound, or stops the service when unbound.
         */
        fun stop(context: Context) {
            if (sendToService(MSG_STOP_SESSION)) {
                return
            }
            val intent = Intent(context, DualAudioService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.stopService(intent)
            } catch (e: Exception) {
                Log.w("DualAudio", "stopService failed, falling back to startService", e)
                try {
                    context.startService(intent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
