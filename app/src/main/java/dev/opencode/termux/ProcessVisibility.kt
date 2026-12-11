package dev.opencode.termux

import java.io.File

object ProcessVisibility {
    val RISH_CANDIDATES = listOf(
        "/data/data/com.termux/files/usr/bin/rish",
        "/system/bin/rish",
        "/system/xbin/rish"
    )

    fun findRish(): File? {
        RISH_CANDIDATES.forEach { path ->
            val file = File(path)
            if (file.isFile && file.canExecute()) return file
        }
        val path = System.getenv("PATH") ?: return null
        return path.split(File.pathSeparator)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { File(it, "rish") }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    fun psAllCommand(rishAvailable: Boolean): String {
        return if (rishAvailable) "rish -c 'ps -A'" else "ps -A"
    }

    fun adbInstructions(): String {
        return """
            |Full process listing on non-rooted Android
            |
            |ADB (wireless debugging):
            |  1. Enable Developer options > Wireless debugging.
            |  2. Pair once:  adb pair <phone-ip>:<pair-port>
            |  3. Connect:    adb connect <phone-ip>:<debug-port>
            |  4. List:       adb shell ps -A
            |
            |Shizuku (ADB shell privileges for apps):
            |  1. Install Shizuku and start it through wireless debugging.
            |  2. Install rish (the Shizuku shell client) and open this app.
            |  3. Run:        rish -c 'ps -A'
            |
            |ADB and Shizuku are not root. They grant the shell user's
            |visibility, not kernel-level access.
            |
            |Inside PRoot, /proc is bind-mounted from Android, which uses
            |hidepid=2: you normally see only this app's own processes.
            |PRoot cannot bypass that. Use ADB/Shizuku above, or real root
            |mode (chroot) if su is available.
        """.trimMargin()
    }
}
