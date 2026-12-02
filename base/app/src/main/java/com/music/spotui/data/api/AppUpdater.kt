package com.music.spotui.data.api

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.danyfy.engine.BuildConfig
import com.danyfy.engine.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Downloads a release's APK and installs it over this app with Android's package
 * installer: the system asks the user to confirm, nothing opens in a browser.
 * The APK is signed with the same key as the installed app, or Android refuses it.
 *
 * When confirmation arrives while the user is in another app, [state] holds
 * [State.ReadyToInstall] (plus a notification) and automatically presents the
 * confirmation sheet once the user returns to DanyFy/DanyFy. On completion,
 * [UpdateRestartReceiver] / [StatusReceiver] relaunches the updated app instead of
 * leaving it closed.
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        /** [progress] 0..1, or -1 while the size is unknown. */
        data class Downloading(
            val progress: Float,
            val downloadedBytes: Long = 0L,
            val totalBytes: Long = -1L,
        ) : State
        /** Download paused by the user; partial bytes remain on disk for instant resume. */
        data class Paused(
            val progress: Float,
            val downloadedBytes: Long = 0L,
            val totalBytes: Long = -1L,
        ) : State
        /** Handed to the system installer, waiting for its confirmation prompt. */
        data object Installing : State
        /**
         * Installer session is committed and waiting for the user's confirmation.
         * Held so returning from another app can immediately show [confirmIntent].
         */
        data class ReadyToInstall(
            val version: String,
            val confirmIntent: Intent,
            val autoLaunched: Boolean = false,
        ) : State
        /** Android needs "Install unknown apps" allowed for DanyFy first. */
        data object NeedsPermission : State
        /**
         * [onlyByHand]: Android refused the APK over the installed app (signed with another key,
         * or another package): retrying cannot help, the release page is the way.
         */
        data class Failed(val message: String, val onlyByHand: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    @Volatile
    var currentRelease: UpdateChecker.Release? = null
        private set

    private const val TAG = "AppUpdater"
    private const val ACTION = "com.danyfy.UPDATE_STATUS"
    private const val PREFS_UPDATER = "app_updater"
    private const val KEY_PENDING_VERSION = "pending_update_version"
    private const val KEY_PENDING_AT_MS = "pending_update_at_ms"
    private const val PENDING_RELAUNCH_WINDOW_MS = 15L * 60L * 1000L
    private const val RELAUNCH_FALLBACK_DELAY_MS = 1200L

    private const val CHANNEL_ID = "app_updates"
    private const val CHANNEL_ID_PROGRESS = "app_updates_progress"
    internal const val NOTIFY_ID_PROGRESS = 1001
    internal const val NOTIFY_ID_READY = 1002
    internal const val NOTIFY_ID_RESTARTED = 1003
    private const val REQ_PROGRESS_OPEN = 1001
    private const val REQ_RELAUNCH = 1003

    /** No release of this app comes near it; a bigger answer is not an APK of ours. */
    private const val MAX_APK_BYTES = 200L * 1024 * 1024

    private val updaterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateLock = Any()
    private var activeJob: Job? = null
    @Volatile
    private var activeCall: Call? = null
    private val pauseRequested = AtomicBoolean(false)

    @Volatile
    internal var httpClientOverride: OkHttpClient? = null

    private class PauseException : CancellationException("paused")

    @Volatile
    private var attachedApp = false

    @Volatile
    private var hostRef: WeakReference<Activity>? = null

    @Volatile
    private var hostResumed = false

    @Volatile
    private var committedSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    @Volatile
    private var pendingSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    private val resumedSinceBoot = AtomicBoolean(false)
    private val relaunchDispatched = AtomicBoolean(false)

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Registers process-wide foreground activity tracking for deferred install prompts and relaunch checks. */
    fun attach(app: Application) {
        if (attachedApp) return
        synchronized(this) {
            if (attachedApp) return
            attachedApp = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) {
                    onHostResumed(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostResumed = false
                    }
                }

                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostRef = null
                        hostResumed = false
                    }
                }
            })
        }
    }

    /** Called when an activity resumes or regains window focus so queued update confirmations can appear immediately. */
    fun onHostResumed(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        hostRef = WeakReference(activity)
        hostResumed = true
        resumedSinceBoot.set(true)
        cancelReadyAndRestartedNotifications(activity)
        if (_state.value !is State.Downloading && _state.value !is State.Paused) {
            runCatching { NotificationManagerCompat.from(activity).cancel(NOTIFY_ID_PROGRESS) }
        }
        if (relaunchDispatched.get() && _state.value == State.Idle) {
            clearPendingRelaunch(activity)
        }
        val ready = _state.value as? State.ReadyToInstall ?: return
        if (ready.autoLaunched) return
        if (!_state.compareAndSet(ready, ready.copy(autoLaunched = true))) return
        launchReadyConfirm(activity, ready, allowExpiredRetry = true)
    }

    /** Android lets this app install packages (the "Install unknown apps" switch). */
    fun canInstall(context: Context): Boolean = canInstallOverride ?: context.packageManager.canRequestPackageInstalls()

    @Volatile
    internal var canInstallOverride: Boolean? = null

    /** The system page with DanyFy's "Install unknown apps" switch. */
    fun openInstallSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Starts downloading and installing [release] on [updaterScope] so backgrounding the UI does not cancel it. */
    fun startUpdate(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        synchronized(updateLock) {
            pauseRequested.set(false)
            if (activeJob?.isActive == true) return
            currentRelease = release
            activeJob = updaterScope.launch {
                update(app, release)
            }
        }
    }

    /** Pauses the active download while preserving partial bytes on disk for fast HTTP Range resumption. */
    @JvmOverloads
    fun pauseUpdate(context: Context? = null) {
        val current = _state.value
        val snap = when (current) {
            is State.Downloading -> State.Paused(current.progress, current.downloadedBytes, current.totalBytes)
            is State.Paused -> return
            else -> return
        }
        val callToCancel: Call?
        val jobToCancel: Job?
        synchronized(updateLock) {
            pauseRequested.set(true)
            callToCancel = activeCall
            activeCall = null
            jobToCancel = activeJob
            activeJob = null
        }
        callToCancel?.cancel()
        jobToCancel?.cancel()
        _state.value = snap
        val app = (context?.applicationContext ?: hostRef?.get()?.applicationContext) ?: return
        val version = currentRelease?.version.orEmpty()
        postDownloadNotification(app, version, snap.progress, snap.downloadedBytes, snap.totalBytes, paused = true)
    }

    /** Resumes a paused update download cleanly from where it stopped. */
    fun resumeUpdate(context: Context, release: UpdateChecker.Release) {
        startUpdate(context, release)
    }

    /** Downloads [release]'s APK (reusing a valid cached copy if already present), then starts the install. */
    suspend fun update(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        currentRelease = release
        if (!canInstall(app)) {
            _state.value = State.NeedsPermission
            return
        }
        val apk = apkFile(app, release.version)
        try {
            if (!isValidApk(apk)) {
                val part = partFile(apk)
                val existing = if (part.isFile) part.length().coerceAtLeast(0L) else 0L
                val prevTotal = when (val cur = _state.value) {
                    is State.Paused -> cur.totalBytes
                    is State.Downloading -> cur.totalBytes
                    else -> -1L
                }
                val initialFrac = if (prevTotal > 0L && existing > 0L) {
                    (existing.toFloat() / prevTotal.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                _state.value = State.Downloading(initialFrac, existing, prevTotal)
                download(app, release, apk)
            }
            // Remove any download / stale ready notification the instant the download finishes.
            cancelDownloadAndReadyNotifications(app)
            install(app, release.version, apk)
        } catch (_: PauseException) {
            // Partial file and State.Paused are already preserved for resumption.
        } catch (ce: CancellationException) {
            if (pauseRequested.get()) {
                // Keep State.Paused intact when paused concurrently during coroutine shutdown.
            } else {
                cancelDownloadAndReadyNotifications(app)
                throw ce
            }
        } catch (t: Throwable) {
            cancelDownloadAndReadyNotifications(app)
            android.util.Log.w(TAG, "update failed", t)
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /** Launches the pending confirmation prompt when the user taps Update in [State.ReadyToInstall]. */
    fun launchPendingInstall(context: Context) {
        val ready = _state.value as? State.ReadyToInstall ?: return
        val host = hostRef?.get()?.takeIf { hostResumed && !it.isFinishing && !it.isDestroyed } ?: context.applicationContext
        _state.compareAndSet(ready, ready.copy(autoLaunched = true))
        launchReadyConfirm(host, ready, allowExpiredRetry = true)
    }

    @JvmOverloads
    fun reset(context: Context? = null) {
        val app = context?.applicationContext ?: hostRef?.get()?.applicationContext
        val callToCancel: Call?
        val jobToCancel: Job?
        synchronized(updateLock) {
            pauseRequested.set(false)
            callToCancel = activeCall
            activeCall = null
            jobToCancel = activeJob
            activeJob = null
        }
        callToCancel?.cancel()
        jobToCancel?.cancel()
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        app?.let {
            cancelDownloadAndReadyNotifications(it)
            clearCachedUpdates(it)
        }
        _state.value = State.Idle
    }

    private fun launchReadyConfirm(context: Context, ready: State.ReadyToInstall, allowExpiredRetry: Boolean) {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
        if (allowExpiredRetry && isCommittedSessionExpired(app)) {
            val release = currentRelease
            if (release != null) {
                pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                startUpdate(app, release)
                return
            }
        }
        markPendingRelaunch(app, ready.version)
        val launched = startConfirmActivity(context, ready.confirmIntent)
        if (!launched) {
            val current = _state.value
            if (current is State.ReadyToInstall) {
                _state.compareAndSet(current, current.copy(autoLaunched = false))
            }
        }
    }

    private fun isCommittedSessionExpired(context: Context): Boolean {
        val sessionId = if (pendingSessionId > 0) pendingSessionId else committedSessionId
        if (sessionId <= 0 || sessionId != committedSessionId) return false
        return runCatching { context.packageManager.packageInstaller.getSessionInfo(sessionId) == null }.getOrDefault(false)
    }

    private fun startConfirmActivity(context: Context, confirmIntent: Intent): Boolean = runCatching {
        val intent = Intent(confirmIntent)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.onFailure {
        android.util.Log.w(TAG, "Failed to launch installer confirmation", it)
    }.getOrDefault(false)

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun apkFile(context: Context, version: String): File {
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(context), "danyfy-$safeVersion.apk")
    }

    private fun partFile(apkFile: File): File = File(apkFile.parentFile ?: apkFile.canonicalFile.parentFile ?: File("."), "${apkFile.name}.part")

    private fun isValidApk(file: File): Boolean {
        if (!file.isFile || file.length() <= 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x50 && b1 == 0x4B // ZIP 'PK' header
            }
        }.getOrDefault(false)
    }

    private fun clearCachedUpdates(context: Context) {
        runCatching { updatesDir(context).deleteRecursively() }
    }

    private fun parseContentRangeTotal(header: String?): Long {
        val slash = header?.lastIndexOf('/') ?: return -1L
        if (slash < 0) return -1L
        val totalPart = header.substring(slash + 1).trim()
        return if (totalPart == "*") -1L else totalPart.toLongOrNull() ?: -1L
    }

    private suspend fun download(app: Context, release: UpdateChecker.Release, file: File): Unit = withContext(Dispatchers.IO) {
        val dir = (file.parentFile ?: file.canonicalFile.parentFile ?: File(".")).apply { mkdirs() }
        val part = File(dir, "${file.name}.part")
        dir.listFiles()?.forEach { child ->
            if (child.name != file.name && child.name != part.name) child.delete()
        }
        if (part.exists() && part.length() > MAX_APK_BYTES) {
            part.delete()
        }
        var downloadComplete = false
        val client = httpClientOverride ?: http
        try {
            for (attempt in 0..1) {
                if (pauseRequested.get()) throw PauseException()
                val existing = if (attempt == 0 && part.isFile) part.length().coerceAtLeast(0L) else 0L
                val reqBuilder = Request.Builder().url(release.apkUrl)
                if (existing > 0L) {
                    reqBuilder.header("Range", "bytes=$existing-")
                }
                val call = client.newCall(reqBuilder.build())
                synchronized(updateLock) {
                    if (pauseRequested.get()) throw PauseException()
                    activeCall = call
                }
                try {
                    call.execute().use { r ->
                        if (r.code == 416 && existing > 0L && attempt == 0) {
                            runCatching { part.delete() }
                            return@use
                        }
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        val append = r.code == 206 && existing > 0L
                        val bodyLen = r.body.contentLength()
                        val total = if (append) {
                            val rangeTotal = parseContentRangeTotal(r.header("Content-Range"))
                            when {
                                rangeTotal > 0L -> rangeTotal
                                bodyLen > 0L -> existing + bodyLen
                                else -> -1L
                            }
                        } else {
                            bodyLen
                        }
                        if (total > MAX_APK_BYTES) throw IOException("the download is too big ($total bytes)")
                        var done = if (append) existing else 0L
                        var shownPct = if (total > 0L) (done * 100L / total).toInt().coerceIn(0, 100) else -1
                        var lastEmitBytes = done
                        var lastNotifyMs = System.currentTimeMillis()
                        val initialFrac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                        _state.value = State.Downloading(initialFrac, done, total)
                        postDownloadNotification(app, release.version, initialFrac, done, total, paused = false)

                        r.body.byteStream().use { input ->
                            FileOutputStream(part, append).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (pauseRequested.get()) {
                                        out.flush()
                                        throw PauseException()
                                    }
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (done > MAX_APK_BYTES) throw IOException("the download is too big (over $MAX_APK_BYTES bytes)")
                                    val nowMs = System.currentTimeMillis()
                                    val pct = if (total > 0L) (done * 100L / total).toInt().coerceIn(0, 100) else -1
                                    if (pct != shownPct || done - lastEmitBytes >= 32L * 1024L || (nowMs - lastNotifyMs) >= 400L) {
                                        shownPct = pct
                                        lastEmitBytes = done
                                        val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                                        _state.value = State.Downloading(frac, done, total)
                                        if ((nowMs - lastNotifyMs) >= 400L || pct == 100) {
                                            lastNotifyMs = nowMs
                                            postDownloadNotification(app, release.version, frac, done, total, paused = false)
                                        }
                                    }
                                }
                                out.flush()
                            }
                        }
                        if (pauseRequested.get()) throw PauseException()
                        if (total > 0L && done != total) throw IOException("download cut at $done / $total bytes")
                        if (!isValidApk(part)) throw IOException("downloaded update is not a valid APK")
                        if (file.exists()) file.delete()
                        if (!part.renameTo(file)) {
                            part.copyTo(file, overwrite = true)
                            part.delete()
                        }
                        downloadComplete = true
                        return@withContext
                    }
                } catch (e: IOException) {
                    if (pauseRequested.get()) throw PauseException()
                    throw e
                } finally {
                    synchronized(updateLock) {
                        if (activeCall === call) activeCall = null
                    }
                }
            }
            if (!downloadComplete) throw IOException("download failed after range retry")
        } finally {
            if (!downloadComplete && !pauseRequested.get() && part.exists()) {
                runCatching { part.delete() }
            }
        }
    }

    /** Streams the APK into an installer session; [StatusReceiver] gets the outcome. */
    private suspend fun install(context: Context, version: String, apk: File) = withContext(Dispatchers.IO) {
        _state.value = State.Installing
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // Request unattended replacement where OS + update ownership allow it (API 31+ / 34+);
            // OEM security scanners and first-time or untrusted sideloads still prompt by OS design.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                setRequestUpdateOwnership(true)
            }
        }
        val id = installer.createSession(params)
        committedSessionId = id
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("danyfy.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    context, id,
                    Intent(ACTION).setPackage(context.packageName).setClass(context, StatusReceiver::class.java),
                    // Mutable: the installer adds the status extras.
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                markPendingRelaunch(context, version)
                session.commit(callback.intentSender)
                committed = true
            }
        } finally {
            // A session that never reached the commit would stay open, holding a copy of the APK.
            if (!committed) {
                if (committedSessionId == id) committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                runCatching { installer.abandonSession(id) }
            }
        }
    }

    private fun updaterPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)

    internal fun markPendingRelaunch(context: Context, version: String, nowMs: Long = System.currentTimeMillis()) {
        updaterPrefs(context).edit()
            .putString(KEY_PENDING_VERSION, version)
            .putLong(KEY_PENDING_AT_MS, nowMs)
            .apply()
    }

    private fun clearPendingRelaunch(context: Context) {
        updaterPrefs(context).edit()
            .remove(KEY_PENDING_VERSION)
            .remove(KEY_PENDING_AT_MS)
            .apply()
    }

    internal fun shouldRelaunchOnPackageReplaced(
        prefs: SharedPreferences,
        fromInstallerStatus: Boolean,
        currentVersion: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (fromInstallerStatus) return true
        val pendingVersion = prefs.getString(KEY_PENDING_VERSION, null)?.trim().orEmpty()
        if (pendingVersion.isBlank()) return false
        val normPending = pendingVersion.removePrefix("v").removePrefix("V")
        val normCurrent = currentVersion.trim().removePrefix("v").removePrefix("V")
        val versionMatches = normCurrent.isNotBlank() && normPending == normCurrent
        val pendingAt = prefs.getLong(KEY_PENDING_AT_MS, 0L)
        val fresh = pendingAt > 0L && (nowMs - pendingAt) in 0L..PENDING_RELAUNCH_WINDOW_MS
        return versionMatches || fresh
    }

    private fun onPackageUpdated(
        context: Context,
        fromInstallerStatus: Boolean,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): Boolean {
        val app = context.applicationContext
        cancelDownloadAndReadyNotifications(app)
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        clearCachedUpdates(app)
        _state.value = State.Idle

        val prefs = updaterPrefs(app)
        val shouldRelaunch = shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus, currentVersion)
        if (!fromInstallerStatus) {
            clearPendingRelaunch(app)
        }
        if (!shouldRelaunch) return false
        if (!relaunchDispatched.compareAndSet(false, true)) return false
        return launchRelaunchIntent(app)
    }

    private fun launchRelaunchIntent(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val allowMode = if (Build.VERSION.SDK_INT >= 36) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                } else {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                val creatorOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentCreatorBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val senderOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val pi = PendingIntent.getActivity(
                    context,
                    REQ_RELAUNCH,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    creatorOptions,
                )
                pi.send(context, 0, null, null, null, null, senderOptions)
            } else {
                context.startActivity(launch)
            }
            true
        }.onFailure {
            android.util.Log.w(TAG, "Relaunch via PendingIntent failed, falling back to startActivity", it)
        }.getOrElse {
            runCatching {
                context.startActivity(launch)
                true
            }.onFailure { err ->
                android.util.Log.w(TAG, "Direct relaunch startActivity failed", err)
            }.getOrDefault(false)
        }
    }

    private fun canPostNotifications(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return@runCatching false
        }
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun ensureUpdateChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_notify_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ID_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_PROGRESS,
                    context.getString(R.string.update_notify_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
            )
        }
    }

    private fun cancelDownloadAndReadyNotifications(context: Context) {
        runCatching {
            val nm = NotificationManagerCompat.from(context)
            nm.cancel(NOTIFY_ID_PROGRESS)
            nm.cancel(NOTIFY_ID_READY)
        }
    }

    private fun cancelReadyAndRestartedNotifications(context: Context) {
        runCatching {
            val nm = NotificationManagerCompat.from(context)
            nm.cancel(NOTIFY_ID_READY)
            nm.cancel(NOTIFY_ID_RESTARTED)
        }
    }

    private fun postDownloadNotification(
        context: Context,
        version: String,
        progress: Float,
        downloadedBytes: Long,
        totalBytes: Long,
        paused: Boolean,
    ) {
        if (!canPostNotifications(context)) return
        val resumeIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_PROGRESS_OPEN,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pct = if (progress >= 0f) (progress * 100f).toInt().coerceIn(0, 100) else -1
        val title = if (paused) {
            context.getString(R.string.update_notify_paused_title, version.trim()).trim()
        } else {
            context.getString(R.string.update_notify_downloading_title, version.trim()).trim()
        }
        val body = if (paused) {
            if (pct >= 0) context.getString(R.string.update_notify_paused_pct, pct)
            else context.getString(R.string.update_notify_paused)
        } else if (pct >= 0) {
            context.getString(R.string.update_downloading_bg_pct, pct)
        } else {
            context.getString(R.string.update_downloading_bg_indeterminate)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID_PROGRESS)
            .setSmallIcon(R.drawable.df_ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(!paused)
            .setAutoCancel(false)
            .setContentIntent(pi)
        if (totalBytes > 0L && pct >= 0) {
            builder.setProgress(100, pct, false)
        } else if (!paused) {
            builder.setProgress(0, 0, true)
        } else if (downloadedBytes > 0L) {
            builder.setProgress(0, 0, false)
        }
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID_PROGRESS, builder.build()) }
    }

    private fun postRestartedNotification(context: Context, version: String) {
        if (!canPostNotifications(context)) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_RELAUNCH,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val displayVersion = version.ifBlank { "" }.trim()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.df_ic_notification)
            .setContentTitle(context.getString(R.string.update_restarted_notify_title, displayVersion).trim())
            .setContentText(context.getString(R.string.update_restarted_notify_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFY_ID_RESTARTED, notification)
    }

    internal fun resetForTesting(context: Context? = null) {
        reset(context)
        hostRef = null
        hostResumed = false
        resumedSinceBoot.set(false)
        relaunchDispatched.set(false)
        httpClientOverride = null
        canInstallOverride = null
        context?.let {
            clearPendingRelaunch(it)
            clearCachedUpdates(it)
            cancelDownloadAndReadyNotifications(it)
            runCatching { NotificationManagerCompat.from(it).cancel(NOTIFY_ID_RESTARTED) }
        }
    }

    /** The installer's answer: ask the user to confirm, notify if backgrounded, or handle outcomes. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = context.applicationContext
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    pendingSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, PackageInstaller.SessionInfo.INVALID_ID)
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirm == null) {
                        cancelDownloadAndReadyNotifications(app)
                        _state.value = State.Failed("missing installer confirmation intent")
                        return
                    }
                    val version = currentRelease?.version
                        ?: updaterPrefs(app).getString(KEY_PENDING_VERSION, null).orEmpty()
                    // Download is completely finished before install session fires; remove notifications.
                    cancelDownloadAndReadyNotifications(app)
                    val foregroundHost = hostRef?.get()?.takeIf {
                        hostResumed && !it.isFinishing && !it.isDestroyed
                    }
                    if (foregroundHost != null) {
                        markPendingRelaunch(app, version)
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = true)
                        if (!startConfirmActivity(foregroundHost, confirm)) {
                            _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                        }
                    } else {
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    onPackageUpdated(app, fromInstallerStatus = true)
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    _state.value = State.Idle
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    clearCachedUpdates(app)
                    _state.value = State.Failed(context.getString(R.string.sys_update_conflict), onlyByHand = true)
                }
                else -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    _state.value = State.Failed(
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "install status $status",
                    )
                }
            }
        }
    }

    /** Relaunches the app automatically when replaced via an in-app update. */
    class UpdateRestartReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val app = context.applicationContext
            val pendingResult = runCatching { goAsync() }.getOrNull()
            val launched = onPackageUpdated(app, fromInstallerStatus = false)
            if (!launched) {
                pendingResult?.finish()
                return
            }
            if (pendingResult != null) {
                updaterScope.launch {
                    try {
                        delay(RELAUNCH_FALLBACK_DELAY_MS)
                        if (!resumedSinceBoot.get()) {
                            postRestartedNotification(app, BuildConfig.VERSION_NAME)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
