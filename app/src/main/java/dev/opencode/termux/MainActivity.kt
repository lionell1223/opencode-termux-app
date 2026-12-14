package dev.opencode.termux

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {

    companion object {
        private var launchedThisProcess = false
        private const val REQUEST_NOTIFICATIONS = 4102
        private const val REQUEST_EXPORT_BACKUP = 4103
        private const val REQUEST_IMPORT_BACKUP = 4104
        private const val REQUEST_IMPORT_PROJECT_FILES = 4105
        private const val REQUEST_EXPORT_PROJECT_FILE = 4106
        private const val MAX_PROJECT_IMPORT_BYTES = 1024L * 1024L * 1024L
    }

    private lateinit var statusView: TextView
    private lateinit var detailsView: TextView
    private lateinit var openCodeButton: Button
    private lateinit var linuxButton: Button
    private lateinit var shellButton: Button
    private lateinit var storageButton: Button
    private lateinit var bootstrapButton: Button
    private lateinit var remoteReaButton: Button
    private lateinit var resumeButton: Button
    private lateinit var floatingButton: Button
    private lateinit var overlayButton: Button
    private lateinit var conversationsButton: Button
    private lateinit var importButton: Button
    private lateinit var backupExportButton: Button
    private lateinit var backupImportButton: Button
    private lateinit var importFilesButton: Button
    private lateinit var exportFilesButton: Button
    private var pendingExportFile: File? = null
    private lateinit var rootModeToggle: CheckBox
    private lateinit var wakeToggle: CheckBox
    private lateinit var launchToggle: CheckBox
    private lateinit var rootModeExplainer: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var updatingRootToggle = false
    private var updatingPrefs = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.environment_status)
        detailsView = findViewById(R.id.environment_details)
        openCodeButton = findViewById(R.id.button_open_opencode)
        linuxButton = findViewById(R.id.button_open_linux)
        shellButton = findViewById(R.id.button_open_shell)
        storageButton = findViewById(R.id.button_storage)
        bootstrapButton = findViewById(R.id.button_bootstrap_python)
        remoteReaButton = findViewById(R.id.button_rea_remote)
        resumeButton = findViewById(R.id.button_resume)
        floatingButton = findViewById(R.id.button_floating_messenger)
        overlayButton = findViewById(R.id.button_overlay_permission)
        conversationsButton = findViewById(R.id.button_conversations)
        importButton = findViewById(R.id.button_import_conversation)
        backupExportButton = findViewById(R.id.button_export_backup)
        backupImportButton = findViewById(R.id.button_import_backup)
        importFilesButton = findViewById(R.id.button_import_files)
        exportFilesButton = findViewById(R.id.button_export_files)
        rootModeToggle = findViewById(R.id.root_mode_toggle)
        wakeToggle = findViewById(R.id.wake_lock_toggle)
        launchToggle = findViewById(R.id.launch_on_start_toggle)
        rootModeExplainer = findViewById(R.id.root_mode_explainer)
        val diagnosticsButton = findViewById<Button>(R.id.button_diagnostics)
        val aboutButton = findViewById<Button>(R.id.button_about)

        openCodeButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_OPENCODE) }
        linuxButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_LINUX) }
        shellButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_SHELL) }
        storageButton.setOnClickListener { showStorageAccessDialog() }
        bootstrapButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_BOOTSTRAP) }
        remoteReaButton.setOnClickListener { openRemoteReaWorkflow() }
        floatingButton.setOnClickListener { toggleFloatingMessenger() }
        overlayButton.setOnClickListener { requestOverlayPermission() }
        conversationsButton.setOnClickListener { showSavedConversations() }
        importButton.setOnClickListener { startImportConversation() }
        backupExportButton.setOnClickListener { startBackupExport() }
        backupImportButton.setOnClickListener { startBackupImport() }
        importFilesButton.setOnClickListener { startProjectFileImport() }
        exportFilesButton.setOnClickListener { showProjectFileExportPicker() }
        diagnosticsButton.setOnClickListener { showDiagnostics() }
        aboutButton.setOnClickListener { showAbout() }
        rootModeToggle.setOnCheckedChangeListener { _, checked ->
            if (updatingRootToggle) return@setOnCheckedChangeListener
            if (checked && !RuntimeManager.isRootAvailable()) {
                rootModeToggle.isChecked = false
                return@setOnCheckedChangeListener
            }
            val firstEnable = checked && !RuntimeManager.isRootModeEnabled(this)
            RuntimeManager.setRootModeEnabled(this, checked)
            refreshRootMode()
            if (firstEnable) showRootModeExplanation()
        }
        val prefs = getSharedPreferences(SessionHost.PREFS, MODE_PRIVATE)
        updatingPrefs = true
        wakeToggle.isChecked = prefs.getBoolean(SessionHost.PREF_WAKE, true)
        launchToggle.isChecked = prefs.getBoolean("launch_on_start", true)
        updatingPrefs = false
        wakeToggle.setOnCheckedChangeListener { _, checked ->
            if (updatingPrefs) return@setOnCheckedChangeListener
            prefs.edit().putBoolean(SessionHost.PREF_WAKE, checked).apply()
            SessionHost.peek()?.reloadWake()
        }
        launchToggle.setOnCheckedChangeListener { _, checked ->
            if (updatingPrefs) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("launch_on_start", checked).apply()
        }
        resumeButton.setOnClickListener {
            startActivity(Intent(this, TerminalActivity::class.java))
        }

        refreshEnvironment()
        requestNotificationPermission()

        if (savedInstanceState == null && !launchedThisProcess && launchToggle.isChecked) {
            launchedThisProcess = true
            ui.postDelayed({
                if (!isFinishing && !isDestroyed) launchTerminal(TerminalActivity.MODE_OPENCODE)
            }, 400)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshEnvironment()
        refreshFloatingButton()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == StorageAccess.REQUEST_CODE) {
            refreshEnvironment()
            Toast.makeText(
                this,
                if (StorageAccess.hasAccess(this)) "File access granted."
                else "File access was not granted.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @Deprecated("Deprecated in Android 11")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQUEST_EXPORT_PROJECT_FILE) pendingExportFile = null
            return
        }
        val uri = data?.data
        when (requestCode) {
            REQUEST_IMPORT_PROJECT_FILES -> {
                val selected = ArrayList<Uri>()
                data?.clipData?.let { clip ->
                    for (index in 0 until clip.itemCount) selected.add(clip.getItemAt(index).uri)
                }
                if (uri != null && selected.none { it == uri }) selected.add(uri)
                if (selected.isEmpty()) return
                Thread {
                    var imported = 0
                    var failed = 0
                    var totalBytes = 0L
                    val destinationDir = File(filesDir, "projects/imported")
                    runCatching { destinationDir.mkdirs() }
                    for (sourceUri in selected) {
                        var temporary: File? = null
                        try {
                            check(destinationDir.isDirectory) { "Cannot create Projects/imported" }
                            val name = projectImportName(sourceUri)
                            val destination = uniqueProjectFile(destinationDir, name)
                            val tempFile = File(destination.parentFile, destination.name + ".importing")
                            temporary = tempFile
                            val input = contentResolver.openInputStream(sourceUri)
                                ?: error("Could not open " + name)
                            input.use { source ->
                                tempFile.outputStream().buffered().use { output ->
                                    val buffer = ByteArray(32 * 1024)
                                    while (true) {
                                        val read = source.read(buffer)
                                        if (read < 0) break
                                        totalBytes += read
                                        check(totalBytes <= MAX_PROJECT_IMPORT_BYTES) { "Import exceeds the 1 GiB limit" }
                                        output.write(buffer, 0, read)
                                    }
                                }
                            }
                            check(tempFile.renameTo(destination)) { "Could not save " + name }
                            imported++
                        } catch (_: Exception) {
                            temporary?.delete()
                            failed++
                        }
                    }
                    runOnUiThread {
                        Toast.makeText(this, "Imported " + imported + " file(s); " + failed + " failed into Projects/imported", Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
            REQUEST_EXPORT_PROJECT_FILE -> {
                val source = pendingExportFile
                pendingExportFile = null
                if (source == null || uri == null) return
                Thread {
                    val result = runCatching {
                        val output = contentResolver.openOutputStream(uri)
                            ?: error("Could not open the selected export destination")
                        source.inputStream().buffered().use { input ->
                            output.buffered().use { target -> input.copyTo(target) }
                        }
                        "Exported " + source.name
                    }
                    runOnUiThread {
                        Toast.makeText(this, result.getOrElse { "File export failed: " + it.message }, Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
            REQUEST_EXPORT_BACKUP -> {
                val backupUri = uri ?: return
                if (SessionHost.peek()?.sessions()?.any { it.running } == true) {
                    Toast.makeText(this, "Close all running terminal sessions before exporting a full backup.", Toast.LENGTH_LONG).show()
                    return
                }
                Thread {
                val result = runCatching {
                    val stream = contentResolver.openOutputStream(backupUri)
                        ?: error("Could not open the selected backup destination.")
                    stream.use { BackupArchive.export(this, it) }
                }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        result.fold({ it.message }, { "Backup export failed: ${it.message}" }),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
            }
            REQUEST_IMPORT_BACKUP -> {
                val backupUri = uri ?: return
                if (SessionHost.peek()?.sessions()?.any { it.running } == true) {
                    Toast.makeText(this, "Close all running terminal sessions before restoring a backup.", Toast.LENGTH_LONG).show()
                    return
                }
                AlertDialog.Builder(this)
                .setTitle("Restore backup?")
                .setMessage(
                    "Matching files in home, projects and saved conversations will be replaced. " +
                        "Export a backup of the current data first if you need to keep it."
                )
                .setPositiveButton("Restore") { _, _ ->
                    Thread {
                        val result = runCatching {
                            val stream = contentResolver.openInputStream(backupUri)
                                ?: error("Could not open the selected backup file.")
                            stream.use { BackupArchive.import(this, it) }
                        }
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                result.fold({ it.message }, { "Backup restore failed: ${it.message}" }),
                                Toast.LENGTH_LONG
                            ).show()
                            refreshEnvironment()
                        }
                    }.start()
                }
                .setNegativeButton("Cancel", null)
                .show()
            }
        }
    }

    private fun startProjectFileImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_IMPORT_PROJECT_FILES)
    }

    private fun showProjectFileExportPicker() {
        val root = File(filesDir, "projects")
        val files = root.walkTopDown()
            .filter { file ->
                file.isFile && runCatching {
                    file.canonicalPath.startsWith(root.canonicalPath + File.separator)
                }.getOrDefault(false)
            }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .take(200)
            .toList()
        if (files.isEmpty()) {
            Toast.makeText(this, "No files in Projects yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = files.map { file ->
            file.relativeTo(root).invariantSeparatorsPath + " · " + file.length() + " bytes"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Export a project file")
            .setItems(labels) { _, which ->
                val source = files[which]
                pendingExportFile = source
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_TITLE, source.name)
                }
                startActivityForResult(intent, REQUEST_EXPORT_PROJECT_FILE)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun projectImportName(uri: Uri): String {
        val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        val raw = displayName?.substringAfterLast('/') ?: uri.lastPathSegment?.substringAfterLast('/') ?: "imported-file"
        return raw.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('.').ifBlank { "imported-file" }
    }

    private fun uniqueProjectFile(directory: File, name: String): File {
        var candidate = File(directory, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, stem + "_" + index + extension)
            index++
        }
        return candidate
    }

    private fun startBackupExport() {
        AlertDialog.Builder(this)
            .setTitle("Export full backup")
            .setMessage(
                "The archive includes saved conversations, OpenCode configuration and project files. " +
                    "Close all running terminal sessions first so OpenCode can finish writing its session data. " +
                    "It may contain private data or credentials. Keep it somewhere secure."
            )
            .setPositiveButton("Choose file") { _, _ ->
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(
                        Intent.EXTRA_TITLE,
                        "OpenCodeTermux-backup-${System.currentTimeMillis()}.zip"
                    )
                }
                startActivityForResult(intent, REQUEST_EXPORT_BACKUP)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startBackupImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_IMPORT_BACKUP)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun refreshEnvironment() {
        val env = runCatching { OpenCodeEnvironment.prepare(this) }.getOrElse { error ->
            statusView.text = "Environment error"
            detailsView.text = error.stackTraceToString()
            openCodeButton.isEnabled = false
            shellButton.isEnabled = true
            return
        }

        val status = when {
            env.isReady && env.warnings.isEmpty() -> "Native OpenCode is ready."
            env.isReady -> "Native OpenCode is ready with warnings."
            else -> "Native OpenCode is unavailable. A diagnostic shell is available."
        }
        statusView.text = status
        detailsView.text = buildString {
            append("Android API ")
            append(android.os.Build.VERSION.SDK_INT)
            append(" • ")
            append(android.os.Build.SUPPORTED_ABIS.joinToString())
            append("\n")
            append("Binary: ")
            append(env.binary?.absolutePath ?: "<missing>")
            append("\n")
            append("Native dir: ")
            append(env.nativeLibraryDir?.absolutePath ?: "<missing>")
            append("\n")
            append(LinuxEnvironment.status(this@MainActivity))
            append("\n")
            append(StorageAccess.describe(this@MainActivity))
            env.fatalIssues.forEach { append("\n✗ ").append(it) }
            env.warnings.forEach { append("\n! ").append(it) }
        }
        openCodeButton.isEnabled = env.isReady
        linuxButton.isEnabled = true
        shellButton.isEnabled = true
        bootstrapButton.isEnabled = true
        remoteReaButton.isEnabled = true
        storageButton.text = if (StorageAccess.hasAccess(this)) {
            getString(R.string.manage_storage)
        } else {
            getString(R.string.grant_storage)
        }
        refreshRootMode()
        val running = SessionHost.peek()?.sessions()?.count { it.running } ?: 0
        resumeButton.visibility = if (running > 0) View.VISIBLE else View.GONE
        resumeButton.text = if (running == 1) "Resume 1 session" else "Resume $running sessions"
    }

    private fun refreshRootMode() {
        val available = RuntimeManager.isRootAvailable()
        updatingRootToggle = true
        rootModeToggle.isEnabled = available
        rootModeToggle.isChecked = available && RuntimeManager.isRootModeEnabled(this)
        updatingRootToggle = false
        rootModeToggle.alpha = if (available) 1f else 0.45f
        rootModeExplainer.text = RuntimeManager.describePrivilege(available)
    }

    private fun showRootModeExplanation() {
        AlertDialog.Builder(this)
            .setTitle("Root mode: real vs simulated")
            .setMessage(
                "PRoot (default) simulates uid 0 by intercepting system calls. It is not " +
                    "real root: it cannot change kernel settings, SELinux state or see " +
                    "processes hidden by hidepid=2.\n\n" +
                    "Root mode runs a real chroot from a root shell. It bind-mounts /proc, " +
                    "/sys, /dev, /dev/pts and shared storage, and tries to remount /proc " +
                    "with hidepid=0 so ps -A shows every process. It has full device access " +
                    "and carries real risk: only enable it if you trust everything you run."
            )
            .setPositiveButton("I understand", null)
            .show()
    }


    private fun openRemoteReaWorkflow() {
        AlertDialog.Builder(this)
            .setTitle("Remote REA analysis")
            .setMessage(
                "Deep Ghidra/JADX analysis runs on GitHub Actions. The target must be " +
                    "reachable through a public HTTPS URL and is limited to 2 GiB. " +
                    "The app does not upload private files or store a GitHub token. " +
                    "After the workflow finishes, download its REA evidence artifact."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open workflow") { _, _ ->
                val uri = Uri.parse("https://github.com/lionell1223/opencode-termux-app/actions/workflows/rea-remote.yml")
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure { Toast.makeText(this, "Unable to open GitHub Actions: ${it.message}", Toast.LENGTH_LONG).show() }
            }
            .show()
    }

    private fun launchTerminal(mode: String) {
        SessionHost.request(this, mode)
        startActivity(Intent(this, TerminalActivity::class.java))
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    private fun showStorageAccessDialog() {
        AlertDialog.Builder(this)
            .setTitle("File access")
            .setMessage(
                StorageAccess.describe(this) +
                    "\n\nAll-files access mounts your shared storage at /sdcard inside " +
                    "the Linux environment, so Python, bash scripts and nano can open your " +
                    "documents, downloads and projects."
            )
            .setPositiveButton("Continue") { _, _ -> StorageAccess.request(this) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDiagnostics() {
        val env = runCatching { OpenCodeEnvironment.prepare(this) }.getOrNull()
        val text = if (env == null) {
            "Unable to prepare environment.\n\nnativeLibraryDir: ${applicationInfo.nativeLibraryDir}"
        } else {
            Diagnostics.describe(this, env, TerminalActivity.MODE_OPENCODE)
        }
        AlertDialog.Builder(this)
            .setTitle("Diagnostics")
            .setMessage(text)
            .setPositiveButton("Copy") { _, _ ->
                val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                manager?.setPrimaryClip(ClipData.newPlainText("OpenCode Termux diagnostics", text))
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    
    private fun refreshFloatingButton() {
        if (!::floatingButton.isInitialized) return
        floatingButton.text = if (FloatingMessengerService.isRunning()) {
            getString(R.string.floating_messenger_off)
        } else {
            getString(R.string.floating_messenger_on)
        }
        overlayButton.text = if (OverlayPermission.canDrawOverlays(this)) {
            "Draw over apps: allowed"
        } else {
            getString(R.string.overlay_permission)
        }
    }

    private fun requestOverlayPermission() {
        if (OverlayPermission.canDrawOverlays(this)) {
            Toast.makeText(this, "Draw over apps already allowed", Toast.LENGTH_SHORT).show()
            refreshFloatingButton()
            return
        }
        Toast.makeText(this, "Enable OpenCode Termux in the next screen", Toast.LENGTH_LONG).show()
        OverlayPermission.request(this)
    }

    private fun toggleFloatingMessenger() {
        if (!OverlayPermission.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }
        if (FloatingMessengerService.isRunning()) {
            FloatingMessengerService.hide(this)
            Toast.makeText(this, "Floating terminal companion closed", Toast.LENGTH_SHORT).show()
        } else {
            FloatingMessengerService.show(this)
            Toast.makeText(this, "Floating terminal companion on — tap the bubble", Toast.LENGTH_LONG).show()
        }
        ui.postDelayed({ refreshFloatingButton() }, 400)
    }

    private fun startImportConversation() {
        val result = ConversationStore.importAll(this)
        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
    }


    private fun exportAllConversations() {
        val result = ConversationStore.exportAll(this)
        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
    }


    private fun showSavedConversations() {
        val path = ConversationStore.publicPath(this)
        val items = ConversationStore.list(this)
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Saved conversations")
                .setMessage(
                    "None yet.\n\nFolder:\n$path\n\n" +
                        "Save from a terminal session, or drop .txt/.json into that folder and Import all."
                )
                .setPositiveButton("Import all") { _, _ -> startImportConversation() }
                .setNeutralButton("Export all") { _, _ -> exportAllConversations() }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val labels = items.map { c ->
            val preview = c.text.lineSequence().firstOrNull()?.take(40) ?: ""
            "${c.title}\n${c.mode} · ${c.text.length} chars · $preview"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved conversations")
            .setItems(labels) { _, which ->
                val c = items[which]
                AlertDialog.Builder(this)
                    .setTitle(c.title)
                    .setMessage(c.text.take(4000) + if (c.text.length > 4000) "\n…" else "")
                    .setPositiveButton("Export this") { _, _ ->
                        val r = ConversationStore.exportOne(this, c)
                        Toast.makeText(this, r.message, Toast.LENGTH_LONG).show()
                    }
                    .setNeutralButton("Delete") { _, _ ->
                        ConversationStore.delete(this, c.id)
                        Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setPositiveButton("Import all") { _, _ -> startImportConversation() }
            .setNeutralButton("Export all") { _, _ -> exportAllConversations() }
            .setNegativeButton("Close", null)
            .show()
    }


    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("About OpenCode Termux")
            .setMessage(
                "OpenCode Termux 2.0.0\n\n" +
                    "A terminal host with a native Android arm64 OpenCode binary, an Alpine " +
                    "Linux rootfs under PRoot, and an Android shell. Sessions stay running in " +
                    "a foreground service after you leave the screen. No Termux app is required.\n\n" +
                    "OpenCode runs from applicationInfo.nativeLibraryDir. Pinch the terminal to " +
                    "zoom. Long-press a link to open it. Linux shims repair DNS and refuse to " +
                    "exec a command that is not actually in the rootfs.\n\n" +
                    "Root mode, when su exists, is a real chroot into the same /home/opencode " +
                    "tree. It stays off until you enable it.\n\n" +
                    "Upstream: termux/termux-app, Hope2333/opencode-termux, anomalyco/opencode, " +
                    "termux/proot, alpinelinux.org. See README, NOTICE and third_party/ for licenses."
            )
            .setPositiveButton("Close", null)
            .show()
    }
}
