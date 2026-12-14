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
import android.util.TypedValue
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Messenger-style floating bubble. Tap to expand a live transcript panel while coding.
 * Requires SYSTEM_ALERT_WINDOW (draw over other apps).
 */
class FloatingMessengerService : Service() {

    companion object {
        const val ACTION_SHOW = "dev.opencode.termux.FLOAT_SHOW"
        const val ACTION_HIDE = "dev.opencode.termux.FLOAT_HIDE"
        const val ACTION_TOGGLE = "dev.opencode.termux.FLOAT_TOGGLE"
        private const val CHANNEL_ID = "floating_messenger"
        private const val NOTIF_ID = 4207
        private const val REFRESH_MS = 900L

        @Volatile
        private var running = false

        fun isRunning(): Boolean = running

        fun show(context: Context) {
            val i = Intent(context, FloatingMessengerService::class.java).setAction(ACTION_SHOW)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun hide(context: Context) {
            val i = Intent(context, FloatingMessengerService::class.java).setAction(ACTION_HIDE)
            context.startService(i)
        }

        fun toggle(context: Context) {
            if (running) hide(context) else show(context)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var transcriptView: TextView? = null
    private var transcriptScroll: ScrollView? = null
    private var inputView: EditText? = null
    private var statusView: TextView? = null
    private var expanded = false
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (expanded) refreshTranscript()
            ui.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification("Terminal companion on"))
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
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
                Toast.makeText(this, "Could not show floating companion: " + error.message, Toast.LENGTH_LONG).show()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        running = false
        ui.removeCallbacks(refreshRunnable)
        try {
            panelView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            bubbleView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {
        }
        panelView = null
        bubbleView = null
        transcriptView = null
        transcriptScroll = null
        inputView = null
        statusView = null
        expanded = false
    }

    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun attachBubble() {
        val size = dp(56)
        val bubble = TextView(this).apply {
            text = "›"
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF3FB950.toInt())
                setStroke(dp(2), Color.WHITE)
            }
            setPadding(0, 0, 0, 0)
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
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
        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    params.x = (startX + dx).coerceIn(0, (resources.displayMetrics.widthPixels - size).coerceAtLeast(0))
                    params.y = (startY + dy).coerceIn(0, (resources.displayMetrics.heightPixels - size).coerceAtLeast(0))
                    try {
                        windowManager?.updateViewLayout(bubble, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }

        windowManager?.addView(bubble, params)
        bubbleView = bubble
    }

    private fun togglePanel() {
        if (expanded) {
            collapsePanel()
        } else {
            expandPanel()
        }
    }

    private fun expandPanel() {
        if (panelView != null) {
            panelView?.visibility = View.VISIBLE
            expanded = true
            refreshTranscript()
            return
        }
        val density = resources.displayMetrics
        val width = (density.widthPixels * 0.92f).toInt().coerceAtMost((density.widthPixels - dp(16)).coerceAtLeast(dp(220))).coerceAtLeast(dp(220))
        val height = (density.heightPixels * 0.50f).toInt().coerceAtMost((density.heightPixels - dp(96)).coerceAtLeast(dp(220))).coerceAtLeast(dp(220))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0D1117.toInt())
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "Terminal companion · live"
            setTextColor(0xFF3FB950.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusView = TextView(this).apply {
            text = "…"
            setTextColor(0xFF8B949E.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }
        header.addView(title)
        header.addView(statusView)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        transcriptView = TextView(this).apply {
            setTextColor(0xFFE6EDF3.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            text = "Waiting for session…"
        }
        scroll.addView(transcriptView)
        transcriptScroll = scroll

        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        inputView = EditText(this).apply {
            hint = "Send input to active terminal session"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            textSize = 12f
            setTextColor(0xFFE6EDF3.toInt())
            setHintTextColor(0xFF8B949E.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(6)
            }
        }
        val sendButton = Button(this).apply {
            text = "Send"
            textSize = 11f
            setOnClickListener { sendInput() }
        }
        composer.addView(inputView)
        composer.addView(sendButton)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        fun actionBtn(label: String, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
            }
        }
        actions.addView(actionBtn("Save") { saveCurrent() })
        actions.addView(actionBtn("Next session") { focusNextSession() })
        actions.addView(actionBtn("Open app") {
            val i = Intent(this, TerminalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(i)
        })
        actions.addView(actionBtn("Hide") { collapsePanel() })
        actions.addView(actionBtn("Close") {
            teardown()
            stopSelf()
        })

        root.addView(header)
        root.addView(scroll)
        root.addView(composer)
        root.addView(actions)

        val params = WindowManager.LayoutParams(
            width,
            height,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(72)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        panelParams = params
        windowManager?.addView(root, params)
        panelView = root
        expanded = true
        refreshTranscript()
    }

    private fun collapsePanel() {
        panelView?.visibility = View.GONE
        expanded = false
    }

    private fun refreshTranscript() {
        val host = SessionHost.peek()
        val active = host?.active()
        val running = active?.running == true
        statusView?.text = if (active == null) "no session" else "${active.label} ${if (running) "• live" else "• stopped"}"
        val text = if (active == null) {
            "No active terminal session.\nOpen OpenCode or a shell, then tap the bubble."
        } else {
            host.transcript(active.id).takeLast(12_000).ifBlank { "(waiting for terminal output)" }
        }
        transcriptView?.text = text
        transcriptScroll?.post { transcriptScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sendInput() {
        val host = SessionHost.peek()
        val active = host?.active()
        val value = inputView?.text?.toString().orEmpty()
        if (active == null) {
            Toast.makeText(this, "No active terminal session", Toast.LENGTH_SHORT).show()
            return
        }
        if (value.isBlank()) return
        if (host.write(active.id, value + "\n")) {
            inputView?.text?.clear()
            refreshTranscript()
        } else {
            Toast.makeText(this, "The selected session is not running", Toast.LENGTH_SHORT).show()
        }
    }

    private fun focusNextSession() {
        val host = SessionHost.peek()
        val sessions = host?.sessions().orEmpty()
        if (host == null || sessions.isEmpty()) {
            Toast.makeText(this, "No terminal sessions", Toast.LENGTH_SHORT).show()
            return
        }
        if (sessions.size == 1) {
            Toast.makeText(this, "Only one terminal session is open", Toast.LENGTH_SHORT).show()
            return
        }
        val current = sessions.indexOfFirst { it.id == host.active()?.id }
        host.focus(sessions[(current + 1) % sessions.size].id)
        refreshTranscript()
    }

    private fun saveCurrent() {
        val host = SessionHost.peek()
        val active = host?.active()
        if (active == null) {
            Toast.makeText(this, "No session to save", Toast.LENGTH_SHORT).show()
            return
        }
        val text = host.transcript(active.id)
        if (text.isBlank()) {
            Toast.makeText(this, "Transcript empty", Toast.LENGTH_SHORT).show()
            return
        }
        val conv = ConversationStore.save(this, text = text, mode = active.mode)
        Toast.makeText(this, "Saved: ${conv.title}", Toast.LENGTH_SHORT).show()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Terminal companion",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live terminal output and input while coding"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(content: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, TerminalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hide = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingMessengerService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("OpenCode messenger")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentIntent(open)
            .addAction(0, "Close bubble", hide)
            .setOngoing(true)
            .build()
    }
}
