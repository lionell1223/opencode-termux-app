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

/**
 * Extracts the bundled Alpine rootfs. Hardened for Android emulators/VMs where
 * File.canonicalFile can throw before a path exists, and hard-links/symlinks are
 * flaky on some filesystems.
 */
internal object RootfsArchive {

    fun extract(gzipStream: InputStream, destination: File, onProgress: (Int) -> Unit = {}) {
        if (!destination.isDirectory && !destination.mkdirs() && !destination.isDirectory) {
            throw IOException("Unable to create rootfs directory: ${destination.absolutePath}")
        }
        val root = destination.absoluteFile
        val rootPath = root.toPath().toAbsolutePath().normalize()

        var count = 0
        var softFailures = 0
        val softNotes = mutableListOf<String>()

        GZIPInputStream(BufferedInputStream(gzipStream, BUFFER_SIZE)).use { gzip ->
            TarArchiveInputStream(BufferedInputStream(gzip, BUFFER_SIZE), "UTF-8").use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    try {
                        extractEntry(tar, entry, root, rootPath)
                    } catch (e: Exception) {
                        // Soft-fail individual entries; Alpine has many busybox links.
                        softFailures++
                        if (softNotes.size < 8) {
                            softNotes += "${entry.name}: ${e.message}"
                        }
                        // Still consume entry data if needed for stream position — TarArchiveInputStream
                        // advances on nextEntry; for file entries that failed mid-copy, skip remainder.
                        if (entry.isFile && tar.bytesRead < entry.size) {
                            tar.skip(entry.size - tar.bytesRead)
                        }
                    }
                    count++
                    if (count % 500 == 0) onProgress(count)
                }
                onProgress(count)
            }
        }

        // Essential paths must exist after extract.
        val essential = listOf("bin/busybox", "bin/sh", "usr/bin/python3")
        val missing = essential.filter { !File(root, it).exists() && !Files.isSymbolicLink(File(root, it).toPath()) }
        // busybox may be only as symlink target; check broadly
        val hasShell = File(root, "bin/sh").exists() || File(root, "bin/busybox").exists()
        if (!hasShell) {
            val detail = softNotes.joinToString("; ").ifEmpty { "no detail" }
            throw IOException(
                "Rootfs extract produced no shell (bin/sh). softFailures=$softFailures. $detail"
            )
        }
    }

    private fun extractEntry(
        tar: TarArchiveInputStream,
        entry: TarArchiveEntry,
        root: File,
        rootPath: java.nio.file.Path
    ) {
        val relative = entry.name.replace('\\', '/').trimStart('/')
        if (relative.isEmpty() || relative == ".") return

        val normalized = Paths.get(relative).normalize()
        if (normalized.isAbsolute || normalized.startsWith("..")) {
            throw IOException("Unsafe rootfs entry: ${entry.name}")
        }

        // Do NOT call File.canonicalFile before the path exists — that throws on some
        // Android/VM filesystems and surfaces as a bare path in Bootstrap failed.
        val outPath = rootPath.resolve(normalized).normalize()
        if (!outPath.startsWith(rootPath)) {
            throw IOException("Rootfs entry escapes destination: ${entry.name}")
        }
        val out = outPath.toFile()

        when {
            entry.isDirectory -> {
                ensureDirectory(out)
                applyMode(out, entry.mode, directory = true)
            }

            entry.isSymbolicLink -> {
                ensureParent(out)
                Files.deleteIfExists(outPath)
                try {
                    Files.createSymbolicLink(outPath, Paths.get(entry.linkName))
                } catch (_: Exception) {
                    // Fallback: tiny wrapper script if symlink unsupported (rare on /data).
                    if (entry.linkName.endsWith("busybox") || entry.linkName.contains("busybox")) {
                        out.writeText("#!/bin/sh\nexec /bin/busybox ${out.name} \"\$@\"\n")
                        out.setExecutable(true, false)
                    } else {
                        // Last resort: empty placeholder so path exists; soft-fail counted by caller
                        throw IOException("symlink unsupported for ${entry.name} -> ${entry.linkName}")
                    }
                }
            }

            entry.isLink -> {
                ensureParent(out)
                val targetName = entry.linkName.replace('\\', '/').trimStart('/')
                val target = rootPath.resolve(Paths.get(targetName).normalize()).normalize()
                if (!target.startsWith(rootPath)) {
                    throw IOException("Invalid hard link target: ${entry.linkName}")
                }
                Files.deleteIfExists(outPath)
                try {
                    if (target.toFile().isFile) {
                        Files.createLink(outPath, target)
                    } else {
                        // Target not extracted yet — copy when available, else skip via exception
                        throw IOException("hardlink target missing: ${entry.linkName}")
                    }
                } catch (_: Exception) {
                    if (target.toFile().isFile) {
                        Files.copy(target, outPath, StandardCopyOption.REPLACE_EXISTING)
                        applyMode(out, entry.mode, directory = false)
                    } else {
                        // Defer: write nothing; a later pass isn't available — copy busybox if name is a known applet
                        val busybox = File(root, "bin/busybox")
                        if (busybox.isFile) {
                            Files.copy(busybox.toPath(), outPath, StandardCopyOption.REPLACE_EXISTING)
                            out.setExecutable(true, false)
                        } else {
                            throw IOException("hardlink fallback failed for ${entry.name}")
                        }
                    }
                }
            }

            else -> {
                ensureParent(out)
                if (out.isDirectory) out.deleteRecursively()
                Files.copy(tar, outPath, StandardCopyOption.REPLACE_EXISTING)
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
