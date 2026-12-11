package dev.opencode.termux

import android.content.Context
import java.io.File

enum class RuntimeKind(val label: String) {
    PROOT("PRoot (simulated root)"),
    CHROOT("chroot (real root)")
}

data class RuntimeSelection(
    val kind: RuntimeKind,
    val su: File?,
    val warnings: List<String>
)

object RuntimeManager {
    const val PREFS = "runtime_prefs"
    const val PREF_ROOT_MODE = "root_mode"

    val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su"
    )

    fun findSu(): File? {
        SU_CANDIDATES.forEach { path ->
            val file = File(path)
            if (file.isFile && file.canExecute()) return file
        }
        val path = System.getenv("PATH") ?: return null
        return path.split(File.pathSeparator)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { File(it, "su") }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    fun isRootAvailable(): Boolean = findSu() != null

    fun isRootModeEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_ROOT_MODE, false)
    }

    fun setRootModeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_ROOT_MODE, enabled)
            .apply()
    }

    /**
     * Root mode only ever selects chroot when `su` is actually present. A missing
     * `su` falls back to PRoot, which simulates uid 0 but grants no real
     * privileges and cannot change kernel or SELinux state.
     */
    fun select(rootRequested: Boolean, rootAvailable: Boolean): RuntimeKind {
        return if (rootRequested && rootAvailable) RuntimeKind.CHROOT else RuntimeKind.PROOT
    }

    fun select(context: Context, rootRequested: Boolean): RuntimeSelection {
        val su = findSu()
        val kind = select(rootRequested, su != null)
        val warnings = if (rootRequested && su == null) {
            listOf(
                "Root mode was requested but su was not detected. " +
                    "Using PRoot with simulated root; no real privileges are granted."
            )
        } else {
            emptyList()
        }
        return RuntimeSelection(kind, su, warnings)
    }

    fun describePrivilege(rootAvailable: Boolean): String {
        return if (rootAvailable) {
            "su detected. Root mode starts a real chroot with real kernel privileges. " +
                "Off uses PRoot, which only simulates uid 0."
        } else {
            "su not detected. PRoot simulates uid 0 by intercepting syscalls; it grants " +
                "no real privileges and cannot bypass process-visibility restrictions."
        }
    }
}

/**
 * Non-root backend. PRoot intercepts system calls and fakes uid 0; it grants
 * no real privileges and cannot bypass Android's process-visibility rules.
 */
class ProotBackend(
    private val linux: LinuxEnvironment.Prepared,
    private val mode: String
) {
    fun command(): String = linux.proot.absolutePath

    fun workingDirectory(): String = linux.rootfs.absolutePath

    fun arguments(): Array<String> = linux.arguments(mode)

    fun environment(): Array<String> = linux.environment()
}

/**
 * Real root backend. The whole setup runs inside a root shell so that bind
 * mounts and chroot are performed with real kernel privileges.
 */
