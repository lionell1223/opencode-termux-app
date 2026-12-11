package dev.opencode.termux

import android.content.Context
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Process-wide Linux rootfs installer.
 *
 * It is deliberately not owned by an Activity: destroying the UI must not
 * cancel the 89 MB extraction. State and the last error are persisted so a
 * killed process is detected and retried, and the UI can display progress.
 */
object LinuxInstaller {
    const val TAG = "LinuxInstaller"

    private const val PREFS = "linux_install"
    private const val KEY_STATE = "state"
    private const val KEY_MESSAGE = "message"

    const val STATE_IDLE = "idle"
    const val STATE_RUNNING = "running"
    const val STATE_INSTALLED = "installed"
    const val STATE_FAILED = "failed"

    data class State(val state: String, val message: String) {
        val isRunning: Boolean get() = state == STATE_RUNNING
        val isFailed: Boolean get() = state == STATE_FAILED
        val isInstalled: Boolean get() = state == STATE_INSTALLED
    }

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "linux-installer").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    fun state(context: Context): State {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            prefs.getString(KEY_STATE, STATE_IDLE) ?: STATE_IDLE,
            prefs.getString(KEY_MESSAGE, "") ?: ""
        )
    }

    fun addListener(listener: (State) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners -= listener
    }

    /**
     * A persisted RUNNING state after a process restart means the previous
     * install was killed mid-extraction; mark it failed so install() retries.
     */
    fun recoverInterrupted(context: Context) {
        val app = context.applicationContext
        if (state(app).isRunning) {
            persist(app, State(STATE_FAILED, "Installation was interrupted. Retrying..."))
        }
    }

    /**
     * Starts installation if needed. Returns true when a new job was queued.
     * Safe to call from any thread and from multiple activities.
     */
    @Synchronized
    fun install(context: Context, force: Boolean = false): Boolean {
        val app = context.applicationContext
        if (!force && LinuxEnvironment.isInstalled(app)) {
            persist(app, State(STATE_INSTALLED, "Linux environment installed."))
            return false
        }
        if (state(app).isRunning) return false
        persist(app, State(STATE_RUNNING, "Installing the Linux environment..."))
        executor.execute {
            try {
                LinuxEnvironment.prepare(app) { message ->
                    persist(app, State(STATE_RUNNING, message))
                }
                persist(app, State(STATE_INSTALLED, "Linux environment installed."))
            } catch (error: Throwable) {
                Log.e(TAG, "Linux environment installation failed", error)
                persist(app, State(STATE_FAILED, error.message ?: error.javaClass.simpleName))
            }
        }
        return true
    }

    private fun persist(context: Context, state: State) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STATE, state.state)
            .putString(KEY_MESSAGE, state.message)
            .apply()
        listeners.forEach { listener -> runCatching { listener(state) } }
    }
}
