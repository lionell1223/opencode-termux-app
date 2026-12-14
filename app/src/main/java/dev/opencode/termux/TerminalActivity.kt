package dev.opencode.termux

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

class TerminalActivity : Activity(), TerminalViewClient {

    companion object {
        private const val TAG = "OpenCodeTerminal"
        const val EXTRA_MODE = "mode"
        const val EXTRA_INPUT = "input"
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
        private const val MENU_CLOSE = 14
        private const val MENU_SHARE = 15
        private const val MENU_COMMAND = 16
        private const val MENU_SAVE_CONVERSATION = 17
        private const val MENU_EXPORT_CONVERSATION = 18
        private const val MENU_IMPORT_CONVERSATION = 19
        private const val MENU_FLOATING_MESSENGER = 20
        private const val MENU_SAVED_CONVERSATIONS = 21
        private const val REQUEST_EXPORT_CONVERSATION = 4301
        private const val REQUEST_IMPORT_CONVERSATION = 4302
    }

    private var pendingExportText: String? = null


    private lateinit var terminalView: TerminalView
    private lateinit var titleView: TextView
    private lateinit var errorBanner: TextView
    private lateinit var keysContainer: LinearLayout
    private lateinit var tabsContainer: LinearLayout
    private lateinit var menuButton: Button
    private lateinit var keyboardButton: Button
    private lateinit var pasteButton: Button

    private var prepared: OpenCodeEnvironment.Prepared? = null
    private var fontSize = FontScale.DEFAULT
    private var tabSignature = ""
    private var shownStatus: String? = null

    private var ctrlDown = false
    private var altDown = false
    private var ctrlLocked = false
    private var altLocked = false
    private var ctrlButton: Button? = null
    private var altButton: Button? = null

    private val sessionListener = object : SessionHost.Listener {
        override fun onSessionsChanged() {
            if (!isFinishing && !isDestroyed) renderSessions()
        }

        override fun onSessionText(id: Long) {
            val host = SessionHost.peek() ?: return
            if (host.active()?.id == id && !isFinishing && !isDestroyed) {
                terminalView.onScreenUpdated()
            }
        }

        override fun onBell(id: Long) {
            if (!isFinishing && !isDestroyed) showBanner("Bell from session $id", keepVisible = false)
        }

        override fun onCopy(text: String): Boolean {
            copyToClipboard(text)
            return true
        }

        override fun onPaste(id: Long) {
            val host = SessionHost.peek() ?: return
            if (host.active()?.id == id) pasteFromClipboard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_terminal)

        terminalView = findViewById(R.id.terminal_view)
        titleView = findViewById(R.id.terminal_title)
        errorBanner = findViewById(R.id.terminal_banner)
        keysContainer = findViewById(R.id.extra_keys)
        tabsContainer = findViewById(R.id.session_tabs)
        menuButton = findViewById(R.id.button_menu)
        keyboardButton = findViewById(R.id.button_keyboard)
        pasteButton = findViewById(R.id.button_paste)
        findViewById<Button>(R.id.button_new_session).setOnClickListener { showNewSessionDialog() }

        fontSize = getSharedPreferences(SessionHost.PREFS, MODE_PRIVATE)
            .getInt("font_size", FontScale.DEFAULT)
            .coerceIn(FontScale.MIN, FontScale.MAX)

        terminalView.setTerminalViewClient(this)
        terminalView.setTextSize(fontSize)
        terminalView.setTypeface(Typeface.MONOSPACE)
        terminalView.requestFocus()

        keyboardButton.setOnClickListener { showKeyboard() }
        pasteButton.setOnClickListener { pasteFromClipboard() }
        menuButton.setOnClickListener { showMenu() }
        errorBanner.setOnClickListener { errorBanner.visibility = View.GONE }

        buildExtraKeys()

        val mode = intent?.getStringExtra(EXTRA_MODE)
        if (mode != null) {
            SessionHost.request(this, mode, intent?.getStringExtra(EXTRA_INPUT))
            intent.removeExtra(EXTRA_MODE)
            intent.removeExtra(EXTRA_INPUT)
        } else {
            SessionHost.request(this)
        }
    }

