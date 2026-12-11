package dev.opencode.termux

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.nio.charset.StandardCharsets

class TerminalActivity : Activity(), TerminalViewClient, TerminalSessionClient {

    companion object {
        private const val TAG = "OpenCodeTerminal"
        const val EXTRA_MODE = "mode"
        const val MODE_OPENCODE = "opencode"
        const val MODE_SHELL = "shell"

        private const val MENU_RESTART_OPENCODE = 1
        private const val MENU_NEW_SHELL = 2
        private const val MENU_PASTE = 3
        private const val MENU_KEYBOARD = 4
        private const val MENU_FONT_UP = 5
        private const val MENU_FONT_DOWN = 6
        private const val MENU_DIAGNOSTICS = 7
        private const val MENU_ABOUT = 8

        private const val MIN_FONT_SIZE = 10
        private const val MAX_FONT_SIZE = 28
        private const val DEFAULT_FONT_SIZE = 14
    }

    private lateinit var terminalView: TerminalView
    private lateinit var titleView: TextView
    private lateinit var errorBanner: TextView
    private lateinit var keysContainer: LinearLayout
    private lateinit var menuButton: Button
    private lateinit var keyboardButton: Button
    private lateinit var pasteButton: Button

    private lateinit var sessionManager: SessionManager
    private var prepared: OpenCodeEnvironment.Prepared? = null
    private var session: TerminalSession? = null
    private var currentMode = MODE_OPENCODE
    private var fontSize = DEFAULT_FONT_SIZE

