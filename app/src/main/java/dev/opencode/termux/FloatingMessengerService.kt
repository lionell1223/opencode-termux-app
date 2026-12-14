package dev.opencode.termux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/**
 * Floating, interactive terminal surface attached to the same TerminalSession
 * as the main activity. This deliberately renders the emulator view instead
 * of copying terminal output into a plain TextView.
 */
class FloatingMessengerService : Service(), SessionHost.Listener, TerminalViewClient {

    companion object {
        const val ACTION_SHOW = "dev.opencode.termux.FLOAT_SHOW"
        const val ACTION_HIDE = "dev.opencode.termux.FLOAT_HIDE"
        const val ACTION_TOGGLE = "dev.opencode.termux.FLOAT_TOGGLE"
        private const val CHANNEL_ID = "floating_messenger"
        private const val NOTIF_ID = 4207
        private const val REFRESH_MS = 500L

        @Volatile private var running = false
        fun isRunning(): Boolean = running

        fun show(context: Context) {
            val intent = Intent(context, FloatingMessengerService::class.java).setAction(ACTION_SHOW)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun hide(context: Context) {
            context.startService(Intent(context, FloatingMessengerService::class.java).setAction(ACTION_HIDE))
        }

        fun toggle(context: Context) {
            if (running) hide(context) else show(context)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var terminalView: TerminalView? = null
    private var emptyView: TextView? = null
    private var statusView: TextView? = null
    private var expanded = false
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var attachedSession: TerminalSession? = null
    private var requestedInitialSession = false
    private var fontSize = 12

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (expanded) refreshTerminal()
            ui.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification("Interactive terminal companion on"))
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        SessionHost.addListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                teardown()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> {
                if (running && bubbleView != null) {
                    teardown()
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        if (!OverlayPermission.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow display over other apps first", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (bubbleView == null) {
            try {
                attachBubble()
                running = true
                ui.post(refreshRunnable)
            } catch (error: Exception) {
                running = false
                Toast.makeText(this, "Could not show terminal companion: " + error.message, Toast.LENGTH_LONG).show()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        SessionHost.removeListener(this)
        teardown()
        super.onDestroy()
    }

    override fun onSessionsChanged() {
        ui.post { if (expanded) refreshTerminal() }
    }

    override fun onSessionText(id: Long) {
        ui.post {
            val active = SessionHost.peek()?.active()
            if (active?.id == id) terminalView?.onScreenUpdated()
        }
    }

    override fun onBell(id: Long) {
        ui.post {
            if (SessionHost.peek()?.active()?.id == id) {
                Toast.makeText(this, "Terminal bell", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCopy(text: String): Boolean {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Terminal", text))
        return clipboard != null
    }

    override fun onPaste(id: Long) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        val clip = clipboard?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this).toString()
        SessionHost.peek()?.write(id, text)
    }

    private fun teardown() {
        running = false
        ui.removeCallbacks(refreshRunnable)
        try { panelView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        try { bubbleView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        panelView = null
        bubbleView = null
        terminalView = null
        emptyView = null
        statusView = null
        attachedSession = null
        expanded = false
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun attachBubble() {
        val size = dp(56)
        val bubble = TextView(this).apply {
            contentDescription = "Open floating terminal"
            isClickable = true
            text = "⌁"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF238636.toInt())
                setStroke(dp(2), Color.WHITE)
            }
        }
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(120)
        }
        bubbleParams = params

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubble.setOnClickListener { handleBubbleTap() }
        bubble.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6)) moved = true
                    params.x = (startX + dx).coerceIn(0, (resources.displayMetrics.widthPixels - size).coerceAtLeast(0))
                    params.y = (startY + dy).coerceIn(0, (resources.displayMetrics.heightPixels - size).coerceAtLeast(0))
                    runCatching { windowManager?.updateViewLayout(bubble, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        params.x = if (params.x + size / 2 < resources.displayMetrics.widthPixels / 2) {
                            dp(8)
                        } else {
                            (resources.displayMetrics.widthPixels - size - dp(8)).coerceAtLeast(0)
                        }
                        runCatching { windowManager?.updateViewLayout(bubble, params) }
                    } else {
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        windowManager?.addView(bubble, params)
        bubbleView = bubble
    }

    /** Keep a failed popup from turning a bubble tap into a no-op. */
    private fun handleBubbleTap() {
        try {
            togglePanel()
        } catch (error: Exception) {
            Log.e("FloatingTerminal", "Could not open floating terminal panel", error)
            Toast.makeText(this, "Floating panel failed; opening terminal screen.", Toast.LENGTH_LONG).show()
            openFallbackTerminal()
        }
    }

    private fun openFallbackTerminal() {
        SessionHost.request(this, TerminalActivity.MODE_OPENCODE)
        val intent = Intent(this, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_MODE, TerminalActivity.MODE_OPENCODE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { startActivity(intent) }
            .onFailure {
                Log.e("FloatingTerminal", "Could not open terminal fallback", it)
                Toast.makeText(this, "Could not open terminal: ${it.message}", Toast.LENGTH_LONG).show()
            }
    }

    private fun togglePanel() {
        if (expanded) collapsePanel() else expandPanel()
    }

    private fun expandPanel() {
        panelView?.let {
            it.visibility = View.VISIBLE
            expanded = true
            refreshTerminal()
            return
        }
        val metrics = resources.displayMetrics
        val width = (metrics.widthPixels * 0.96f).toInt().coerceAtMost(metrics.widthPixels - dp(8)).coerceAtLeast(dp(240))
        val height = (metrics.heightPixels * 0.68f).toInt().coerceAtMost(metrics.heightPixels - dp(80)).coerceAtLeast(dp(280))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0D1117.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "OpenCode · terminal"
            setTextColor(0xFF3FB950.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusView = TextView(this).apply {
            text = "Looking for active session…"
            setTextColor(0xFF8B949E.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }
        header.addView(title)
        header.addView(statusView)

        val surface = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        terminalView = TerminalView(this, null).apply {
            setTerminalViewClient(this@FloatingMessengerService)
            setTypeface(Typeface.MONOSPACE)
            setTextSize(fontSize)
            isFocusable = true
            isFocusableInTouchMode = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        emptyView = TextView(this).apply {
            text = "No active terminal session. Open OpenCode or a shell first."
            setTextColor(0xFF8B949E.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 12f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        surface.addView(terminalView)
        surface.addView(emptyView)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        fun actionButton(label: String, onClick: () -> Unit): Button =
            Button(this).apply {
                text = label
                textSize = 10f
                isAllCaps = false
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(3)
                }
            }
        actions.addView(actionButton("Start") {
            requestedInitialSession = false
            SessionHost.request(this, TerminalActivity.MODE_OPENCODE)
            statusView?.text = "Starting OpenCode…"
            emptyView?.text = "Starting OpenCode…"
        })
        actions.addView(actionButton("Keyboard") { showTerminalKeyboard() })
        actions.addView(actionButton("Next") { focusNextSession() })
        actions.addView(actionButton("Open app") {
            startActivity(Intent(this, TerminalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        })
        actions.addView(actionButton("Hide") { collapsePanel() })
        actions.addView(actionButton("Close") { teardown(); stopSelf() })

        root.addView(header)
        root.addView(surface)
        root.addView(actions)

        val params = WindowManager.LayoutParams(
            width, height, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        panelParams = params
        try {
            val manager = windowManager ?: error("Window service is unavailable")
            manager.addView(root, params)
            panelView = root
            expanded = true
            root.isFocusableInTouchMode = true
            root.requestFocus()
            refreshTerminal()
        } catch (error: Exception) {
            panelView = null
            expanded = false
            Log.e("FloatingTerminal", "WindowManager rejected floating terminal panel", error)
            Toast.makeText(this, "Floating panel unavailable. Opening terminal screen.", Toast.LENGTH_LONG).show()
            openFallbackTerminal()
        }
    }

    private fun collapsePanel() {
        panelView?.visibility = View.GONE
        expanded = false
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(terminalView?.windowToken, 0)
    }

    private fun refreshTerminal() {
        var host = SessionHost.peek()
        if (host == null) {
            statusView?.text = "Starting OpenCode…"
            showEmptyState("Starting the terminal service…")
            if (!requestedInitialSession) {
                requestedInitialSession = true
                SessionHost.request(this, TerminalActivity.MODE_OPENCODE)
            }
            return
        }

        var active = host.active()
        if (active == null || !active.running) {
            val fallback = host.sessions().lastOrNull { it.running }
            if (fallback != null) {
                host.focus(fallback.id)
                active = host.active()
            }
        }
        if (active == null) {
            statusView?.text = "Starting OpenCode…"
            showEmptyState(host.statusMessage ?: "Launching OpenCode for the first bubble tap…")
            if (!requestedInitialSession) {
                requestedInitialSession = true
                SessionHost.request(this, TerminalActivity.MODE_OPENCODE)
            }
            return
        }

        val session = host.sessionFor(active.id)
        statusView?.text = when {
            session != null && active.running -> active.label + " · live"
            active.running -> active.label + " · starting"
            else -> active.label + " · stopped"
        }
        if (session == null) {
            showEmptyState(
                if (active.running) {
                    host.statusMessage?.takeIf { it.isNotBlank() } ?: "Starting ${active.label}…"
                } else {
                    "${active.label} stopped. Tap Start to launch OpenCode."
                }
            )
            attachedSession = null
            return
        }

        emptyView?.visibility = View.GONE
        terminalView?.visibility = View.VISIBLE
        if (attachedSession !== session) {
            attachedSession = session
            terminalView?.attachSession(session)
            terminalView?.setTerminalCursorBlinkerState(true, true)
            terminalView?.requestFocus()
            terminalView?.post {
                terminalView?.updateSize()
                terminalView?.onScreenUpdated()
            }
        } else {
            terminalView?.onScreenUpdated()
        }
    }

    private fun showEmptyState(message: String) {
        terminalView?.visibility = View.GONE
        emptyView?.visibility = View.VISIBLE
        emptyView?.text = message
    }

    private fun showTerminalKeyboard() {
        terminalView?.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        terminalView?.let { imm?.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun focusNextSession() {
        val host = SessionHost.peek()
        val sessions = host?.sessions().orEmpty()
        if (host == null || sessions.isEmpty()) {
            Toast.makeText(this, "No terminal sessions", Toast.LENGTH_SHORT).show()
            return
        }
        val current = sessions.indexOfFirst { it.id == host.active()?.id }
        host.focus(sessions[(current + 1) % sessions.size].id)
        refreshTerminal()
    }

    override fun onScale(scale: Float): Float {
        fontSize = (fontSize * scale).toInt().coerceIn(7, 28)
        terminalView?.setTextSize(fontSize)
        return 1f
    }

    override fun onSingleTapUp(event: MotionEvent) {
        showTerminalKeyboard()
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = false
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}

    override fun onKeyDown(keyCode: Int, event: KeyEvent, session: TerminalSession): Boolean = false
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = false
    override fun onLongPress(event: MotionEvent): Boolean = false
    override fun readControlKey(): Boolean = false
    override fun readAltKey(): Boolean = false
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false
    override fun onEmulatorSet() {}
    override fun logError(tag: String, message: String) { Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) { Log.i(tag, message) }
    override fun logDebug(tag: String, message: String) { Log.d(tag, message) }
    override fun logVerbose(tag: String, message: String) { Log.v(tag, message) }
    override fun logStackTraceWithMessage(tag: String, message: String, error: Exception) { Log.e(tag, message, error) }
    override fun logStackTrace(tag: String, error: Exception) { Log.e(tag, "Terminal view error", error) }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Terminal companion", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Interactive floating terminal surface"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(content: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, TerminalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hide = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingMessengerService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setContentTitle("OpenCode terminal")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentIntent(open)
            .addAction(0, "Close bubble", hide)
            .setOngoing(true)
            .build()
    }
}
