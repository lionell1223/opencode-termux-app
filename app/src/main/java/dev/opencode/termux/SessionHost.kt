package dev.opencode.termux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.UUID

/**
 * Owns terminal processes so they keep running after TerminalActivity is
 * finished. One OpenCode session is reused; Linux and Android shells stack.
 */
class SessionHost : Service(), TerminalSessionClient {

    interface Listener {
        fun onSessionsChanged() {}
        fun onSessionText(id: Long) {}
        fun onBell(id: Long) {}
        fun onCopy(text: String): Boolean = false
        fun onPaste(id: Long) {}
    }

    class OpenRequest(val mode: String, val initialInput: String?)

    companion object {
        private const val TAG = "SessionHost"
        const val ACTION_STOP = "dev.opencode.termux.action.STOP"
        const val NOTIF_ID = 70
        const val BELL_ID = 71
        const val CHANNEL_ID = "sessions"
        const val BELL_CHANNEL_ID = "bell"
        const val PREFS = "terminal_ui"
        const val PREF_WAKE = "wake_lock"
        private const val WAKE_TAG = "opencode:sessions"
        private const val RECOVERABLE_MODES = "recoverable_session_modes"

        @Volatile
        var instance: SessionHost? = null
            private set

        private val listeners = CopyOnWriteArrayList<Listener>()
        private val pending = ArrayDeque<OpenRequest>()

        fun addListener(listener: Listener) {
            listeners.add(listener)
        }

        fun removeListener(listener: Listener) {
            listeners.remove(listener)
        }

        fun request(context: Context, mode: String? = null, initialInput: String? = null) {
            val host = instance
            if (host != null) {
                if (mode != null) host.open(mode, initialInput) else host.refreshNotification()
                return
            }
            if (mode != null) {
                synchronized(pending) { pending.add(OpenRequest(mode, initialInput)) }
            }
            val intent = Intent(context.applicationContext, SessionHost::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun peek(): SessionHost? = instance
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val roster = SessionRoster()
    private val processes = linkedMapOf<Long, TerminalSession>()
    private val inputs = mutableMapOf<Long, String>()
    private val snapshotIds = mutableMapOf<Long, String>()
    private val snapshotTasks = mutableMapOf<Long, Runnable>()
    private lateinit var sessionManager: SessionManager
    private var wake: PowerManager.WakeLock? = null
    private var networkAvailable = false
    private val connectivityManager by lazy {
        getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { main.post { refreshNetworkState() } }
        override fun onLost(network: Network) { main.post { refreshNetworkState() } }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            main.post { setNetworkAvailable(validated) }
        }
    }
    var statusMessage: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        sessionManager = SessionManager(this)
        createChannels()
        refreshNetworkState()
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { Log.w(TAG, "Could not monitor network state", it) }
        enterForeground()
        drainPending()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        if (intent?.action == ACTION_STOP) {
            stopAll()
            return START_NOT_STICKY
        }
        drainPending()
        if (intent == null && roster.all().isEmpty()) {
            val savedModes = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(RECOVERABLE_MODES, "")
                .orEmpty()
                .split(',')
                .filter { it in setOf(TerminalActivity.MODE_OPENCODE, TerminalActivity.MODE_LINUX, TerminalActivity.MODE_PYTHON, TerminalActivity.MODE_SHELL) }
            if (savedModes.isEmpty()) {
                stopSelf()
                return START_NOT_STICKY
            }
            statusMessage = "Android restarted the terminal service. Restoring fresh sessions; process state cannot be resumed."
            savedModes.forEach { open(it) }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (roster.runningCount() > 0) {
            val restart = Intent(this, SessionHost::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(restart)
            } else {
                startService(restart)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        persistRecoverableSessions()
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
        roster.all().forEach { entry -> persistTranscript(entry.id) }
        snapshotTasks.values.forEach { main.removeCallbacks(it) }
        snapshotTasks.clear()
        instance = null
        worker.shutdown()
        processes.values.forEach { session ->
            if (session.getEmulator() != null) session.finishIfRunning()
        }
        processes.clear()
        releaseWake()
        super.onDestroy()
    }

    fun sessions(): List<SessionRoster.Entry> = roster.all()

    fun active(): SessionRoster.Entry? = roster.active()

    fun sessionFor(id: Long): TerminalSession? = processes[id]

    fun focus(id: Long) {
        if (roster.focus(id)) changed()
    }

    fun close(id: Long) {
        persistTranscript(id)
        snapshotTasks.remove(id)?.let { main.removeCallbacks(it) }
        snapshotIds.remove(id)
        val session = processes.remove(id)
        inputs.remove(id)
        roster.close(id)
        persistRecoverableSessions()
        if (session?.getEmulator() != null) session.finishIfRunning()
        if (roster.all().isEmpty()) {
            main.post {
                if (roster.all().isEmpty() && instance === this) {
                    releaseWake()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(true)
                    }
                    stopSelf()
                }
            }
        }
        changed()
    }

    fun stopAll() {
        roster.all().map { it.id }.forEach { id ->
            persistTranscript(id)
            snapshotTasks.remove(id)?.let { main.removeCallbacks(it) }
            snapshotIds.remove(id)
            val session = processes.remove(id)
            if (session?.getEmulator() != null) session.finishIfRunning()
            roster.close(id)
        }
        inputs.clear()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(RECOVERABLE_MODES).apply()
        releaseWake()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        dispatchChanged()
        stopSelf()
    }

    fun write(id: Long, text: String): Boolean {
        if (text.isEmpty()) return false
        val session = processes[id]
        if (session == null) {
            inputs[id] = (inputs[id] ?: "") + text
            return true
        }
        if (session.getEmulator() != null && !session.isRunning) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
        return true
    }

    fun transcript(id: Long): String {
        val emulator = processes[id]?.getEmulator() ?: return ""
        return emulator.getScreen().getTranscriptText()
    }

    fun open(mode: String, initialInput: String? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { open(mode, initialInput) }
            return
        }
        if (mode == TerminalActivity.MODE_OPENCODE) {
            val existing = roster.findRunning(mode)
            if (existing != null) {
                roster.focus(existing.id)
                statusMessage = "OpenCode is already running."
                if (!initialInput.isNullOrEmpty()) write(existing.id, initialInput)
                changed()
                return
            }
        }
        val entry = roster.add(mode, labelFor(mode))
        persistRecoverableSessions()
        snapshotIds[entry.id] = UUID.randomUUID().toString()
        if (!initialInput.isNullOrEmpty()) inputs[entry.id] = initialInput
        if (isLinux(mode)) {
            statusMessage = "Preparing the Linux environment. First use extracts the bundled rootfs."
            roster.rename(entry.id, labelFor(mode) + " …")
            changed()
            worker.execute { prepareLinux(entry.id, mode) }
        } else {
            changed()
            worker.execute { prepareNative(entry.id, mode) }
        }
    }

    fun refreshNotification() {
        if (instance !== this) return
        enterForeground()
    }

    fun reloadWake() {
        updateWake()
        refreshNotification()
    }

    private fun prepareLinux(id: Long, mode: String) {
        try {
            val linux = LinuxEnvironment.prepare(applicationContext) { message ->
                main.post {
                    if (roster.all().any { it.id == id }) {
                        statusMessage = message
                        dispatchChanged()
                    }
                }
            }
            main.post {
                if (roster.all().none { it.id == id }) return@post
                try {
                    val selection = RuntimeManager.select(
                        applicationContext,
                        RuntimeManager.isRootModeEnabled(applicationContext)
                    )
                    val session = sessionManager.startLinux(linux, mode, selection, this)
                    adopt(id, session, "${labelFor(mode)} (${selection.kind.label})")
                    val warnings = linux.warnings + selection.warnings
                    statusMessage = if (warnings.isEmpty()) {
                        if (mode == LinuxEnvironment.MODE_BOOTSTRAP) {
                            "Bootstrap running. It installs Python, pip, build tools and the baseline packages."
                        } else {
                            "Linux ready. Try: python3, bash /sdcard/script.sh, nano /sdcard/notes.txt"
                        }
                    } else {
                        warnings.joinToString(" ")
                    }
                } catch (error: Exception) {
                    fail(id, error)
                }
                changed()
            }
        } catch (error: Exception) {
            main.post {
                if (roster.all().any { it.id == id }) fail(id, error)
            }
        }
    }

    private fun prepareNative(id: Long, mode: String) {
        val env = try {
            OpenCodeEnvironment.prepare(applicationContext)
        } catch (error: Exception) {
            main.post { if (roster.all().any { it.id == id }) fail(id, error) }
            return
        }
        var note: String? = null
        if (mode == TerminalActivity.MODE_OPENCODE && env.isReady) {
            val cleanup = OpenCodeService.cleanup()
            note = when {
                cleanup.killedPids.isNotEmpty() ->
                    "Stopped stale OpenCode server (pid ${cleanup.killedPids.joinToString()})."
                !cleanup.portFree ->
                    "Port ${OpenCodeService.MANAGED_PORT} is in use by another process. " +
                        "Close it or run: opencode service set port <port>"
                else -> null
            }
        }
        main.post {
            if (roster.all().none { it.id == id }) return@post
            try {
                when {
                    mode == TerminalActivity.MODE_SHELL -> {
                        adopt(id, sessionManager.startShell(env, this), "Android")
                    }
                    mode == TerminalActivity.MODE_OPENCODE && env.isReady -> {
                        adopt(id, sessionManager.startOpenCode(env, this), "OpenCode")
                        if (env.warnings.isNotEmpty() && note == null) note = env.warnings.joinToString(" ")
                        if (note != null) statusMessage = note
                    }
                    else -> {
                        roster.close(id)
                        val shellId = roster.add(TerminalActivity.MODE_SHELL, "Android shell").id
                        snapshotIds[shellId] = UUID.randomUUID().toString()
                        adopt(shellId, sessionManager.startShell(env, this), "Android shell")
                        statusMessage = env.fatalIssues.joinToString(" ").ifBlank {
                            "OpenCode cannot start on this device. A diagnostic shell is open instead."
                        }
                    }
                }
            } catch (error: Exception) {
                if (mode == TerminalActivity.MODE_OPENCODE && roster.all().any { it.id == id }) {
                    val shell = runCatching { sessionManager.startShell(env, this) }.getOrNull()
                    if (shell != null) {
                        roster.markExited(id, 1)
                        roster.rename(id, "OpenCode (failed)")
                        val shellId = roster.add(TerminalActivity.MODE_SHELL, "Android shell").id
                        persistRecoverableSessions()
                        snapshotIds[shellId] = "terminal-" + UUID.randomUUID().toString()
                        adopt(shellId, shell, "Android shell")
                        statusMessage = "OpenCode failed to launch: ${error.message}"
                    } else {
                        fail(id, error)
                    }
                } else {
                    fail(id, error)
                }
            }
            changed()
        }
    }

    private fun adopt(id: Long, session: TerminalSession, label: String) {
        processes[id] = session
        session.mSessionName = label
        roster.rename(id, label)
        if (session.getEmulator() == null) {
            session.updateSize(80, 24, 12, 24)
        }
        val pendingInput = inputs.remove(id)
        if (!pendingInput.isNullOrEmpty()) {
            main.postDelayed({
                if (processes[id] === session) {
                    val bytes = pendingInput.toByteArray(Charsets.UTF_8)
                    session.write(bytes, 0, bytes.size)
                }
            }, 400)
        }
    }

    private fun fail(id: Long, error: Exception) {
        Log.e(TAG, "session $id failed", error)
        roster.markExited(id, 1)
        roster.rename(id, labelFor(roster.all().firstOrNull { it.id == id }?.mode ?: "") + " (failed)")
        statusMessage = error.message ?: error.javaClass.simpleName
        changed()
    }

    private fun drainPending() {
        val queued = synchronized(pending) {
            val copy = pending.toList()
            pending.clear()
            copy
        }
        queued.forEach { open(it.mode, it.initialInput) }
    }

    /**
     * Keep a durable transcript snapshot for each live terminal session. This is a
     * readable recovery record, not a resumable process image.
     */
    private fun scheduleTranscriptSnapshot(id: Long) {
        if (snapshotTasks.containsKey(id)) return
        val task = Runnable {
            snapshotTasks.remove(id)
            persistTranscript(id)
        }
        snapshotTasks[id] = task
        main.postDelayed(task, 5000L)
    }

    private fun persistTranscript(id: Long) {
        val entry = roster.all().firstOrNull { it.id == id } ?: return
        val text = transcript(id)
        if (text.isBlank()) return
        val stableId = snapshotIds[id] ?: return
        val title = entry.label.removeSuffix(" (exited)").removeSuffix(" (failed)")
        runCatching {
            worker.execute {
                runCatching {
                    ConversationStore.save(
                        applicationContext,
                        text = text,
                        mode = entry.mode,
                        title = title,
                        existingId = stableId
                    )
                }.onFailure { Log.w(TAG, "Could not save session snapshot " + id, it) }
            }
        }.onFailure { Log.w(TAG, "Snapshot worker unavailable for session " + id, it) }
    }

    private fun persistRecoverableSessions() {
        val modes = roster.all().filter { it.running && it.mode != TerminalActivity.MODE_BOOTSTRAP }.map { it.mode }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(RECOVERABLE_MODES, modes.joinToString(",")).apply()
    }

    private fun refreshNetworkState() {
        val active = connectivityManager.activeNetwork
        val capabilities = active?.let { connectivityManager.getNetworkCapabilities(it) }
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        setNetworkAvailable(validated)
    }

    private fun setNetworkAvailable(available: Boolean) {
        if (networkAvailable == available) return
        networkAvailable = available
        statusMessage = if (available) "Network connection is available." else "Network is unavailable or not validated. The terminal remains running; reconnect Wi-Fi/mobile data and retry the request."
        refreshNotification()
        dispatchChanged()
    }

    private fun changed() {
        persistRecoverableSessions()
        updateWake()
        if (instance === this) refreshNotification()
        dispatchChanged()
    }

    private fun dispatchChanged() {
        listeners.forEach { runCatching { it.onSessionsChanged() } }
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val sessions = NotificationChannel(
            CHANNEL_ID,
            "Terminal sessions",
            NotificationManager.IMPORTANCE_LOW
        )
        sessions.description = "Keeps OpenCode and Linux sessions running"
        val bell = NotificationChannel(
            BELL_CHANNEL_ID,
            "Terminal bell",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(sessions)
        manager.createNotificationChannel(bell)
    }

    private fun enterForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val running = roster.runningCount()
        val active = roster.active()?.label ?: "no session"
        val wakeNote = if (wake?.isHeld == true) " · wake lock" else ""
        val networkNote = if (networkAvailable) " · online" else " · offline"
        val text = "$running running · $active$wakeNote$networkNote"
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, TerminalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, SessionHost::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentTitle("OpenCode Termux")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(R.drawable.ic_stat_terminal, "Stop", stop).build())
            .build()
    }

    private fun updateWake() {
        val enabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_WAKE, true)
        val need = enabled && roster.runningCount() > 0
        val lock = wake
        if (need) {
            if (lock == null || !lock.isHeld) {
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } else if (lock?.isHeld == true) {
            lock.release()
        }
    }

    private fun releaseWake() {
        if (wake?.isHeld == true) wake?.release()
    }

    private fun vibrate() {
        val effect = VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= 31) {
            val manager = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(effect)
        }
    }

