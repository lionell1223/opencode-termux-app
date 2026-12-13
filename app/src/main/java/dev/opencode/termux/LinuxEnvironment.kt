package dev.opencode.termux

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.IOException

object LinuxEnvironment {
    const val MODE_LINUX = "linux"
    const val MODE_PYTHON = "python"
    const val MODE_BOOTSTRAP = "bootstrap"

    const val ROOTFS_ASSET = "linux-rootfs.tar.gz.bin"
    const val ROOTFS_VERSION = "1"
    const val PROOT_NAME = "libproot.so"
    const val LOADER_NAME = "libproot-loader.so"
    const val TALLOC_NAME = "libtalloc.so"
    const val SHMEM_NAME = "libandroid-shmem.so"
    const val GUESTCMD_NAME = "libguestcmd.so"

    private const val ROOTFS_MARKER = ".opencode-rootfs-version"
    private const val GUEST_HOME = "/home/opencode"
    private const val GUEST_STORAGE = "/sdcard"

    /**
     * Resolve /data/data <-> /data/user/0 (and any other storage symlinks) so the
     * proot bind sources match the paths agents and tools actually use. proot
     * matches bind paths textually; a bind on /data/user/0/... does not satisfy
     * a guest request for /data/data/... even though they are the same storage.
     */
    private fun canonical(file: File): File =
        runCatching { file.canonicalFile }.getOrDefault(file.absoluteFile)

    data class Prepared(
        val rootfs: File,
        val nativeLibraryDir: File,
        val proot: File,
        val loader: File,
        val tmp: File,
        val storage: File?,
        val warnings: List<String>,
        val projectsDir: File,
        val homeDir: File,
        val cacheDir: File
    ) {
        fun environment(): Array<String> {
            return arrayOf(
                "HOME=$GUEST_HOME",
                "PATH=/home/opencode/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "SHELL=/bin/bash",
                "USER=opencode",
                "LOGNAME=opencode",
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                "LANG=C.UTF-8",
                "LC_ALL=C.UTF-8",
                "TMPDIR=/tmp",
                "TMP=/tmp",
                "TEMP=/tmp",
                "PYTHONUNBUFFERED=1",
                "PIP_BREAK_SYSTEM_PACKAGES=1",
                "SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt",
                "PROOT_LOADER=${loader.absolutePath}",
                "PROOT_TMP_DIR=${tmp.absolutePath}",
                "OPENCODE_ROOTFS=${rootfs.absolutePath}",
                "OPENCODE_PROOT=${proot.absolutePath}",
                "OPENCODE_LOADER=${loader.absolutePath}",
                "OPENCODE_TMP_DIR=${tmp.absolutePath}",
                "OPENCODE_PROJECTS=${projectsDir.absolutePath}",
                "OPENCODE_HOME=${homeDir.absolutePath}",
                "OPENCODE_CACHE=${cacheDir.absolutePath}"
            )
        }

        fun arguments(mode: String): Array<String> {
            val cwd = canonical(File(".")).absolutePath
            val workDir = if (isUnder(cwd, projectsDir) || isUnder(cwd, homeDir) || isUnder(cwd, cacheDir)) {
                cwd
            } else {
                GUEST_HOME
            }
            val args = mutableListOf(
                "--kill-on-exit",
                "--link2symlink",
                "-0",
                "-r", rootfs.absolutePath,
                "-w", workDir,
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "-b", "${projectsDir.absolutePath}:${projectsDir.absolutePath}",
                "-b", "${homeDir.absolutePath}:${homeDir.absolutePath}",
                "-b", "${cacheDir.absolutePath}:${cacheDir.absolutePath}"
            )
            storage?.let {
                args += listOf(
                    "-b", "${it.absolutePath}:$GUEST_STORAGE",
                    "-b", "${it.absolutePath}:/mnt/sdcard",
                    "-b", "${it.absolutePath}:/storage/emulated/0"
                )
            }
            when (mode) {
                MODE_PYTHON -> args += "/usr/bin/python3"
                MODE_BOOTSTRAP -> args += listOf(
                    "/bin/bash",
                    "-l",
                    "-c",
                    "bash ${PythonBootstrap.GUEST_PATH}; bash ${NodeBootstrap.GUEST_PATH}; bash ${ReaBootstrap.GUEST_PATH}"
                )
                else -> args += listOf("/bin/bash", "-l")
            }
            return args.toTypedArray()
        }

        private fun isUnder(path: String, dir: File): Boolean {
            val prefix = dir.absolutePath
            return path.startsWith(prefix + "/") || path == prefix
        }
    }

