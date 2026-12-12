package dev.opencode.termux

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files

/**
 * Prepares the private OpenCode home and validates the native executable shipped in
 * applicationInfo.nativeLibraryDir.
 */
object OpenCodeEnvironment {
    const val BINARY_NAME = "libopencode.so"
    const val SHIM_NAME = "libopencode-crhandler.so"
    const val MIN_TESTED_API = Build.VERSION_CODES.P

    data class Prepared(
        val home: File,
        val projects: File,
        val tmp: File,
        val run: File,
        val bin: File,
        val usrBin: File,
        val nativeLibraryDir: File?,
        val binary: File?,
        val shim: File?,
        val fatalIssues: List<String>,
        val warnings: List<String>
    ) {
        val isReady: Boolean get() = fatalIssues.isEmpty()

        fun environment(context: Context): Array<String> {
            val nativeDir = nativeLibraryDir?.absolutePath ?: ""
            val filesDir = context.filesDir
            val cacheDir = context.cacheDir
            val rootfs = File(filesDir, "linux/rootfs")
            val proot = File(nativeLibraryDir, LinuxEnvironment.PROOT_NAME)
            val loader = File(nativeLibraryDir, LinuxEnvironment.LOADER_NAME)
            val tmpLinux = File(cacheDir, "linux-tmp")
            val storage = StorageAccess.storageRoot(context)
            val env = mutableListOf(
                "HOME=${home.absolutePath}",
                "TMPDIR=${tmp.absolutePath}",
                "XDG_CONFIG_HOME=${File(home, ".config").absolutePath}",
                "XDG_DATA_HOME=${File(home, ".local/share").absolutePath}",
                "XDG_STATE_HOME=${File(home, ".local/state").absolutePath}",
                "XDG_CACHE_HOME=${File(home, ".cache").absolutePath}",
                "XDG_RUNTIME_DIR=${run.absolutePath}",
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                // BUG 6: shims live only in $filesDir/bin; $filesDir/usr/bin removed from PATH
                "PATH=$nativeDir:${bin.absolutePath}:/system/bin",
                "LD_LIBRARY_PATH=$nativeDir",
                "LANG=C.UTF-8",
                "LC_ALL=C.UTF-8",
                "SHELL=/system/bin/sh",
                "ANDROID_ROOT=/system",
                "ANDROID_DATA=/data",
                // BUG 1: proot config for the native guestcmd dispatcher. PROOT_LOADER and
                // PROOT_TMP_DIR must also be in the host environment of the shim process:
                // /data is mounted noexec, so proot cannot map its loader without them.
                "PROOT_LOADER=${loader.absolutePath}",
                "PROOT_TMP_DIR=${tmpLinux.absolutePath}",
                "OPENCODE_ROOTFS=${rootfs.absolutePath}",
                "OPENCODE_PROOT=${proot.absolutePath}",
                "OPENCODE_LOADER=${loader.absolutePath}",
                "OPENCODE_TMP_DIR=${tmpLinux.absolutePath}",
                "OPENCODE_PROJECTS=${projects.absolutePath}",
                "OPENCODE_HOME=${home.absolutePath}",
                "OPENCODE_CACHE=${cacheDir.absolutePath}"
            )
            // BUG 2: an empty OPENCODE_STORAGE used to become ":/sdcard" binds.
            storage?.let { env += "OPENCODE_STORAGE=${it.absolutePath}" }
            return env.toTypedArray()
        }
    }

    @Synchronized
    fun prepare(context: Context): Prepared {
        val filesDir = context.filesDir
        val home = File(filesDir, "home")
        val projects = File(filesDir, "projects")
        val bin = File(filesDir, "bin")
        val usrBin = File(filesDir, "usr/bin")
        val tmp = File(context.cacheDir, "tmp")
        val run = File(context.cacheDir, "run")
        val config = File(home, ".config")
        val data = File(home, ".local/share")
        val state = File(home, ".local/state")
        val cache = File(home, ".cache")

        listOf(home, projects, bin, tmp, run, config, data, state, cache).forEach { dir ->
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Unable to create required directory: ${dir.absolutePath}")
            }
        }

        val fatal = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val nativeDir = context.applicationInfo.nativeLibraryDir?.let(::File)
        if (nativeDir == null || !nativeDir.isDirectory) {
            fatal += "nativeLibraryDir is unavailable. Install the arm64-v8a APK."
        }

        val binary = nativeDir?.let { File(it, BINARY_NAME) }
        val shim = nativeDir?.let { File(it, SHIM_NAME) }

        if (binary == null || !binary.isFile) {
            fatal += "Missing ${BINARY_NAME} in nativeLibraryDir."
        } else {
            if (!binary.canExecute()) {
                val madeExecutable = binary.setExecutable(true, false)
                if (!madeExecutable && !binary.canExecute()) {
                    fatal += "OpenCode binary is not executable: ${binary.absolutePath}"
                }
            }
            if (!hasElfMagic(binary)) {
                fatal += "OpenCode payload is not an ELF executable."
            }
        }

        if (shim == null || !shim.isFile) {
            fatal += "Missing runtime dependency $SHIM_NAME in nativeLibraryDir."
        }

        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
            fatal += "This build only supports arm64-v8a devices."
        }

        if (Build.VERSION.SDK_INT < MIN_TESTED_API) {
            warnings += "The bundled OpenCode 2.3.2 build targets Android 9 (API 28) or newer. " +
                "This device is API ${Build.VERSION.SDK_INT}; the launch may fail."
        }

        createOpenCodeSymlink(bin, binary)

        try {
            LinuxShims.install(context, nativeDir)
        } catch (error: Exception) {
            warnings += "Linux command shims could not be installed: ${error.message}"
        }

        // Auto-train: install memory agent prompt + mem tool schema into OpenCode home
        // so the agent picks them up without pasting chat instructions.
        try {
            installMemoryAgent(context, home, projects)
        } catch (error: Exception) {
            warnings += "Memory agent auto-install skipped: ${error.message}"
        }

        try {
            installMemShim(bin, nativeDir)
        } catch (error: Exception) {
            warnings += "mem shim install skipped: ${error.message}"
        }

        return Prepared(
            home = home,
            projects = projects,
            tmp = tmp,
            run = run,
            bin = bin,
            usrBin = usrBin,
            nativeLibraryDir = nativeDir,
            binary = binary,
            shim = shim,
            fatalIssues = fatal,
            warnings = warnings
        )
    }

    private fun createOpenCodeSymlink(binDir: File, binary: File?) {
        if (binary == null || !binary.isFile) return
        val link = File(binDir, "opencode")
        try {
            if (Files.isSymbolicLink(link.toPath())) {
                val currentTarget = Files.readSymbolicLink(link.toPath())
                if (currentTarget != binary.toPath()) {
                    Files.delete(link.toPath())
                    Files.createSymbolicLink(link.toPath(), binary.toPath())
                }
            } else if (!link.exists()) {
                Files.createSymbolicLink(link.toPath(), binary.toPath())
            }
        } catch (_: Exception) {
            // A direct launch from nativeLibraryDir does not depend on this convenience link.
        }
    }

    private fun hasElfMagic(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { input ->
                val magic = ByteArray(4)
                input.read(magic) == 4 &&
                    magic[0] == 0x7f.toByte() &&
                    magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }
}