    private fun postBell(id: Long) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val label = roster.all().firstOrNull { it.id == id }?.label ?: "Session"
        val open = PendingIntent.getActivity(
            this,
            3,
            Intent(this, TerminalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, BELL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentTitle(label)
            .setContentText("Terminal bell")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(BELL_ID, notification)
    }

    private fun idOf(session: TerminalSession): Long? {
        return processes.entries.firstOrNull { it.value === session }?.key
    }

    private fun isLinux(mode: String): Boolean {
        return mode == LinuxEnvironment.MODE_LINUX ||
            mode == LinuxEnvironment.MODE_PYTHON ||
            mode == LinuxEnvironment.MODE_BOOTSTRAP
    }

    private fun labelFor(mode: String): String {
        return when (mode) {
            LinuxEnvironment.MODE_LINUX -> "Linux"
            LinuxEnvironment.MODE_PYTHON -> "Python"
            LinuxEnvironment.MODE_BOOTSTRAP -> "Bootstrap"
            TerminalActivity.MODE_SHELL -> "Android"
            else -> "OpenCode"
        }
    }

    override fun onTextChanged(changedSession: TerminalSession) {
        val id = idOf(changedSession) ?: return
        scheduleTranscriptSnapshot(id)
        listeners.forEach { it.onSessionText(id) }
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        val id = idOf(changedSession) ?: return
        val title = changedSession.title
        if (!title.isNullOrBlank()) {
            val entry = roster.all().firstOrNull { it.id == id } ?: return
            val suffix = if (entry.running) "" else " (exited)"
            roster.rename(id, title + suffix)
            dispatchChanged()
        }
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        val id = idOf(finishedSession) ?: return
        snapshotTasks.remove(id)?.let { main.removeCallbacks(it) }
        persistTranscript(id)
        roster.markExited(id, finishedSession.exitStatus)
        persistRecoverableSessions()
        val entry = roster.all().firstOrNull { it.id == id }
        if (entry != null && !entry.label.endsWith("(exited)") && !entry.label.endsWith("(failed)")) {
            roster.rename(id, entry.label.substringBefore(" (exited)") + " (exited)")
        }
        statusMessage = "Process ended with status ${finishedSession.exitStatus}. The tab stays until you close it."
        changed()
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        if (text.isEmpty()) return
        if (listeners.any { it.onCopy(text) }) return
        runCatching {
            val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("OpenCode Termux", text))
        }
    }