    fun isInstalled(context: Context): Boolean {
        val marker = File(File(context.filesDir, "linux/rootfs"), ROOTFS_MARKER)
        return marker.isFile && marker.readText().trim() == ROOTFS_VERSION
    }

    fun status(context: Context): String {
        return if (isInstalled(context)) {
            "Linux: installed. Python, Node/npm (via bootstrap), bash, nano, git and curl are available."
        } else {
            "Linux: included in the APK and installed on first use (about 89 MB extracted)."
        }
    }

    @Synchronized
    fun prepare(context: Context, onProgress: ((String) -> Unit)? = null): Prepared {
        // VM / emulator gate: this APK ships arm64-v8a only.
        val abis = android.os.Build.SUPPORTED_ABIS.joinToString()
        if (!android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "arm64" }) {
            throw IOException(
                "Bootstrap failed: this build is arm64-only. Current ABIs=[$abis]. " +
                    "Use an arm64 system image (Google APIs ARM 64), not an x86_64 AVD without ARM translation."
            )
        }

        val baseDir = context.filesDir
        val linuxDir = File(baseDir, "linux")
        val tmp = File(context.cacheDir, "linux-tmp")
        ensureDirectory(linuxDir)
        ensureDirectory(tmp)

        // Rootfs extract needs ~120 MB free; leave headroom for OpenCode payload.
        val freeBytes = baseDir.usableSpace
        val needBytes = 200L * 1024L * 1024L
        if (freeBytes >= 0 && freeBytes < needBytes) {
            throw IOException(
                "Bootstrap failed: not enough free storage (${freeBytes / (1024 * 1024)} MB free, need ~200 MB). " +
                    "Free space on the emulated device or wipe the app data and retry."
            )
        }

        val nativeDir = context.applicationInfo.nativeLibraryDir?.let(::File)
            ?: throw IOException("nativeLibraryDir is unavailable.")
        if (!nativeDir.isDirectory) {
            throw IOException("nativeLibraryDir is not a directory: ${nativeDir.absolutePath}")
        }

        val proot = try {
            requireRuntime(nativeDir, PROOT_NAME)
        } catch (e: IOException) {
            throw IOException(
                "Bootstrap failed: missing $PROOT_NAME under ${nativeDir.absolutePath} (ABIs=[$abis]). " +
                    "Wrong-ABI install or corrupted APK. ${e.message}",
                e
            )
        }
        val loader = try {
            requireRuntime(nativeDir, LOADER_NAME)
        } catch (e: IOException) {
            throw IOException(
                "Bootstrap failed: missing $LOADER_NAME. Emulators need the bundled proot-loader. ${e.message}",
                e
            )
        }
        requireRuntime(nativeDir, TALLOC_NAME)
        requireRuntime(nativeDir, SHMEM_NAME)

        val rootfs = ensureRootfs(context, linuxDir, onProgress)
        writePkgShim(rootfs)
        writeBootstrapScript(rootfs)
        installReaInspector(context, rootfs)
        ensureBindTargets(rootfs)
        val warnings = mutableListOf<String>()

        // BUG 5: repair resolv.conf once during prepare (deduplicated from per-command script)
        try {
            GuestDns.ensure(rootfs, GuestDns.androidCandidates())
        } catch (error: Exception) {
            warnings += "DNS setup failed: ${error.message}. Name lookup inside Linux may not work."
        }

        val storage = StorageAccess.storageRoot(context)?.let(::canonical)
        if (storage == null) {
            warnings += "File access is not granted, so /sdcard is not mounted. " +
                "Use Menu > Grant file access, then restart the Linux shell."
        }

        val projectsDir = canonical(File(baseDir, "projects"))
        val homeDir = canonical(File(baseDir, "home"))
        val cacheDir = canonical(context.cacheDir)

