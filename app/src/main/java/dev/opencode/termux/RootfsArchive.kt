package dev.opencode.termux

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream

internal object RootfsArchive {

    fun extract(gzipStream: InputStream, destination: File, onProgress: (Int) -> Unit = {}) {
        if (!destination.isDirectory && !destination.mkdirs() && !destination.isDirectory) {
            throw IOException("Unable to create rootfs directory: ${destination.absolutePath}")
        }
        val root = destination.canonicalFile

        GZIPInputStream(BufferedInputStream(gzipStream, BUFFER_SIZE)).use { gzip ->
            TarArchiveInputStream(BufferedInputStream(gzip, BUFFER_SIZE), "UTF-8").use { tar ->
                var count = 0
                while (true) {
                    val entry = tar.nextEntry ?: break
                    extractEntry(tar, entry, root)
                    count++
                    if (count % 500 == 0) onProgress(count)
                }
                onProgress(count)
            }
        }
    }

    private fun extractEntry(tar: TarArchiveInputStream, entry: TarArchiveEntry, root: File) {
        val relative = entry.name.replace('\\', '/').trimStart('/')
        if (relative.isEmpty() || relative == ".") return

        val normalized = Paths.get(relative).normalize()
        if (normalized.isAbsolute || normalized.startsWith("..")) {
            throw IOException("Unsafe rootfs entry: ${entry.name}")
        }

        val out = File(root, normalized.toString())
        if (!out.canonicalFile.toPath().startsWith(root.toPath())) {
            throw IOException("Rootfs entry escapes destination: ${entry.name}")
        }

        when {
            entry.isDirectory -> {
                ensureDirectory(out)
                applyMode(out, entry.mode, directory = true)
            }

            entry.isSymbolicLink -> {
                ensureParent(out)
                Files.deleteIfExists(out.toPath())
                Files.createSymbolicLink(out.toPath(), Paths.get(entry.linkName))
            }

            entry.isLink -> {
                ensureParent(out)
                val targetName = entry.linkName.replace('\\', '/').trimStart('/')
                val target = File(root, targetName).canonicalFile
                if (!target.toPath().startsWith(root.toPath()) || !target.isFile) {
                    throw IOException("Invalid hard link target: ${entry.linkName}")
                }
                Files.deleteIfExists(out.toPath())
                try {
                    Files.createLink(out.toPath(), target.toPath())
                } catch (_: Exception) {
                    Files.copy(target.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }

            else -> {
                ensureParent(out)
                if (out.isDirectory) out.deleteRecursively()
                Files.copy(tar, out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                out.setLastModified(entry.modTime.time)
                applyMode(out, entry.mode, directory = false)
            }
        }
    }

    private fun ensureParent(file: File) {
        val parent = file.parentFile ?: return
        ensureDirectory(parent)
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Unable to create directory: ${dir.absolutePath}")
        }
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
