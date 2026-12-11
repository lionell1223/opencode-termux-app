package dev.opencode.termux

import android.app.Application

/**
 * Extracts the bundled rootfs off the UI thread so PATH shims work before the
 * user opens a Linux session. Tied to the process, not to an activity, so
 * leaving the launcher cannot abort the install.
 */
class OpenCodeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (LinuxEnvironment.isInstalled(this)) return
        Thread {
            runCatching { LinuxEnvironment.prepare(this) }
        }.apply {
            name = "rootfs-install"
            isDaemon = true
        }.start()
    }
}