    override fun onStart() {
        super.onStart()
        SessionHost.addListener(sessionListener)
        renderSessions()
    }

    override fun onResume() {
        super.onResume()
        terminalView.setTerminalCursorBlinkerState(true, true)
    }

    override fun onStop() {
        SessionHost.removeListener(sessionListener)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: return
        SessionHost.request(this, mode, intent.getStringExtra(EXTRA_INPUT))
        intent.removeExtra(EXTRA_MODE)
        intent.removeExtra(EXTRA_INPUT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQUEST_EXPORT_CONVERSATION -> {
                val text = pendingExportText
                pendingExportText = null
                if (text == null) return
                val ok = ConversationStore.exportText(this, uri, text)
                Toast.makeText(this, if (ok) "Exported" else "Export failed", Toast.LENGTH_LONG).show()
            }
            REQUEST_IMPORT_CONVERSATION -> {
                val conv = ConversationStore.importFromUri(this, uri)
                Toast.makeText(
                    this,
                    if (conv != null) "Imported: ${conv.title}" else "Import failed",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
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
                if (granted) "File access granted. New Linux sessions mount /sdcard."
                else "File access was not granted.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @Deprecated("Deprecated in Android 13")
    override fun onBackPressed() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (imm?.hideSoftInputFromWindow(terminalView.windowToken, 0) == true) return
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun renderSessions() {
        val host = SessionHost.peek()
        if (host == null) {
            titleView.text = "Starting"
            return
        }
        val sessions = host.sessions()
        val active = host.active()
        val signature = sessions.joinToString("|") { "${it.id}:${it.label}:${it.id == active?.id}" }
        if (signature != tabSignature) {
            tabSignature = signature
            rebuildTabs(host, sessions, active?.id ?: -1)
        }
        titleView.text = active?.label ?: "No session"
        val session = active?.let { host.sessionFor(it.id) }
        if (session != null && terminalView.currentSession !== session) {
            terminalView.attachSession(session)
            terminalView.requestFocus()
            terminalView.post { terminalView.updateSize() }
        }
        val status = host.statusMessage
        if (!status.isNullOrBlank() && status != shownStatus) {
            shownStatus = status
            showBanner(status, keepVisible = false)
        }
        if (sessions.isEmpty()) {
            showBanner("No live session. Use + or Menu to start one. Back leaves running sessions alive.", true)
        }
    }

    private fun rebuildTabs(host: SessionHost, sessions: List<SessionRoster.Entry>, activeId: Long) {
        tabsContainer.removeAllViews()
        sessions.forEach { entry ->
            val button = Button(this)
            button.text = entry.label
            button.isAllCaps = false
            button.isSelected = entry.id == activeId
            button.textSize = 12f
            button.typeface = Typeface.MONOSPACE
            button.setTextColor(getColor(R.color.key_text))
            button.background = getDrawable(R.drawable.bg_key)
            button.minWidth = 0
            button.minimumWidth = 0
            button.minHeight = 0
            button.minimumHeight = 0
            button.setPadding(dp(8), 0, dp(8), 0)
            button.stateListAnimator = null
            button.isFocusable = false
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32))
            params.setMargins(dp(2), 0, dp(2), 0)
            button.layoutParams = params
            button.setOnClickListener { host.focus(entry.id) }
            button.setOnLongClickListener {
                confirmClose(entry.id, entry.label)
                true
            }
            tabsContainer.addView(button)
        }
    }

    private fun confirmClose(id: Long, label: String) {
        AlertDialog.Builder(this)
            .setTitle("Close session")
            .setMessage("Stop $label? Other sessions keep running.")
            .setPositiveButton("Close") { _, _ -> SessionHost.peek()?.close(id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showNewSessionDialog() {
        val labels = arrayOf(
            "OpenCode",
            "Linux shell",
            "Python REPL",
            "Python bootstrap",
            "Android shell"
        )
        val modes = arrayOf(MODE_OPENCODE, MODE_LINUX, MODE_PYTHON, MODE_BOOTSTRAP, MODE_SHELL)
        AlertDialog.Builder(this)
            .setTitle("New session")
            .setItems(labels) { _, which -> SessionHost.request(this, modes[which]) }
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
        val host = SessionHost.peek()
        val id = host?.active()?.id
        if (host == null || id == null || !host.write(id, text)) {
            Toast.makeText(this, "Session is not running", Toast.LENGTH_SHORT).show()
            return
        }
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
        menu.menu.add(0, MENU_LINUX_SHELL, 1, "New Linux shell")
        menu.menu.add(0, MENU_PYTHON_REPL, 2, "New Python REPL")
        menu.menu.add(0, MENU_BOOTSTRAP_PYTHON, 3, "Bootstrap Python")
        menu.menu.add(0, MENU_PROCESS_LIST, 4, "All processes (ADB/Shizuku)")
        menu.menu.add(0, MENU_NEW_SHELL, 5, "New Android shell")
        menu.menu.add(0, MENU_COMMAND, 6, "Send command")
        menu.menu.add(0, MENU_CLOSE, 7, "Close this session")
        menu.menu.add(0, MENU_SAVE_CONVERSATION, 8, "Save conversation")
        menu.menu.add(0, MENU_EXPORT_CONVERSATION, 9, "Export conversation")
        menu.menu.add(0, MENU_IMPORT_CONVERSATION, 10, "Import conversation")
        menu.menu.add(0, MENU_SAVED_CONVERSATIONS, 11, "Saved conversations")
        menu.menu.add(0, MENU_FLOATING_MESSENGER, 12, "Floating messenger")
        menu.menu.add(0, MENU_SHARE, 13, "Share transcript")
        menu.menu.add(0, MENU_GRANT_STORAGE, 9, "Grant file access")
        menu.menu.add(0, MENU_PASTE, 10, "Paste")
        menu.menu.add(0, MENU_KEYBOARD, 11, "Keyboard")
        menu.menu.add(0, MENU_FONT_UP, 12, "Font size +")
        menu.menu.add(0, MENU_FONT_DOWN, 13, "Font size -")
        menu.menu.add(0, MENU_DIAGNOSTICS, 14, "Diagnostics")
        menu.menu.add(0, MENU_ABOUT, 15, "About")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_RESTART_OPENCODE -> {
                    SessionHost.peek()?.active()?.let { active ->
                        if (active.mode == MODE_OPENCODE) SessionHost.peek()?.close(active.id)
                    }
                    SessionHost.request(this, MODE_OPENCODE)
                    true
                }
                MENU_LINUX_SHELL -> { SessionHost.request(this, MODE_LINUX); true }
                MENU_PYTHON_REPL -> { SessionHost.request(this, MODE_PYTHON); true }
                MENU_BOOTSTRAP_PYTHON -> { SessionHost.request(this, MODE_BOOTSTRAP); true }
                MENU_PROCESS_LIST -> { showProcessVisibility(); true }
                MENU_NEW_SHELL -> { SessionHost.request(this, MODE_SHELL); true }
                MENU_COMMAND -> { showCommandBar(); true }
                MENU_CLOSE -> {
                    SessionHost.peek()?.active()?.let { confirmClose(it.id, it.label) }
                    true
                }
                MENU_SAVE_CONVERSATION -> { saveConversation(); true }
                MENU_EXPORT_CONVERSATION -> { exportConversation(); true }
                MENU_IMPORT_CONVERSATION -> { importConversation(); true }
                MENU_SAVED_CONVERSATIONS -> { showSavedConversations(); true }
                MENU_FLOATING_MESSENGER -> { toggleFloatingMessenger(); true }
                MENU_SHARE -> { shareTranscript(); true }
                MENU_GRANT_STORAGE -> { showStorageAccessDialog(); true }
                MENU_PASTE -> { pasteFromClipboard(); true }
                MENU_KEYBOARD -> { showKeyboard(); true }
                MENU_FONT_UP -> { changeFontSize(1); true }
                MENU_FONT_DOWN -> { changeFontSize(-1); true }
                MENU_DIAGNOSTICS -> { showDiagnostics(); true }
                MENU_ABOUT -> { showAbout(); true }
                else -> false
            }
        }
        menu.show()
    }

    private fun showCommandBar() {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.isSingleLine = true
        input.typeface = Typeface.MONOSPACE
        input.hint = "sent to the running session"
        input.setTextColor(getColor(R.color.text_primary))
        AlertDialog.Builder(this)
            .setTitle("Send command")
            .setView(input)
            .setPositiveButton("Send") { _, _ ->
                var text = input.text?.toString().orEmpty()
                if (text.isEmpty()) return@setPositiveButton
                if (!text.endsWith("\n")) text += "\n"
                sendText(text)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }


    private fun saveConversation() {
        val host = SessionHost.peek() ?: return
        val active = host.active() ?: run {
            Toast.makeText(this, "No active session", Toast.LENGTH_SHORT).show()
            return
        }
        val text = host.transcript(active.id)
        if (text.isBlank()) {
            Toast.makeText(this, "Nothing to save yet", Toast.LENGTH_SHORT).show()
            return
        }
        val conv = ConversationStore.save(this, text = text, mode = active.mode)
        Toast.makeText(this, "Saved: ${conv.title}", Toast.LENGTH_LONG).show()
    }

    private fun exportConversation() {
        val host = SessionHost.peek() ?: return
        val active = host.active() ?: run {
            Toast.makeText(this, "No active session", Toast.LENGTH_SHORT).show()
            return
        }
        val text = host.transcript(active.id)
        if (text.isBlank()) {
            Toast.makeText(this, "Nothing to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        pendingExportText = text
        val name = (active.label.ifBlank { active.mode } + "_transcript.txt").replace(' ', '_')
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, name)
        }
        startActivityForResult(intent, REQUEST_EXPORT_CONVERSATION)
    }

    private fun importConversation() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/json", "text/*"))
        }
        startActivityForResult(intent, REQUEST_IMPORT_CONVERSATION)
    }

    private fun showSavedConversations() {
        val items = ConversationStore.list(this)
        if (items.isEmpty()) {
            Toast.makeText(this, "No saved conversations", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = items.map { "${it.title} (${it.text.length} chars)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved conversations")
            .setItems(labels) { _, which ->
                val c = items[which]
                AlertDialog.Builder(this)
                    .setTitle(c.title)
                    .setMessage(c.text.take(3500) + if (c.text.length > 3500) "\n…" else "")
                    .setPositiveButton("Export") { _, _ ->
                        pendingExportText = c.text
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TITLE, c.title.replace(' ', '_') + ".txt")
                        }
                        startActivityForResult(intent, REQUEST_EXPORT_CONVERSATION)
                    }
                    .setNeutralButton("Delete") { _, _ ->
                        ConversationStore.delete(this, c.id)
                        Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun toggleFloatingMessenger() {
        if (!OverlayPermission.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow draw over apps, then try again", Toast.LENGTH_LONG).show()
            OverlayPermission.request(this)
            return
        }
        if (FloatingMessengerService.isRunning()) {
            FloatingMessengerService.hide(this)
            Toast.makeText(this, "Floating messenger off", Toast.LENGTH_SHORT).show()
        } else {
            FloatingMessengerService.show(this)
            Toast.makeText(this, "Floating messenger on — tap OC bubble", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareTranscript() {
        val host = SessionHost.peek() ?: return
        val id = host.active()?.id ?: return
        val text = host.transcript(id).takeLast(100_000)
        if (text.isBlank()) {
            Toast.makeText(this, "Nothing to share yet", Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Session transcript"))
    }

    private fun showProcessVisibility() {
        val rish = ProcessVisibility.findRish()
        val rootAvailable = RuntimeManager.isRootAvailable()
        val message = buildString {
            append(ProcessVisibility.adbInstructions())
            append("\n\nRoot available (su): ")
            append(if (rootAvailable) "yes — enable Root mode on the main screen for chroot ps -A." else "no")
            append("\nrish: ")
            append(rish?.absolutePath ?: "not found")
        }
        val command = if (rish != null) ProcessVisibility.psAllCommand(true) + "\n" else "ps -A\n"
        AlertDialog.Builder(this)
            .setTitle("Process visibility")
            .setMessage(message)
            .setPositiveButton(if (rish != null) "Run ps -A via rish" else "Run ps -A") { _, _ ->
                val host = SessionHost.peek()
                val shell = host?.sessions()?.firstOrNull { it.mode == MODE_SHELL && it.running }
                if (host != null && shell != null) {
                    host.focus(shell.id)
                    host.write(shell.id, command)
                } else {
                    SessionHost.request(this, MODE_SHELL, command)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showStorageAccessDialog() {
        AlertDialog.Builder(this)
            .setTitle("File access")
            .setMessage(
                StorageAccess.describe(this) +
                    "\n\nAll-files access lets the Linux environment mount your shared " +
                    "storage at /sdcard so Python, shell scripts and nano can work with " +
                    "your documents, downloads and projects. Open a new Linux session after granting it."
            )
            .setPositiveButton("Continue") { _, _ -> StorageAccess.request(this) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun changeFontSize(delta: Int) {
        val next = (fontSize + delta).coerceIn(FontScale.MIN, FontScale.MAX)
        if (next == fontSize) return
        fontSize = next
        terminalView.setTextSize(fontSize)
        getSharedPreferences(SessionHost.PREFS, MODE_PRIVATE).edit().putInt("font_size", fontSize).apply()
    }

    private fun showDiagnostics() {
        val env = prepared ?: runCatching { OpenCodeEnvironment.prepare(this) }.getOrNull()
        prepared = env
        val host = SessionHost.peek()
        val message = if (env == null) {
            "Environment could not be prepared.\n\nnativeLibraryDir: ${applicationInfo.nativeLibraryDir}\n" +
                StorageAccess.describe(this)
        } else {
            Diagnostics.describe(this, env, host?.active()?.mode ?: MODE_OPENCODE)
        }
        val withSessions = message + "\nsessions: " + (host?.sessions()?.joinToString { "${it.label}:${it.running}" } ?: "service down")
        AlertDialog.Builder(this)
            .setTitle("Diagnostics")
            .setMessage(withSessions)
            .setPositiveButton("Copy") { _, _ -> copyToClipboard(withSessions) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("About OpenCode Termux")
            .setMessage(
                "OpenCode Termux 2.0 keeps OpenCode, Linux and Android shell sessions " +
                    "alive in a foreground service after you leave this screen. Pinch to change " +
                    "the font. Long-press a link to open it. Long-press CTRL or ALT to lock the modifier.\n\n" +
                    "The Linux environment uses PRoot with Alpine and includes Python 3, pip, bash, " +
                    "nano, git and curl. Root mode, when su exists, chroots into the same " +
                    "/home/opencode tree.\n\n" +
                    "Terminal engine: termux/termux-app. Native binary: Hope2333/opencode-termux. " +
                    "OpenCode: anomalyco/opencode. PRoot: termux/proot.\n\n" +
                    "License: GPL-3.0-only. Third-party licenses are in NOTICE and third_party/."
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun buildExtraKeys() {
        addKey("ESC", "\u001b")
        addKey("TAB", "\t")
        ctrlButton = addToggle("CTRL", lock = { ctrlLocked }, setLock = { ctrlLocked = it }, read = { ctrlDown }, set = { ctrlDown = it })
        altButton = addToggle("ALT", lock = { altLocked }, setLock = { altLocked = it }, read = { altDown }, set = { altDown = it })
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
        addKey("^Z", "\u001a")
        addKey("|", "|")
        addKey("~", "~")
        addKey("/", "/")
        addKey("-", "-")
        addKey("\"", "\"")
        addKey("'", "'")
    }

    private fun addKey(label: String, value: String): Button {
        val button = newKeyButton(label)
        button.setOnClickListener { sendText(value) }
        keysContainer.addView(button)
        return button
    }

    private fun addToggle(
        label: String,
        lock: () -> Boolean,
        setLock: (Boolean) -> Unit,
        read: () -> Boolean,
        set: (Boolean) -> Unit
    ): Button {
        val button = newKeyButton(label)
        button.setOnClickListener {
            if (lock() || read()) {
                setLock(false)
                set(false)
            } else {
                set(true)
            }
            refreshModifierButtons()
            terminalView.requestFocus()
        }
        button.setOnLongClickListener {
            setLock(true)
            set(true)
            refreshModifierButtons()
            Toast.makeText(this, "$label locked. Tap to unlock.", Toast.LENGTH_SHORT).show()
            true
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
        ctrlButton?.text = if (ctrlLocked) "CTRL*" else "CTRL"
        altButton?.text = if (altLocked) "ALT*" else "ALT"
    }

    private fun dp(value: Int): Int {
        return Math.round(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics)
        )
    }

    private fun openLink(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, "No app can open that link", Toast.LENGTH_SHORT).show() }
    }

    override fun onScale(scale: Float): Float {
        val next = FontScale.apply(fontSize, scale)
        if (next != fontSize) {
            fontSize = next
            terminalView.setTextSize(fontSize)
            getSharedPreferences(SessionHost.PREFS, MODE_PRIVATE).edit().putInt("font_size", fontSize).apply()
        }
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

    override fun onLongPress(event: MotionEvent): Boolean {
        val session = terminalView.currentSession ?: return false
        val emulator = session.getEmulator() ?: return false
        val x = terminalView.getCursorX(event.x).coerceAtLeast(0)
        val y = terminalView.getCursorY(event.y)
        val word = runCatching { emulator.getScreen().getWordAtLocation(x, y) }.getOrDefault("")
        val links = LinkFinder.find(word)
        if (links.isEmpty()) return false
        if (links.size == 1) {
            openLink(links[0])
        } else {
            AlertDialog.Builder(this)
                .setTitle("Open link")
                .setItems(links.toTypedArray()) { _, which -> openLink(links[which]) }
                .setNegativeButton("Cancel", null)
                .show()
        }
        return true
    }

    override fun readControlKey(): Boolean = ctrlDown
    override fun readAltKey(): Boolean = altDown
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlFromEvent: Boolean, session: TerminalSession): Boolean {
        if (!ctrlLocked) ctrlDown = false
        if (!altLocked) altDown = false
        refreshModifierButtons()
        return false
    }

    override fun onEmulatorSet() {
        terminalView.setTerminalCursorBlinkerState(true, true)
    }

    override fun logError(tag: String, message: String) { Log.e(TAG, "$tag: $message") }
    override fun logWarn(tag: String, message: String) { Log.w(TAG, "$tag: $message") }
    override fun logInfo(tag: String, message: String) { Log.i(TAG, "$tag: $message") }
    override fun logDebug(tag: String, message: String) { Log.d(TAG, "$tag: $message") }
    override fun logVerbose(tag: String, message: String) { Log.v(TAG, "$tag: $message") }
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Log.e(TAG, "$tag: $message", e) }
    override fun logStackTrace(tag: String, e: Exception) { Log.e(TAG, tag, e) }
}
