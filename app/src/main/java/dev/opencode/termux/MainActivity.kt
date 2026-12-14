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
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private var launchedThisProcess = false
        private const val REQUEST_NOTIFICATIONS = 4102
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
    private lateinit var backgroundButton: Button
    private lateinit var backgroundStatus: TextView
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
        backgroundButton = findViewById(R.id.button_background_reliability)
        backgroundStatus = findViewById(R.id.background_status)
        rootModeToggle = findViewById(R.id.root_mode_toggle)
        wakeToggle = findViewById(R.id.wake_lock_toggle)
        launchToggle = findViewById(R.id.launch_on_start_toggle)
        rootModeExplainer = findViewById(R.id.root_mode_explainer)
        val diagnosticsButton = findViewById<Button>(R.id.button_diagnostics)

        openCodeButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_OPENCODE) }
        linuxButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_LINUX) }
        shellButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_SHELL) }
        storageButton.setOnClickListener { showStorageAccessDialog() }
        bootstrapButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_BOOTSTRAP) }
        remoteReaButton.setOnClickListener { openRemoteReaWorkflow() }
        backgroundButton.setOnClickListener { requestBackgroundReliability() }
        diagnosticsButton.setOnClickListener { showDiagnostics() }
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
        refreshBackgroundStatus()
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
        refreshBackgroundStatus()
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

    private fun refreshBackgroundStatus() {
        if (!::backgroundStatus.isInitialized) return
        val manager = getSystemService(POWER_SERVICE) as PowerManager
        val exempt = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || manager.isIgnoringBatteryOptimizations(packageName)
        backgroundStatus.text = if (exempt) {
            "BACKGROUND: battery exemption is active. Android and remote providers can still reset long-running network streams."
        } else {
            "BACKGROUND: Doze or OEM power controls may pause network traffic. Exemption reduces risk but cannot guarantee uninterrupted provider connections."
        }
        backgroundButton.text = if (exempt) "Background restrictions: exempt" else "Improve background reliability"
    }

    private fun requestBackgroundReliability() {
        val manager = getSystemService(POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || manager.isIgnoringBatteryOptimizations(packageName)) {
            AlertDialog.Builder(this)
                .setTitle("Background reliability")
                .setMessage("Battery optimization is already not restricting this app. Keep the ongoing terminal notification visible, allow background data, and disable vendor battery-killer restrictions if your device has them.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Allow reliable background sessions?")
            .setMessage("Android Doze and manufacturer battery managers can suspend background network traffic even while a terminal process exists. Allowing this app to ignore battery optimization can reduce interruptions, but uses more battery and cannot guarantee a connection when Wi-Fi or mobile data is unavailable.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Open system prompt") { _, _ ->
                val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                runCatching { startActivity(request) }
                    .onFailure {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }.onFailure { error ->
                            Toast.makeText(this, "Open Android app battery settings manually: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                    }
            }
            .show()
    }
}