class ChrootBackend(
    private val rootfs: File,
    private val su: File,
    private val storage: File?,
    private val mode: String
) {
    fun command(): String = su.absolutePath

    fun workingDirectory(): String = rootfs.absolutePath

    fun arguments(): Array<String> = arrayOf("-c", launchScript(rootfs.absolutePath, storage?.absolutePath, mode))

    companion object {
        fun guestCommand(mode: String): String {
            return when (mode) {
                LinuxEnvironment.MODE_PYTHON ->
                    "/usr/bin/env HOME=/home/opencode /usr/bin/python3"
                LinuxEnvironment.MODE_BOOTSTRAP ->
                    "/usr/bin/env HOME=/home/opencode /bin/bash -lc " +
                        shellQuote("cd /home/opencode && bash " + PythonBootstrap.GUEST_PATH)
                else ->
                    "/usr/bin/env HOME=/home/opencode /bin/bash -lc 'cd /home/opencode && exec bash -l'"
            }
        }

        fun launchScript(rootfsPath: String, storagePath: String?, mode: String): String {
            val rootfs = shellQuote(rootfsPath)
            return buildString {
                appendLine("set -u")
                appendLine("ROOTFS=$rootfs")
                appendLine("cleanup() {")
                appendLine("  umount \"\$ROOTFS/storage/emulated/0\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/sdcard\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/mnt/sdcard\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/dev/pts\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/dev\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/sys\" 2>/dev/null || true")
                appendLine("  umount \"\$ROOTFS/proc\" 2>/dev/null || true")
                appendLine("}")
                appendLine("trap cleanup EXIT")
                appendLine("trap 'exit 129' HUP")
                appendLine("trap 'exit 130' INT")
                appendLine("trap 'exit 143' TERM")
                appendLine("if ! command -v chroot >/dev/null 2>&1; then")
                appendLine("  echo 'chroot: the chroot binary is not available on this device.' >&2")
                appendLine("  exit 127")
                appendLine("fi")
                appendLine("for dir in proc sys dev dev/pts sdcard mnt/sdcard storage storage/emulated storage/emulated/0 home/opencode; do mkdir -p \"\$ROOTFS/\$dir\"; done")
                appendLine("mount --bind /proc \"\$ROOTFS/proc\" || {")
                appendLine("  echo 'chroot: cannot mount /proc. SELinux may block it; SELinux was not changed.' >&2")
                appendLine("  exit 3")
                appendLine("}")
                appendLine("if mount -o remount,hidepid=0 \"\$ROOTFS/proc\" 2>/dev/null; then")
                appendLine("  echo 'chroot: /proc remounted with hidepid=0 (full process visibility).'")
                appendLine("else")
                appendLine("  echo 'chroot: warning: could not remount /proc with hidepid=0. ps -A may be filtered. SELinux may block this; SELinux was not changed.' >&2")
                appendLine("fi")
                appendLine("mount --bind /sys \"\$ROOTFS/sys\" 2>/dev/null || echo 'chroot: warning: /sys bind failed' >&2")
                appendLine("mount --bind /dev \"\$ROOTFS/dev\" 2>/dev/null || echo 'chroot: warning: /dev bind failed' >&2")
                appendLine("mount --bind /dev/pts \"\$ROOTFS/dev/pts\" 2>/dev/null || echo 'chroot: warning: /dev/pts bind failed' >&2")
                if (storagePath != null) {
                    val storage = shellQuote(storagePath)
                    appendLine("STORAGE=$storage")
                    appendLine("if [ -d \"\$STORAGE\" ]; then")
                    appendLine("  mount --bind \"\$STORAGE\" \"\$ROOTFS/sdcard\" 2>/dev/null || echo 'chroot: warning: /sdcard bind failed' >&2")
                    appendLine("  mount --bind \"\$STORAGE\" \"\$ROOTFS/mnt/sdcard\" 2>/dev/null || true")
                    appendLine("  mount --bind \"\$STORAGE\" \"\$ROOTFS/storage/emulated/0\" 2>/dev/null || true")
                    appendLine("fi")
                }
                appendLine("if [ ! -s \"\$ROOTFS/etc/resolv.conf\" ]; then")
                appendLine("  DNS=\"\$(getprop net.dns1 2>/dev/null || true)\"")
                appendLine("  if [ -n \"\$DNS\" ]; then printf 'nameserver %s\\n' \"\$DNS\" > \"\$ROOTFS/etc/resolv.conf\"; else printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > \"\$ROOTFS/etc/resolv.conf\"; fi")
                appendLine("fi")
                appendLine("export HOME=/home/opencode")
                appendLine("export PATH=/home/opencode/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
                appendLine("export TERM=xterm-256color LANG=C.UTF-8 LC_ALL=C.UTF-8")
                appendLine("export PIP_BREAK_SYSTEM_PACKAGES=1")
                appendLine("export SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt")
                appendLine("chroot \"\$ROOTFS\" " + guestCommand(mode))
                appendLine("exit \$?")
            }
        }

        fun shellQuote(value: String): String {
            return "'" + value.replace("'", "'\\''") + "'"
        }
    }
}