    override fun onPasteTextFromClipboard(session: TerminalSession) {
        val id = idOf(session) ?: return
        if (listeners.isEmpty()) return
        listeners.forEach { it.onPaste(id) }
    }

    override fun onBell(session: TerminalSession) {
        vibrate()
        val id = idOf(session) ?: return
        listeners.forEach { it.onBell(id) }
        if (listeners.isEmpty()) postBell(id)
    }

    override fun onColorsChanged(session: TerminalSession) {
        val id = idOf(session) ?: return
        listeners.forEach { it.onSessionText(id) }
    }

    override fun onTerminalCursorStateChange(state: Boolean) {}

    override fun getTerminalCursorStyle(): Int? = null

    override fun logError(tag: String, message: String) { Log.e(TAG, "$tag: $message") }
    override fun logWarn(tag: String, message: String) { Log.w(TAG, "$tag: $message") }
    override fun logInfo(tag: String, message: String) { Log.i(TAG, "$tag: $message") }
    override fun logDebug(tag: String, message: String) { Log.d(TAG, "$tag: $message") }
    override fun logVerbose(tag: String, message: String) { Log.v(TAG, "$tag: $message") }
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Log.e(TAG, "$tag: $message", e) }
    override fun logStackTrace(tag: String, e: Exception) { Log.e(TAG, tag, e) }
}