    private var ctrlDown = false
    private var altDown = false
    private var ctrlButton: Button? = null
    private var altButton: Button? = null

    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_terminal)

        terminalView = findViewById(R.id.terminal_view)
        titleView = findViewById(R.id.terminal_title)
        errorBanner = findViewById(R.id.terminal_banner)
        keysContainer = findViewById(R.id.extra_keys)
        menuButton = findViewById(R.id.button_menu)
        keyboardButton = findViewById(R.id.button_keyboard)
        pasteButton = findViewById(R.id.button_paste)

        sessionManager = SessionManager(this)
        fontSize = getSharedPreferences("terminal_ui", MODE_PRIVATE)
            .getInt("font_size", DEFAULT_FONT_SIZE)
            .coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

        terminalView.setTerminalViewClient(this)
        terminalView.setTextSize(fontSize)
        terminalView.setTypeface(Typeface.MONOSPACE)
        terminalView.requestFocus()

        keyboardButton.setOnClickListener { showKeyboard() }
        pasteButton.setOnClickListener { pasteFromClipboard() }
        menuButton.setOnClickListener { showMenu() }
        errorBanner.setOnClickListener { errorBanner.visibility = View.GONE }

        buildExtraKeys()

        currentMode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_OPENCODE
        startRequestedSession(currentMode)
    }

    override fun onResume() {
        super.onResume()
        terminalView.setTerminalCursorBlinkerState(true, true)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        if (isFinishing) {
            session?.finishIfRunning()
            session = null
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android 13")
    override fun onBackPressed() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (imm?.hideSoftInputFromWindow(terminalView.windowToken, 0) == true) {
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun startRequestedSession(mode: String) {
        currentMode = mode
        val env = try {
            OpenCodeEnvironment.prepare(this)
        } catch (error: Exception) {
            showFatalError("OpenCode Termux setup failed", error)
            return
        }
        prepared = env

        when {
            mode == MODE_SHELL -> startShell(env, banner = null)
            !env.isReady -> {
                val detail = buildString {
                    append("OpenCode cannot start on this device.\n\n")
                    env.fatalIssues.forEach { append("• ").append(it).append('\n') }
                    append("\nA diagnostic Android shell has been opened instead. ")
                    append("Use Menu > Diagnostics to copy details.")
                }
                showBanner(detail.replace("\n", " ").trim(), keepVisible = true)
                startShell(env, banner = detail)
            }
            else -> {
                if (env.warnings.isNotEmpty()) {
                    showBanner(env.warnings.joinToString(" "), keepVisible = false)
                }
                try {
                    val opened = sessionManager.startOpenCode(env, this)
                    attachSession(opened, "OpenCode")
                } catch (error: Exception) {
                    val detail = "OpenCode failed to launch: ${error.message}"
                    showBanner(detail, keepVisible = false)
                    startShell(env, banner = detail)
                }
            }
        }
    }

    private fun startShell(env: OpenCodeEnvironment.Prepared, banner: String?) {
        try {
            val shell = sessionManager.startShell(env, this)
            attachSession(shell, "Android shell")
            if (!banner.isNullOrBlank()) {
                appendBanner(shell, banner)
            }
        } catch (error: Exception) {
            showFatalError("Unable to start the Android terminal shell", error)
        }
    }

    private fun attachSession(newSession: TerminalSession, label: String) {
        session?.finishIfRunning()
        session = newSession
        terminalView.attachSession(newSession)
        terminalView.requestFocus()
        terminalView.post { terminalView.updateSize() }
        titleView.text = label
    }

    private fun appendBanner(target: TerminalSession, message: String) {
        ui.postDelayed({
            if (session !== target) return@postDelayed
            val text = "\r\n[OpenCode Termux] " +
                message.replace("\r\n", "\n").replace("\n", "\r\n") +
                "\r\n\r\n"
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            target.write(bytes, 0, bytes.size)
        }, 900)
    }

    private fun showFatalError(title: String, error: Throwable) {
        Log.e(TAG, title, error)
        val message = buildString {
            append(error.message ?: error.javaClass.simpleName)
            append("\n\n")
            append("Native dir: ")
            append(applicationInfo.nativeLibraryDir ?: "<null>")
        }
        showBanner(message.replace("\n", " "), keepVisible = true)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Copy details") { _, _ -> copyToClipboard(message) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showBanner(message: String, keepVisible: Boolean) {
        errorBanner.text = message
        errorBanner.visibility = View.VISIBLE
        errorBanner.isClickable = !keepVisible
    }

    private fun showKeyboard() {
        terminalView.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun pasteFromClipboard() {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = manager?.primaryClip
        if (clip == null || clip.itemCount == 0) {
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val text = clip.getItemAt(0).coerceToText(this).toString()
        if (text.isEmpty()) return
        sendText(text)
    }

    private fun sendText(text: String) {
        val target = session
        if (target == null) {
            Toast.makeText(this, "Terminal is starting", Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        target.write(bytes, 0, bytes.size)
        terminalView.requestFocus()
    }

    private fun copySelectionToClipboard(): Boolean {
        val selected = terminalView.selectedText
        if (selected.isNullOrEmpty()) return false
        copyToClipboard(selected)
        Toast.makeText(this, "Copied selection", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun copyToClipboard(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("OpenCode Termux", text))
    }

    private fun showMenu() {
        val menu = PopupMenu(this, menuButton)
        menu.menu.add(0, MENU_RESTART_OPENCODE, 0, "Restart OpenCode")
        menu.menu.add(0, MENU_NEW_SHELL, 1, "Open Android shell")
        menu.menu.add(0, MENU_PASTE, 2, "Paste")
        menu.menu.add(0, MENU_KEYBOARD, 3, "Keyboard")
        menu.menu.add(0, MENU_FONT_UP, 4, "Font size +")
        menu.menu.add(0, MENU_FONT_DOWN, 5, "Font size -")
        menu.menu.add(0, MENU_DIAGNOSTICS, 6, "Diagnostics")
        menu.menu.add(0, MENU_ABOUT, 7, "About")

        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_RESTART_OPENCODE -> {
                    startRequestedSession(MODE_OPENCODE)
                    true
                }
                MENU_NEW_SHELL -> {
                    startRequestedSession(MODE_SHELL)
                    true
                }
                MENU_PASTE -> {
                    pasteFromClipboard()
                    true
                }
                MENU_KEYBOARD -> {
                    showKeyboard()
                    true
                }
                MENU_FONT_UP -> {
                    changeFontSize(1)
                    true
                }
                MENU_FONT_DOWN -> {
                    changeFontSize(-1)
                    true
                }
                MENU_DIAGNOSTICS -> {
                    showDiagnostics()
                    true
                }
                MENU_ABOUT -> {
                    showAbout()
                    true
                }
                else -> false
            }
        }
        menu.show()
    }

    private fun changeFontSize(delta: Int) {
        val next = (fontSize + delta).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
        if (next == fontSize) return
        fontSize = next
        terminalView.setTextSize(fontSize)
        getSharedPreferences("terminal_ui", MODE_PRIVATE).edit()
            .putInt("font_size", fontSize)
            .apply()
    }

    private fun showDiagnostics() {
        val env = prepared ?: runCatching { OpenCodeEnvironment.prepare(this) }.getOrNull()
        val message = if (env == null) {
            "Environment could not be prepared.\n\nnativeLibraryDir: ${applicationInfo.nativeLibraryDir}"
        } else {
            Diagnostics.describe(this, env, currentMode)
        }
        AlertDialog.Builder(this)
            .setTitle("Diagnostics")
            .setMessage(message)
            .setPositiveButton("Copy") { _, _ -> copyToClipboard(message) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("About OpenCode Termux")
            .setMessage(
                "OpenCode Termux runs the native Android/aarch64 OpenCode binary " +
                    "inside an embedded Termux-style terminal. No Termux installation, " +
                    "PRoot, or root is required for the default native path.\n\n" +
                    "Terminal engine: termux/termux-app terminal-emulator and terminal-view " +
                    "modules. Native binary: Hope2333/opencode-termux. " +
                    "OpenCode: anomalyco/opencode.\n\n" +
                    "License: GPL-3.0-only for this application. " +
                    "Third-party licenses are in NOTICE and third_party/."
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun buildExtraKeys() {
        addKey("ESC", "\u001b")
        addKey("TAB", "\t")
        ctrlButton = addToggle("CTRL") { ctrlDown = !ctrlDown; refreshModifierButtons() }
        altButton = addToggle("ALT") { altDown = !altDown; refreshModifierButtons() }
        addKey("←", "\u001b[D")
        addKey("↑", "\u001b[A")
        addKey("↓", "\u001b[B")
        addKey("→", "\u001b[C")
        addKey("HOME", "\u001b[H")
        addKey("END", "\u001b[F")
        addKey("PGUP", "\u001b[5~")
        addKey("PGDN", "\u001b[6~")
        addKey("^C", "\u0003")
        addKey("^D", "\u0004")
        addKey("|", "|")
        addKey("~", "~")
        addKey("/", "/")
        addKey("-", "-")
    }

    private fun addKey(label: String, value: String): Button {
        val button = newKeyButton(label)
        button.setOnClickListener { sendText(value) }
        keysContainer.addView(button)
        return button
    }

    private fun addToggle(label: String, onToggle: () -> Unit): Button {
        val button = newKeyButton(label)
        button.setOnClickListener {
            onToggle()
            terminalView.requestFocus()
        }
        keysContainer.addView(button)
        return button
    }

    private fun newKeyButton(label: String): Button {
        val button = Button(this)
        button.text = label
        button.isAllCaps = false
        button.textSize = 12f
        button.typeface = Typeface.MONOSPACE
        button.setTextColor(getColor(R.color.key_text))
        button.background = getDrawable(R.drawable.bg_key)
        button.minWidth = 0
        button.minimumWidth = 0
        button.minHeight = 0
        button.minimumHeight = 0
        button.setPadding(0, 0, 0, 0)
        button.stateListAnimator = null
        button.isFocusable = false
        button.isFocusableInTouchMode = false
        button.contentDescription = label
        val params = LinearLayout.LayoutParams(dp(if (label.length > 3) 58 else 44), dp(36))
        params.setMargins(dp(2), 0, dp(2), 0)
        button.layoutParams = params
        return button
    }

    private fun refreshModifierButtons() {
        ctrlButton?.isSelected = ctrlDown
        altButton?.isSelected = altDown
    }

    private fun dp(value: Int): Int {
        return Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value.toFloat(),
                resources.displayMetrics
            )
        )
    }

    // TerminalViewClient

    override fun onScale(scale: Float): Float {
        return 1f
    }

    override fun onSingleTapUp(event: MotionEvent) {
        showKeyboard()
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false

    override fun shouldEnforceCharBasedInput(): Boolean = false

    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

    override fun isTerminalViewSelected(): Boolean = true

    override fun copyModeChanged(copyMode: Boolean) {}

    override fun onKeyDown(keyCode: Int, event: KeyEvent, session: TerminalSession): Boolean {
        if (keyCode == KeyEvent.KEYCODE_V && event.isCtrlPressed && event.isShiftPressed) {
            pasteFromClipboard()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_C && event.isCtrlPressed && event.isShiftPressed) {
            if (copySelectionToClipboard()) return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = false

    override fun onLongPress(event: MotionEvent): Boolean = false

    override fun readControlKey(): Boolean = ctrlDown

    override fun readAltKey(): Boolean = altDown

    override fun readShiftKey(): Boolean = false

    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false

    override fun onEmulatorSet() {
        terminalView.setTerminalCursorBlinkerState(true, true)
    }

    override fun logError(tag: String, message: String) {
        Log.e(TAG, "$tag: $message")
    }

    override fun logWarn(tag: String, message: String) {
        Log.w(TAG, "$tag: $message")
    }

    override fun logInfo(tag: String, message: String) {
        Log.i(TAG, "$tag: $message")
    }

    override fun logDebug(tag: String, message: String) {
        Log.d(TAG, "$tag: $message")
    }

    override fun logVerbose(tag: String, message: String) {
        Log.v(TAG, "$tag: $message")
    }

    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
        Log.e(TAG, "$tag: $message", e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        Log.e(TAG, tag, e)
    }

    // TerminalSessionClient

    override fun onTextChanged(changedSession: TerminalSession) {
        if (changedSession === session) {
            terminalView.post { terminalView.onScreenUpdated() }
        }
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        if (changedSession !== session) return
        val title = changedSession.title
        ui.post {
            titleView.text = if (TextUtils.isEmpty(title)) "OpenCode" else title
        }
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        if (finishedSession !== session) return
        ui.post {
            val status = finishedSession.exitStatus
            titleView.text = "OpenCode (exited)"
            showBanner(
                "Process ended with status $status. Use Menu > Restart OpenCode or Open Android shell.",
                keepVisible = false
            )
        }
    }

    override fun onCopyTextToClipboard(changedSession: TerminalSession, text: String) {
        if (text.isNotEmpty()) {
            copyToClipboard(text)
            ui.post {
                Toast.makeText(this, "Copied selection", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onPasteTextFromClipboard(changedSession: TerminalSession) {
        pasteFromClipboard()
    }

    override fun onBell(changedSession: TerminalSession) {}

    override fun onColorsChanged(changedSession: TerminalSession) {
        terminalView.postInvalidate()
    }

    override fun onTerminalCursorStateChange(state: Boolean) {
        terminalView.setTerminalCursorBlinkerState(true, true)
    }

    override fun getTerminalCursorStyle(): Int? = null
}
