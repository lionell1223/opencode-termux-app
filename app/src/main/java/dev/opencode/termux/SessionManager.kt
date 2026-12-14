package dev.opencode.termux

import android.content.Context
import android.os.Build
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.io.File

class SessionManager(private val context: Context) {

    fun startOpenCode(client: TerminalSessionClient): TerminalSession {
        val env = OpenCodeEnvironment.prepare(context)
        return startOpenCode(env, client)
    }

    fun startOpenCode(env: OpenCodeEnvironment.Prepared, client: TerminalSessionClient): TerminalSession {
        require(env.isReady) { env.fatalIssues.joinToString("\n") }
        val binary = requireNotNull(env.binary) { "OpenCode binary missing" }
        require(binary.isFile) { "OpenCode binary missing: ${binary.absolutePath}" }

        return TerminalSession(
            binary.absolutePath,
            env.projects.absolutePath,
            arrayOf("--standalone"),
            env.environment(context),
            10_000,
            client
        )
    }

    fun startShell(env: OpenCodeEnvironment.Prepared, client: TerminalSessionClient): TerminalSession {
        val shell = File("/system/bin/sh")
        check(shell.isFile) { "Android system shell is unavailable" }
        return TerminalSession(
            shell.absolutePath,
            env.projects.absolutePath,
            emptyArray(),
            env.environment(context),
            10_000,
            client
        )
    }

    fun startLinux(
        linux: LinuxEnvironment.Prepared,
        mode: String,
        selection: RuntimeSelection,
        client: TerminalSessionClient
    ): TerminalSession {
        if (mode == LinuxEnvironment.MODE_BOOTSTRAP) {
            LinuxEnvironment.writeBootstrapScript(linux.rootfs)
        }
        return when (selection.kind) {
            RuntimeKind.CHROOT -> {
                val su = requireNotNull(selection.su) { "Root mode was selected without su." }
                val backend = ChrootBackend(linux.rootfs, su, linux.storage, mode)
                TerminalSession(
                    backend.command(),
                    backend.workingDirectory(),
                    backend.arguments(),
                    linux.environment(),
                    10_000,
                    client
                )
            }
            RuntimeKind.PROOT -> {
                require(linux.proot.isFile) { "PRoot is missing: ${linux.proot.absolutePath}" }
                val backend = ProotBackend(linux, mode)
                TerminalSession(
                    backend.command(),
                    backend.workingDirectory(),
                    backend.arguments(),
                    backend.environment(),
                    10_000,
                    client
                )
            }
        }
    }
}

object Diagnostics {
    fun describe(
        context: Context,
        env: OpenCodeEnvironment.Prepared,
        mode: String,
        linux: LinuxEnvironment.Prepared? = null
    ): String {
        val binary = env.binary
        val shim = env.shim
        return buildString {
            appendLine("OpenCode Termux diagnostics")
            appendLine("mode: $mode")
            appendLine("app: ${context.packageName} ${versionName(context)}")
            appendLine("Android API: ${Build.VERSION.SDK_INT}")
            appendLine("primary ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
            val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            appendLine("ignores battery optimization: ${Build.VERSION.SDK_INT < Build.VERSION_CODES.M || power.isIgnoringBatteryOptimizations(context.packageName)}")
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val activeNetwork = connectivity.activeNetwork
            val networkCapabilities = activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
            appendLine("network has internet: ${networkCapabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true}")
            appendLine("network validated: ${networkCapabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true}")
            appendLine("background data policy: ${connectivity.restrictBackgroundStatus}")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("nativeLibraryDir: ${env.nativeLibraryDir?.absolutePath ?: "<missing>"}")
            appendLine("binary: ${binary?.absolutePath ?: "<missing>"}")
            appendLine("binary size: ${binary?.takeIf { it.isFile }?.length() ?: 0}")
            appendLine("binary executable: ${binary?.canExecute() ?: false}")
            appendLine("crhandler: ${shim?.absolutePath ?: "<missing>"} (${shim?.takeIf { it.isFile }?.length() ?: 0} bytes)")
            appendLine("HOME: ${env.home.absolutePath}")
            val sessionDb = File(env.home, ".local/share/opencode/opencode.db")
            appendLine("OpenCode session database: ${sessionDb.absolutePath}")
            appendLine("session database exists: ${sessionDb.isFile} (${sessionDb.length()} bytes)")
            appendLine("session directory filter: disabled by app")
            appendLine("projects: ${env.projects.absolutePath}")
            appendLine("TMPDIR: ${env.tmp.absolutePath}")
            appendLine("storage: ${StorageAccess.describe(context)}")
            appendLine("su available: ${RuntimeManager.isRootAvailable()}")
            appendLine("root mode enabled: ${RuntimeManager.isRootModeEnabled(context)}")
            appendLine("rish available: ${ProcessVisibility.findRish() != null}")
            appendLine("linux installed: ${LinuxEnvironment.isInstalled(context)}")
            appendLine("linux rootfs: ${File(context.filesDir, "linux/rootfs").absolutePath}")
            if (linux != null) {
                appendLine("proot: ${linux.proot.absolutePath}")
                appendLine("proot loader: ${linux.loader.absolutePath}")
                appendLine("linux storage: ${linux.storage?.absolutePath ?: "<not mounted>"}")
            }
            if (env.fatalIssues.isNotEmpty()) {
                appendLine("fatal issues:")
                env.fatalIssues.forEach { appendLine("- $it") }
            }
            if (env.warnings.isNotEmpty()) {
                appendLine("warnings:")
                env.warnings.forEach { appendLine("- $it") }
            }
        }
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    }.getOrDefault("unknown")
}