        return Prepared(
            rootfs = rootfs,
            nativeLibraryDir = nativeDir,
            proot = proot,
            loader = loader,
            tmp = tmp,
            storage = storage,
            warnings = warnings,
            projectsDir = projectsDir,
            homeDir = homeDir,
            cacheDir = cacheDir
        )
    }


    private fun installReaInspector(context: Context, rootfs: File) {
        val binDir = File(rootfs, "usr/local/bin")
        ensureDirectory(binDir)
        val inspector = File(binDir, "rea_inspect.py")
        context.assets.open("opencode-agent/bin/rea_inspect.py").use { input ->
            inspector.outputStream().use { output -> input.copyTo(output) }
        }
        if (!inspector.setExecutable(true, false) && !inspector.canExecute()) {
            throw IOException("Unable to install REA inspector: ${inspector.absolutePath}")
        }
        val launcher = File(binDir, "rea-inspect")
        val launcherText = "#!/bin/sh\nexec python3 /usr/local/bin/rea_inspect.py \"\$@\"\n"
        if (!launcher.isFile || launcher.readText() != launcherText) launcher.writeText(launcherText)
        if (!launcher.setExecutable(true, false) && !launcher.canExecute()) {
            throw IOException("Unable to install REA launcher: ${launcher.absolutePath}")
        }

        // Native r2ghidra is a C++ plugin; it does not start the JVM.
        for ((asset, name) in listOf(
            "opencode-agent/bin/rea-native-setup.sh" to "rea-native-setup",
            "opencode-agent/bin/rea-decompile" to "rea-decompile"
        )) {
            val output = File(binDir, name)
            context.assets.open(asset).use { input ->
                output.outputStream().use { target -> input.copyTo(target) }
            }
            if (!output.setExecutable(true, false) && !output.canExecute()) {
                throw IOException("Unable to install $name: ${output.absolutePath}")
            }
        }
    }

    fun writePkgShim(rootfs: File) {
        val target = File(rootfs, PkgShim.GUEST_PATH.removePrefix("/"))
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Unable to create directory: ${parent.absolutePath}")
        }
        if (!target.isFile || target.readText() != PkgShim.SCRIPT) {
            target.writeText(PkgShim.SCRIPT)
        }
        if (!target.setExecutable(true, false) && !target.canExecute()) {
            throw IOException("Unable to make the pkg shim executable: ${target.absolutePath}")
        }
    }

    private fun ensureBindTargets(rootfs: File) {
        listOf("sdcard", "mnt/sdcard", "storage/emulated/0").forEach { relative ->
            val dir = File(rootfs, relative)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Unable to create bind target: ${dir.absolutePath}")
            }
        }
    }

    fun writeBootstrapScript(rootfs: File) {
        for ((path, script) in listOf(
            PythonBootstrap.GUEST_PATH to PythonBootstrap.SCRIPT,
            NodeBootstrap.GUEST_PATH to NodeBootstrap.SCRIPT,
            ReaBootstrap.GUEST_PATH to ReaBootstrap.SCRIPT
        )) {
            val target = File(rootfs, path.removePrefix("/"))
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Unable to create directory: ${parent.absolutePath}")
            }
            target.writeText(script)
            if (!target.setExecutable(true, false) && !target.canExecute()) {
                throw IOException("Unable to make the bootstrap script executable: ${target.absolutePath}")
            }
        }
    }

    private fun ensureRootfs(
        context: Context,
        linuxDir: File,
        onProgress: ((String) -> Unit)?
    ): File {
        val rootfs = File(linuxDir, "rootfs")
        val marker = File(rootfs, ROOTFS_MARKER)
        if (marker.isFile && marker.readText().trim() == ROOTFS_VERSION) {
            return rootfs
        }

        val staging = File(linuxDir, "rootfs.new")
        staging.deleteRecursively()
        ensureDirectory(staging)
        onProgress?.invoke("Installing the Linux environment (first use only)...")
        try {
            context.assets.open(ROOTFS_ASSET).use { input ->
                RootfsArchive.extract(input, staging) { count ->
                    if (count % 500 == 0) {
                        onProgress?.invoke("Installing the Linux environment ($count files)...")
                    }
                }
            }
            File(staging, ROOTFS_MARKER).writeText(ROOTFS_VERSION)
            rootfs.deleteRecursively()
            if (!staging.renameTo(rootfs)) {
                throw IOException("Unable to activate the installed Linux environment.")
            }
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw IOException(
                "Bootstrap failed while extracting the Linux rootfs: ${error.message}. " +
                    "On VMs this is usually low disk, killed process, or interrupted install. " +
                    "Clear app storage and retry.",
                error
            )
        }
        return rootfs
    }

    private fun requireRuntime(nativeDir: File, name: String): File {
        val file = File(nativeDir, name)
        if (!file.isFile) {
            throw IOException("Missing Linux runtime component $name in nativeLibraryDir.")
        }
        if (!file.canExecute() && !file.setExecutable(true, false) && !file.canExecute()) {
            throw IOException("Linux runtime component is not executable: ${file.absolutePath}")
        }
        if (!hasElfMagic(file)) {
            throw IOException("Linux runtime component is not an ELF file: ${file.absolutePath}")
        }
        return file
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Unable to create directory: ${dir.absolutePath}")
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
