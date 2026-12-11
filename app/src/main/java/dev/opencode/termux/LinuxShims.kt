package dev.opencode.termux

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Exposes Linux commands on the Android-side PATH so OpenCode and its shell can
 * use Python, pip, pkg and friends. Each shim execs PRoot into the bundled
 * rootfs; nothing is faked and no root is required.
 *
 * Bump [SHIM_VERSION] whenever the generated script changes: shims are rewritten
 * when their content differs, so installed devices pick up the new version.
 */
object LinuxShims {
    const val SHIM_VERSION = 2

    val COMMANDS: LinkedHashMap<String, List<String>> = linkedMapOf(
        "python" to listOf("/usr/bin/python3"),
        "python3" to listOf("/usr/bin/python3"),
        "pip" to listOf("/usr/bin/python3", "-m", "pip"),
        "pip3" to listOf("/usr/bin/python3", "-m", "pip"),
        "pkg" to listOf(PkgShim.GUEST_PATH),
        "bash" to listOf("/bin/bash"),
        "git" to listOf("/usr/bin/git"),
        "nano" to listOf("/usr/bin/nano"),
        "curl" to listOf("/usr/bin/curl"),
        "wget" to listOf("/usr/bin/wget"),
        "openssl" to listOf("/usr/bin/openssl"),
        "sqlite3" to listOf("/usr/bin/sqlite3"),
        "ssh" to listOf("/usr/bin/ssh"),
        "gcc" to listOf("/usr/bin/gcc"),
        "make" to listOf("/usr/bin/make"),
        "cmake" to listOf("/usr/bin/cmake"),
        "node" to listOf("/usr/bin/node"),
        "npx" to listOf("/usr/bin/npx"),
        "npm" to listOf("/usr/bin/npm"),
        "tar" to listOf("/bin/tar"),
        "unzip" to listOf("/usr/bin/unzip"),
        "zip" to listOf("/usr/bin/zip"),
        "vi" to listOf("/usr/bin/vi"),
        "vim" to listOf("/usr/bin/vim")
    )

    /** Termux-style package that installs the missing command, when known. */
    val PACKAGE_HINTS = mapOf(
        "python" to "python",
        "python3" to "python",
        "pip" to "python-pip",
        "pip3" to "python-pip",
        "bash" to "bash",
        "git" to "git",
        "nano" to "nano",
        "curl" to "curl",
        "wget" to "wget",
        "openssl" to "openssl",
        "sqlite3" to "sqlite",
        "ssh" to "openssh",
        "gcc" to "clang",
        "make" to "make",
        "cmake" to "cmake",
        "node" to "nodejs",
        "npx" to "nodejs",
        "npm" to "npm",
        "tar" to "tar",
        "unzip" to "unzip",
        "zip" to "zip",
        "vi" to "vim",
        "vim" to "vim"
    )

    fun install(context: Context, nativeLibraryDir: File?): List<File> {
        if (nativeLibraryDir == null) return emptyList()
        val proot = File(nativeLibraryDir, LinuxEnvironment.PROOT_NAME)
        val loader = File(nativeLibraryDir, LinuxEnvironment.LOADER_NAME)
        if (!proot.isFile || !loader.isFile) return emptyList()

        val rootfs = LinuxEnvironment.rootfsDir(context)
        val tmp = File(context.cacheDir, "linux-tmp")
        if (!tmp.isDirectory && !tmp.mkdirs() && !tmp.isDirectory) {
            throw IOException("Unable to create directory: ${tmp.absolutePath}")
        }
        val storage = StorageAccess.storageRoot(context)
        val dirs = listOf(
            File(context.filesDir, "bin"),
            File(context.filesDir, "usr/bin")
        )
        val written = mutableListOf<File>()
        dirs.forEach { dir ->
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Unable to create directory: ${dir.absolutePath}")
            }
            COMMANDS.forEach { (name, guestCommand) ->
                val target = File(dir, name)
                val content = script(
                    proot = proot,
                    loader = loader,
                    rootfs = rootfs,
                    tmp = tmp,
                    storage = storage,
                    guestCommand = guestCommand
                )
                if (!target.isFile || target.readText() != content) {
                    target.writeText(content)
                }
                if (!target.setExecutable(true, false) && !target.canExecute()) {
                    throw IOException("Unable to make shim executable: ${target.absolutePath}")
                }
                written += target
            }
        }
        return written
    }

    fun script(
        proot: File,
        loader: File,
        rootfs: File,
        tmp: File,
        storage: File?,
        guestCommand: List<String>
    ): String {
        val binds = buildString {
            append(" -b /dev -b /proc -b /sys")
            if (storage != null) {
                val path = shellQuote(storage.absolutePath)
                append(" -b $path:/sdcard -b $path:/mnt/sdcard -b $path:/storage/emulated/0")
            }
        }
        val first = guestCommand.first()
        val hint = PACKAGE_HINTS[File(first).name]
        val commandText = guestCommand.joinToString(" ") { shellQuote(it) }
        return buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# Generated by OpenCode Termux (shim $SHIM_VERSION): runs '${guestCommand.joinToString(" ")}' in the Linux rootfs.")
            appendLine("ROOTFS=${shellQuote(rootfs.absolutePath)}")
            appendLine("if [ ! -f \"\$ROOTFS/.opencode-rootfs-version\" ] || [ ! -x \"\$ROOTFS/bin/busybox\" ]; then")
            appendLine("  echo 'Linux environment is not ready. Installation may still be running; open the app main screen or the Linux shell to finish it.' >&2")
            appendLine("  exit 127")
            appendLine("fi")
            appendLine("if [ ! -x \"\$ROOTFS${first}\" ]; then")
            if (hint != null) {
                appendLine("  echo '${File(first).name} is not installed in the Linux environment. Run: pkg install $hint' >&2")
            } else {
                appendLine("  echo '${File(first).name} is not installed in the Linux environment.' >&2")
            }
            appendLine("  exit 127")
            appendLine("fi")
            appendLine("export PROOT_LOADER=${shellQuote(loader.absolutePath)}")
            appendLine("export PROOT_TMP_DIR=${shellQuote(tmp.absolutePath)}")
            appendLine("mkdir -p \"\$PROOT_TMP_DIR\" 2>/dev/null || true")
            appendLine(
                "exec ${shellQuote(proot.absolutePath)} --kill-on-exit --link2symlink -0" +
                    " -r \"\$ROOTFS\" -w /home/opencode$binds" +
                    " /usr/bin/env -i HOME=/home/opencode" +
                    " PATH=/home/opencode/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" +
                    " TERM=xterm-256color LANG=C.UTF-8 LC_ALL=C.UTF-8 PIP_BREAK_SYSTEM_PACKAGES=1" +
                    " SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt" +
                    " $commandText \"\$@\""
            )
        }
    }

    fun shellQuote(value: String): String {
        return "'" + value.replace("'", "'\\''") + "'"
    }
}
