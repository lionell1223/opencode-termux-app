package dev.opencode.termux

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var detailsView: TextView
    private lateinit var openCodeButton: Button
    private lateinit var linuxButton: Button
    private lateinit var shellButton: Button
    private lateinit var storageButton: Button
    private lateinit var bootstrapButton: Button
    private lateinit var rootModeToggle: CheckBox
    private lateinit var rootModeExplainer: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var autoLaunchScheduled = false
    private var updatingRootToggle = false
    private val installListener: (LinuxInstaller.State) -> Unit = {
        ui.post { if (!isFinishing && !isDestroyed) refreshEnvironment() }
    }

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
        rootModeToggle = findViewById(R.id.root_mode_toggle)
        rootModeExplainer = findViewById(R.id.root_mode_explainer)
        val diagnosticsButton = findViewById<Button>(R.id.button_diagnostics)
        val aboutButton = findViewById<Button>(R.id.button_about)

        openCodeButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_OPENCODE) }
        linuxButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_LINUX) }
        shellButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_SHELL) }
        storageButton.setOnClickListener { showStorageAccessDialog() }
        bootstrapButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_BOOTSTRAP) }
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

        refreshEnvironment()
        installLinuxInBackground()

        if (savedInstanceState == null && !autoLaunchScheduled) {
            autoLaunchScheduled = true
            ui.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    launchTerminal(TerminalActivity.MODE_OPENCODE)
                }
            }, 400)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshEnvironment()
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

    override fun onStart() {
        super.onStart()
        LinuxInstaller.addListener(installListener)
    }

    override fun onStop() {
        LinuxInstaller.removeListener(installListener)
        super.onStop()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /**
     * Extracts the bundled rootfs so the Python/pkg shims on OpenCode's PATH work.
     * The job belongs to LinuxInstaller, not this Activity, so leaving the screen
     * or rotating does not cancel it. Failures are persisted and shown here.
     */
    private fun installLinuxInBackground() {
        LinuxInstaller.recoverInterrupted(this)
        LinuxInstaller.install(this)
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
            val install = LinuxInstaller.state(this@MainActivity)
            append("Linux installer: ")
            append(install.state)
            if (install.message.isNotBlank()) append(" - ").append(install.message)
            append("\n")
            append(StorageAccess.describe(this@MainActivity))
            env.fatalIssues.forEach { append("\n✗ ").append(it) }
            env.warnings.forEach { append("\n! ").append(it) }
        }
        openCodeButton.isEnabled = env.isReady
        linuxButton.isEnabled = true
        shellButton.isEnabled = true
        bootstrapButton.isEnabled = true
        storageButton.text = if (StorageAccess.hasAccess(this)) {
            getString(R.string.manage_storage)
        } else {
            getString(R.string.grant_storage)
        }
        refreshRootMode()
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

    private fun launchTerminal(mode: String) {
        val intent = Intent(this, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_MODE, mode)
        startActivity(intent)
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

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("About OpenCode Termux")
            .setMessage(
                "OpenCode Termux 1.2.0\n\n" +
                    "A Termux-style terminal with a native Android arm64 OpenCode binary " +
                    "bundled as an executable native library. No Termux app and no root are " +
                    "required for the native path.\n\n" +
                    "OpenCode runs from applicationInfo.nativeLibraryDir, which remains " +
                    "executable under modern Android W^X restrictions. HOME, TMPDIR, XDG " +
                    "directories and PATH are private to this app.\n\n" +
                    "The optional Linux environment uses PRoot with Alpine Linux and includes " +
                    "Python 3, pip, bash, nano, git and curl. Grant all-files access to mount " +
                    "shared storage at /sdcard.\n\n" +
                    "Upstream: termux/termux-app, Hope2333/opencode-termux, anomalyco/opencode, " +
                    "termux/proot, alpinelinux.org. See README, NOTICE and third_party/ for licenses."
            )
            .setPositiveButton("Close", null)
            .show()
    }
}
