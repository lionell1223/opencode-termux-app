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
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var detailsView: TextView
    private lateinit var openCodeButton: Button
    private lateinit var shellButton: Button
    private val ui = Handler(Looper.getMainLooper())
    private var autoLaunchScheduled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.environment_status)
        detailsView = findViewById(R.id.environment_details)
        openCodeButton = findViewById(R.id.button_open_opencode)
        shellButton = findViewById(R.id.button_open_shell)
        val diagnosticsButton = findViewById<Button>(R.id.button_diagnostics)
        val aboutButton = findViewById<Button>(R.id.button_about)

        openCodeButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_OPENCODE) }
        shellButton.setOnClickListener { launchTerminal(TerminalActivity.MODE_SHELL) }
        diagnosticsButton.setOnClickListener { showDiagnostics() }
        aboutButton.setOnClickListener { showAbout() }

        refreshEnvironment()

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
            env.fatalIssues.forEach { append("\n✗ ").append(it) }
            env.warnings.forEach { append("\n! ").append(it) }
        }
        openCodeButton.isEnabled = env.isReady
        shellButton.isEnabled = true
    }

    private fun launchTerminal(mode: String) {
        val intent = Intent(this, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_MODE, mode)
        startActivity(intent)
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
                "OpenCode Termux 1.0.0\n\n" +
                    "A Termux-style terminal with a native Android arm64 OpenCode binary " +
                    "bundled as an executable native library. No Termux app and no root are " +
                    "required for the native path.\n\n" +
                    "OpenCode runs from applicationInfo.nativeLibraryDir, which remains " +
                    "executable under modern Android W^X restrictions. HOME, TMPDIR, XDG " +
                    "directories and PATH are private to this app.\n\n" +
                    "Upstream: termux/termux-app, Hope2333/opencode-termux, " +
                    "anomalyco/opencode. See README, NOTICE and third_party/ for licenses."
            )
            .setPositiveButton("Close", null)
            .show()
    }
}
