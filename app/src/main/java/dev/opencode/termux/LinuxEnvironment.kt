package dev.opencode.termux

import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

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

    const val ROOTFS_MARKER = ".opencode-rootfs-version"
    const val ROOTFS_REQUIRED_BYTES = 120L * 1024 * 1024
    val SANITY_ENTRIES = listOf("bin/sh", "usr/bin/env", "usr/bin/python3", "etc/apk", "etc/ssl/certs")
    val DEFAULT_DNS = listOf("1.1.1.1", "8.8.8.8")

    private const val TAG = "LinuxEnvironment"
    private const val GUEST_HOME = "/home/opencode"
    private const val GUEST_STORAGE = "/sdcard"

    data class Prepared(
        val rootfs: File,
        val nativeLibraryDir: File,
        val proot: File,
        val loader: File,
        val tmp: File,
        val storage: File?,
        val warnings: List<String>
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
                "PROOT_TMP_DIR=${tmp.absolutePath}"
            )
        }

        fun arguments(mode: String): Array<String> {
            val args = mutableListOf(
                "--kill-on-exit",
                "--link2symlink",
                "-0",
                "-r", rootfs.absolutePath,
                "-w", GUEST_HOME,
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys"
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
                    "bash ${PythonBootstrap.GUEST_PATH}"
                )
                else -> args += listOf("/bin/bash", "-l")
            }
            return args.toTypedArray()
        }
    }

    fun rootfsDir(context: Context): File = File(context.filesDir, "linux/rootfs")

    fun isInstalled(context: Context): Boolean = isInstalled(rootfsDir(context))

    /**
     * A rootfs is usable only when the version marker matches and the sanity
     * binaries exist. A marker left behind by an interrupted install is
     * therefore repaired instead of trusted.
     */
    fun isInstalled(rootfs: File, version: String = ROOTFS_VERSION): Boolean {
        val marker = File(rootfs, ROOTFS_MARKER)
        if (!marker.isFile || marker.readText().trim() != version) return false
        return missingSanityEntries(rootfs).isEmpty()
    }

    fun missingSanityEntries(rootfs: File): List<String> {
        return SANITY_ENTRIES.filter { entry ->
            val path = File(rootfs, entry).toPath()
            !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
        }
    }

    fun hasEnoughSpace(availableBytes: Long, requiredBytes: Long = ROOTFS_REQUIRED_BYTES): Boolean {
        return availableBytes >= requiredBytes
    }

    fun normalizeDns(value: String?): String? {
        val raw = value?.trim()?.substringBefore('%') ?: return null
        if (raw.isEmpty()) return null
        val ipv4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(raw)
        if (ipv4 != null) {
            val valid = ipv4.groupValues.drop(1).all { it.toInt() in 0..255 }
            return if (valid) raw else null
        }
        if (raw.contains(':') && Regex("^[0-9a-fA-F:]+$").matches(raw)) return raw
        return null
    }

    fun resolvConf(servers: List<String?>): String {
        val valid = servers.mapNotNull(::normalizeDns).distinct()
        val finalServers = if (valid.isEmpty()) DEFAULT_DNS else valid
        return finalServers.joinToString("\n", postfix = "\n") { "nameserver $it" }
    }

    fun ensureDns(rootfs: File, servers: List<String?>) {
        val target = File(rootfs, "etc/resolv.conf")
        if (target.isFile && target.length() > 0) return
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Unable to create directory: ${parent.absolutePath}")
        }
        if (Files.isSymbolicLink(target.toPath())) target.delete()
        target.writeText(resolvConf(servers))
    }

    fun status(context: Context): String {
        return if (isInstalled(context)) {
            "Linux: installed. Python 3, pip, bash, apk/pkg, git and curl are available."
        } else {
            "Linux: not installed yet. Installation starts automatically and can be retried from the Linux shell."
        }
    }

    @Synchronized
    fun prepare(context: Context, onProgress: ((String) -> Unit)? = null): Prepared {
        val baseDir = context.filesDir
        val linuxDir = File(baseDir, "linux")
        val tmp = File(context.cacheDir, "linux-tmp")
        ensureDirectory(linuxDir)
        ensureDirectory(tmp)

        val nativeDir = context.applicationInfo.nativeLibraryDir?.let(::File)
            ?: throw IOException("nativeLibraryDir is unavailable.")
        if (!nativeDir.isDirectory) {
            throw IOException("nativeLibraryDir is not a directory: ${nativeDir.absolutePath}")
        }

        val proot = requireRuntime(nativeDir, PROOT_NAME)
        val loader = requireRuntime(nativeDir, LOADER_NAME)
        requireRuntime(nativeDir, TALLOC_NAME)
        requireRuntime(nativeDir, SHMEM_NAME)

        val rootfs = ensureRootfs(context, linuxDir, onProgress)
        writePkgShim(rootfs)
        ensureBindTargets(rootfs)
        ensureDns(rootfs, androidDnsServers(context))

        val warnings = mutableListOf<String>()
        if (!File(rootfs, "etc/apk/repositories").isFile) {
            warnings += "The rootfs has no /etc/apk/repositories; pkg install will not work."
        }
        val storage = StorageAccess.storageRoot(context)
        if (storage == null) {
            warnings += "File access is not granted, so /sdcard is not mounted. " +
                "Use Menu > Grant file access, then restart the Linux shell."
        }

        return Prepared(
            rootfs = rootfs,
            nativeLibraryDir = nativeDir,
            proot = proot,
            loader = loader,
            tmp = tmp,
            storage = storage,
            warnings = warnings
        )
    }

    private fun androidDnsServers(context: Context): List<String?> {
        val servers = mutableListOf<String?>()
        runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = manager?.activeNetwork
            manager?.getLinkProperties(network)?.dnsServers?.forEach { address ->
                servers += address.hostAddress
            }
        }.onFailure { Log.w(TAG, "Unable to read DNS servers: ${it.message}") }
        return servers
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
        val target = File(rootfs, PythonBootstrap.GUEST_PATH.removePrefix("/"))
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Unable to create directory: ${parent.absolutePath}")
        }
        target.writeText(PythonBootstrap.SCRIPT)
        if (!target.setExecutable(true, false) && !target.canExecute()) {
            throw IOException("Unable to make the bootstrap script executable: ${target.absolutePath}")
        }
    }

    private fun ensureRootfs(
        context: Context,
        linuxDir: File,
        onProgress: ((String) -> Unit)?
    ): File {
        val rootfs = File(linuxDir, "rootfs")
        if (isInstalled(rootfs)) return rootfs

        if (rootfs.exists()) {
            Log.w(TAG, "Existing Linux rootfs is incomplete or has a stale version; reinstalling.")
            onProgress?.invoke("Repairing the Linux environment...")
        }

        val available = StatFs(context.filesDir.absolutePath).availableBytes
        if (!hasEnoughSpace(available)) {
            throw IOException(
                "Not enough free space for the Linux environment: " +
                    "${available / (1024 * 1024)} MB available, " +
                    "about ${ROOTFS_REQUIRED_BYTES / (1024 * 1024)} MB required."
            )
        }

        val staging = File(linuxDir, "rootfs.new")
        staging.deleteRecursively()
        ensureDirectory(staging)
        onProgress?.invoke("Installing the Linux environment (first use only)...")
        try {
            context.assets.open(ROOTFS_ASSET).use { input ->
                RootfsArchive.extract(
                    input,
                    staging,
                    onProgress = { count ->
                        if (count % 500 == 0) {
                            onProgress?.invoke("Installing the Linux environment ($count files)...")
                        }
                    },
                    onWarning = { warning -> Log.w(TAG, warning) }
                )
            }

            val missing = missingSanityEntries(staging)
            if (missing.isNotEmpty()) {
                throw IOException(
                    "Linux rootfs is incomplete after extraction; missing: ${missing.joinToString()}"
                )
            }

            // The marker is written last so a partial extraction is never trusted.
            File(staging, ROOTFS_MARKER).writeText(ROOTFS_VERSION)

            val backup = File(linuxDir, "rootfs.old")
            backup.deleteRecursively()
            if (rootfs.exists() && !rootfs.renameTo(backup)) {
                throw IOException("Unable to move the old Linux environment aside.")
            }
            if (!staging.renameTo(rootfs)) {
                if (backup.exists()) backup.renameTo(rootfs)
                throw IOException(
                    "Unable to activate the Linux environment. " +
                        "The extracted rootfs was kept at ${staging.absolutePath}."
                )
            }
            backup.deleteRecursively()
        } catch (error: Exception) {
            Log.e(TAG, "Linux environment installation failed", error)
            if (!File(staging, ROOTFS_MARKER).isFile) staging.deleteRecursively()
            throw error
        }
        onProgress?.invoke("Linux environment installed.")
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
