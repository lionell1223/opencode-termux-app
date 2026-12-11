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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class TerminalActivity : Activity(), TerminalViewClient, TerminalSessionClient {

    companion object {
        private const val TAG = "OpenCodeTerminal"
        const val EXTRA_MODE = "mode"
        const val MODE_OPENCODE = "opencode"
        const val MODE_SHELL = "shell"
        const val MODE_LINUX = LinuxEnvironment.MODE_LINUX
        const val MODE_PYTHON = LinuxEnvironment.MODE_PYTHON
        const val MODE_BOOTSTRAP = LinuxEnvironment.MODE_BOOTSTRAP

        private const val MENU_RESTART_OPENCODE = 1
        private const val MENU_NEW_SHELL = 2
        private const val MENU_PASTE = 3
        private const val MENU_KEYBOARD = 4
        private const val MENU_FONT_UP = 5
        private const val MENU_FONT_DOWN = 6
        private const val MENU_DIAGNOSTICS = 7
        private const val MENU_ABOUT = 8
        private const val MENU_LINUX_SHELL = 9
        private const val MENU_PYTHON_REPL = 10
        private const val MENU_GRANT_STORAGE = 11
        private const val MENU_BOOTSTRAP_PYTHON = 12
        private const val MENU_PROCESS_LIST = 13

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
    private var linuxPrepared: LinuxEnvironment.Prepared? = null
    private var session: TerminalSession? = null
    private var currentMode = MODE_OPENCODE
    private var fontSize = DEFAULT_FONT_SIZE
    private var linuxRequestId = 0
    private var pendingInput: String? = null
    private val linuxWorker: ExecutorService = Executors.newSingleThreadExecutor()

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
        linuxRequestId++
        linuxWorker.shutdownNow()
        ui.removeCallbacksAndMessages(null)
        if (isFinishing) {
            session?.finishIfRunning()
            session = null
        }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == StorageAccess.REQUEST_CODE) {
            val granted = StorageAccess.hasAccess(this)
            Toast.makeText(
                this,
                if (granted) "File access granted. Reopen the Linux shell to mount /sdcard."
                else "File access was not granted.",
                Toast.LENGTH_LONG
            ).show()
        }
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
        if (mode == MODE_LINUX || mode == MODE_PYTHON || mode == MODE_BOOTSTRAP) {
            startLinuxSession(mode)
            return
        }

        linuxRequestId++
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
                val cleanup = OpenCodeService.cleanup()
                if (cleanup.killedPids.isNotEmpty()) {
                    showBanner(
                        "Stopped stale OpenCode server (pid ${cleanup.killedPids.joinToString()}).",
                        keepVisible = false
                    )
                }
                if (!cleanup.portFree) {
                    showBanner(
                        "Port ${OpenCodeService.MANAGED_PORT} is in use by another process. " +
                            "Close the other OpenCode instance or run: opencode service set port <port>",
                        keepVisible = true
                    )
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
                showBanner(banner, keepVisible = true)
            }
        } catch (error: Exception) {
            showFatalError("Unable to start the Android terminal shell", error)
        }
    }

    private fun startLinuxSession(mode: String) {
        val requestId = ++linuxRequestId
        val label = when (mode) {
            MODE_PYTHON -> "Python"
            MODE_BOOTSTRAP -> "Python bootstrap"
            else -> "Linux shell"
        }
        showBanner("Preparing the Linux environment. First use extracts the bundled rootfs.", true)
        titleView.text = "$label (preparing)"
        linuxWorker.execute {
            try {
                val linux = LinuxEnvironment.prepare(applicationContext) { message ->
                    ui.post {
                        if (requestId == linuxRequestId && !isFinishing && !isDestroyed) {
                            errorBanner.text = message
                        }
                    }
                }
                ui.post {
                    if (requestId != linuxRequestId || isFinishing || isDestroyed) return@post
                    linuxPrepared = linux
                    try {
                        val selection = RuntimeManager.select(
                            applicationContext,
                            RuntimeManager.isRootModeEnabled(applicationContext)
                        )
                        val newSession = sessionManager.startLinux(linux, mode, selection, this)
                        attachSession(newSession, "$label (${selection.kind.label})")
                        val warnings = linux.warnings + selection.warnings
                        if (warnings.isEmpty()) {
                            errorBanner.visibility = View.GONE
                            val hint = when (mode) {
                                MODE_BOOTSTRAP ->
                                    "Bootstrap running. It installs Python, pip, build tools and the baseline packages."
                                else ->
                                    "Linux ready. Try: python3, bash /sdcard/script.sh, nano /sdcard/notes.txt"
                            }
                            showBanner(hint, keepVisible = false)
                        } else {
                            showBanner(warnings.joinToString(" "), keepVisible = true)
                        }
                    } catch (error: Exception) {
                        showFatalError("Unable to start the Linux environment", error)
                    }
                }
            } catch (error: Exception) {
                ui.post {
                    if (requestId == linuxRequestId && !isFinishing && !isDestroyed) {
                        showFatalError("Unable to prepare the Linux environment", error)
                    }
                }
            }
        }
    }

    private fun attachSession(newSession: TerminalSession, label: String) {
        session?.finishIfRunning()
        session = newSession
        terminalView.attachSession(newSession)
        terminalView.requestFocus()
        terminalView.post { terminalView.updateSize() }
        titleView.text = label
        pendingInput?.let { input ->
            pendingInput = null
            ui.postDelayed({
                if (session === newSession && !isFinishing && !isDestroyed) {
                    val bytes = input.toByteArray(StandardCharsets.UTF_8)
                    newSession.write(bytes, 0, bytes.size)
                }
            }, 400)
        }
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
        menu.menu.add(0, MENU_LINUX_SHELL, 1, "Open Linux shell (Python/nano)")
        menu.menu.add(0, MENU_PYTHON_REPL, 2, "Python REPL")
        menu.menu.add(0, MENU_BOOTSTRAP_PYTHON, 3, "Bootstrap Python")
        menu.menu.add(0, MENU_PROCESS_LIST, 4, "All processes (ADB/Shizuku)")
        menu.menu.add(0, MENU_NEW_SHELL, 5, "Open Android shell")
        menu.menu.add(0, MENU_GRANT_STORAGE, 6, "Grant file access")
        menu.menu.add(0, MENU_PASTE, 7, "Paste")
        menu.menu.add(0, MENU_KEYBOARD, 8, "Keyboard")
        menu.menu.add(0, MENU_FONT_UP, 9, "Font size +")
        menu.menu.add(0, MENU_FONT_DOWN, 10, "Font size -")
        menu.menu.add(0, MENU_DIAGNOSTICS, 11, "Diagnostics")
        menu.menu.add(0, MENU_ABOUT, 12, "About")

        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_RESTART_OPENCODE -> {
                    startRequestedSession(MODE_OPENCODE)
                    true
                }
                MENU_LINUX_SHELL -> {
                    startRequestedSession(MODE_LINUX)
                    true
                }
                MENU_PYTHON_REPL -> {
                    startRequestedSession(MODE_PYTHON)
                    true
                }
                MENU_BOOTSTRAP_PYTHON -> {
                    startRequestedSession(MODE_BOOTSTRAP)
                    true
                }
                MENU_PROCESS_LIST -> {
                    showProcessVisibility()
                    true
                }
                MENU_NEW_SHELL -> {
                    startRequestedSession(MODE_SHELL)
                    true
                }
                MENU_GRANT_STORAGE -> {
                    showStorageAccessDialog()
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

    private fun showProcessVisibility() {
        val rish = ProcessVisibility.findRish()
        val rootAvailable = RuntimeManager.isRootAvailable()
        val message = buildString {
            append(ProcessVisibility.adbInstructions())
            append("\n\nRoot available (su): ")
            append(if (rootAvailable) "yes - enable Root mode on the main screen for chroot ps -A." else "no")
            append("\nrish: ")
            append(rish?.absolutePath ?: "not found")
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Process visibility")
            .setMessage(message)
            .setNegativeButton("Close", null)
        if (rish != null) {
            builder.setPositiveButton("Run ps -A via rish") { _, _ ->
                pendingInput = ProcessVisibility.psAllCommand(true) + "\n"
                startRequestedSession(MODE_SHELL)
            }
        } else {
            builder.setPositiveButton("Open Android shell") { _, _ ->
                pendingInput = "ps -A\n"
                startRequestedSession(MODE_SHELL)
            }
        }
        builder.show()
    }

    private fun showStorageAccessDialog() {
        AlertDialog.Builder(this)
            .setTitle("File access")
            .setMessage(
                StorageAccess.describe(this) +
                    "\n\nAll-files access lets the Linux environment mount your shared " +
                    "storage at /sdcard so Python, shell scripts and nano can work with " +
                    "your documents, downloads and projects."
            )
            .setPositiveButton("Continue") { _, _ -> StorageAccess.request(this) }
            .setNegativeButton("Cancel", null)
            .show()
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
            "Environment could not be prepared.\n\nnativeLibraryDir: ${applicationInfo.nativeLibraryDir}\n" +
                StorageAccess.describe(this)
        } else {
            Diagnostics.describe(this, env, currentMode, linuxPrepared)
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
                    "inside an embedded Termux-style terminal. The optional Linux environment " +
                    "uses PRoot with an Alpine rootfs and includes Python 3, pip, bash, nano, git " +
                    "and curl. It can mount shared storage at /sdcard when all-files access is granted.\n\n" +
                    "Terminal engine: termux/termux-app terminal-emulator and terminal-view " +
                    "modules. Native binary: Hope2333/opencode-termux. " +
                    "OpenCode: anomalyco/opencode. PRoot: termux/proot. " +
                    "Alpine Linux and packages: alpinelinux.org.\n\n" +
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

    private fun modeLabel(mode: String): String {
        return when (mode) {
            MODE_LINUX -> "Linux shell"
            MODE_PYTHON -> "Python"
            MODE_BOOTSTRAP -> "Python bootstrap"
            MODE_SHELL -> "Android shell"
            else -> "OpenCode"
        }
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
            titleView.text = if (TextUtils.isEmpty(title)) modeLabel(currentMode) else title
        }
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        if (finishedSession !== session) return
        ui.post {
            val status = finishedSession.exitStatus
            titleView.text = "${modeLabel(currentMode)} (exited)"
            showBanner(
                "Process ended with status $status. Use Menu to restart or open another shell.",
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
