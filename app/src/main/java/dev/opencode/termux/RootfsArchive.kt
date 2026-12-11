package dev.opencode.termux

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream

/**
 * Safe rootfs extractor.
 *
 * Containment is checked lexically: entry names are normalized and rejected if
 * they escape the destination. Symlinks are never resolved against the host
 * filesystem, because Alpine contains legitimate absolute symlinks (for example
 * /etc/ssl1.1/certs -> /etc/ssl/certs) whose target only makes sense inside the
 * guest. Regular files are never written through a symlinked parent, and hard
 * links whose target appears later in the archive are deferred to a second pass.
 */
internal object RootfsArchive {

    fun extract(
        gzipStream: InputStream,
        destination: File,
        onProgress: (Int) -> Unit = {},
        onWarning: (String) -> Unit = {}
    ) {
        if (!destination.isDirectory && !destination.mkdirs() && !destination.isDirectory) {
            throw IOException("Unable to create rootfs directory: ${destination.absolutePath}")
        }
        val root = destination.absoluteFile
        val deferredHardLinks = mutableListOf<Pair<File, String>>()

        GZIPInputStream(BufferedInputStream(gzipStream, BUFFER_SIZE)).use { gzip ->
            TarArchiveInputStream(BufferedInputStream(gzip, BUFFER_SIZE), "UTF-8").use { tar ->
                var count = 0
                while (true) {
                    val entry = tar.nextEntry ?: break
                    extractEntry(tar, entry, root, deferredHardLinks, onWarning)
                    count++
                    if (count % 500 == 0) onProgress(count)
                }
                onProgress(count)
            }
        }

        deferredHardLinks.forEach { (out, targetName) ->
            val target = File(root, targetName)
            if (!target.isFile || Files.isSymbolicLink(target.toPath())) {
                throw IOException("Hard link target was not extracted: $targetName")
            }
            ensureRealParent(root, out, onWarning) || return@forEach
            try {
                Files.createLink(out.toPath(), target.toPath())
            } catch (_: Exception) {
                Files.copy(target.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    /**
     * Returns the destination file for a tar entry name, or null for the root
     * entry. Throws for traversal attempts ("../x", "/abs" is treated as
     * root-relative like tar tools do).
     */
    fun normalizeEntryName(name: String): String? {
        val relative = name.replace('\\', '/').trimStart('/')
        if (relative.isEmpty() || relative == ".") return null
        val normalized = Paths.get(relative).normalize().toString().replace('\\', '/')
        if (normalized.isEmpty() || normalized == ".") return null
        if (normalized == ".." || normalized.startsWith("../") || Paths.get(normalized).isAbsolute) {
            throw IOException("Unsafe rootfs entry: $name")
        }
        return normalized
    }

    fun safeEntryPath(root: File, name: String): File? = normalizeEntryName(name)?.let { File(root, it) }

    private fun extractEntry(
        tar: TarArchiveInputStream,
        entry: TarArchiveEntry,
        root: File,
        deferredHardLinks: MutableList<Pair<File, String>>,
        onWarning: (String) -> Unit
    ) {
        val out = safeEntryPath(root, entry.name) ?: return

        when {
            entry.isDirectory -> {
                if (!ensureRealParent(root, out, onWarning)) return
                val realDirectory = out.isDirectory && !Files.isSymbolicLink(out.toPath())
                if (!realDirectory) {
                    if (out.isDirectory) out.deleteRecursively()
                    else if (out.exists()) Files.deleteIfExists(out.toPath())
                    if (!out.mkdirs() && !out.isDirectory) {
                        throw IOException("Unable to create directory: ${out.absolutePath}")
                    }
                }
                applyMode(out, entry.mode, directory = true)
            }

            entry.isSymbolicLink -> {
                if (!ensureRealParent(root, out, onWarning)) return
                if (out.isDirectory && !Files.isSymbolicLink(out.toPath())) {
                    throw IOException("Refusing to replace a directory with a symlink: ${entry.name}")
                }
                Files.deleteIfExists(out.toPath())
                Files.createSymbolicLink(out.toPath(), Paths.get(entry.linkName))
            }

            entry.isLink -> {
                if (!ensureRealParent(root, out, onWarning)) return
                val targetName = normalizeEntryName(entry.linkName)
                    ?: throw IOException("Invalid hard link target: ${entry.linkName}")
                val target = File(root, targetName)
                Files.deleteIfExists(out.toPath())
                if (target.isFile && !Files.isSymbolicLink(target.toPath())) {
                    try {
                        Files.createLink(out.toPath(), target.toPath())
                    } catch (_: Exception) {
                        Files.copy(target.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } else {
                    deferredHardLinks += out to targetName
                }
            }

            entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO -> {
                onWarning("Skipping special file: ${entry.name}")
            }

            else -> {
                if (!ensureRealParent(root, out, onWarning)) return
                if (Files.isSymbolicLink(out.toPath())) {
                    // Never write through a symlink at the leaf.
                    Files.deleteIfExists(out.toPath())
                } else if (out.isDirectory) {
                    out.deleteRecursively()
                } else if (out.exists()) {
                    Files.deleteIfExists(out.toPath())
                }
                FileOutputStream(out).use { output ->
                    tar.copyTo(output, BUFFER_SIZE)
                    output.fd.sync()
                }
                out.setLastModified(entry.modTime.time)
                applyMode(out, entry.mode, directory = false)
            }
        }
    }

    /**
     * Creates every missing parent as a real directory. If an existing parent
     * component is a symlink, warns and returns false instead of writing
     * through it (which could escape the rootfs or corrupt the guest layout).
     */
    private fun ensureRealParent(root: File, file: File, onWarning: (String) -> Unit): Boolean {
        val parent = file.parentFile ?: return true
        val relative = root.toPath().relativize(parent.toPath())
        var current = root
        relative.forEach { component ->
            current = File(current, component.toString())
            if (Files.isSymbolicLink(current.toPath())) {
                onWarning("Skipping ${file.name}: parent ${current.absolutePath} is a symlink")
                return false
            }
            if (!current.isDirectory && !current.mkdirs() && !current.isDirectory) {
                throw IOException("Unable to create directory: ${current.absolutePath}")
            }
        }
        return true
    }

    private fun applyMode(file: File, mode: Int, directory: Boolean) {
        file.setReadable(true, true)
        file.setWritable(true, true)
        if (directory || mode and 0b001_001_001 != 0) {
            file.setExecutable(true, true)
        } else {
            file.setExecutable(false, true)
        }
    }

    private const val BUFFER_SIZE = 1 shl 20
}
