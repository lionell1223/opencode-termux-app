package dev.opencode.termux

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable user-data backup. The Linux rootfs and native binaries are intentionally
 * excluded: they are large, reproducible app/runtime files, not user documents.
 */
object BackupArchive {
    data class Result(val files: Int, val bytes: Long, val message: String)

    private val roots = listOf("home", "projects", "conversations")
    private const val MAX_ENTRIES = 20000
    private const val MAX_UNPACKED_BYTES = 1024L * 1024L * 1024L

    fun export(context: Context, output: OutputStream): Result {
        var count = 0
        var bytes = 0L
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            val base = context.filesDir
            zip.putNextEntry(ZipEntry("BACKUP_INFO.txt"))
            zip.write(
                ("OpenCode Termux user-data backup v1\n" +
                    "Contains: home/, projects/, conversations/\n" +
                    "Restore by importing this archive in the app.\n" +
                    "Linux rootfs and bundled runtime binaries are reinstalled by the app.\n").toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
            for (name in roots) {
                val source = File(base, name)
                if (!source.exists()) continue
                val files = source.walkTopDown()
                    .onEnter { directory -> !(name == "home" && directory.isDirectory && directory.name == ".cache") }
                    .filter { it.isFile && runCatching { it.canonicalPath.startsWith(base.canonicalPath + File.separator) }.getOrDefault(false) }
                    .toList()
                for (file in files) {
                    val relative = file.relativeTo(base).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(relative))
                    file.inputStream().buffered().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            zip.write(buffer, 0, read)
                            bytes += read
                        }
                    }
                    zip.closeEntry()
                    count++
                }
            }
        }
        return Result(count, bytes, "Backup exported: " + count + " files (" + bytes + " bytes).")
    }

    fun import(context: Context, input: InputStream): Result {
        var count = 0
        var bytes = 0L
        val base = context.filesDir.canonicalFile
        ZipInputStream(BufferedInputStream(input)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                count++
                require(count <= MAX_ENTRIES) { "Backup has too many entries." }
                val name = entry.name.replace('\\', '/')
                val parts = name.trimEnd('/').split('/')
                require(!name.startsWith("/") && parts.none { it == ".." || it.isBlank() }) {
                    "Unsafe backup path: " + name
                }
                val root = parts.firstOrNull()
                if (root == null || !roots.contains(root)) {
                    zip.closeEntry()
                    continue
                }
                val destination = File(base, name).canonicalFile
                require(destination.path.startsWith(base.path + File.separator)) {
                    "Backup path escapes app storage: " + name
                }
                if (entry.isDirectory) {
                    require(destination.mkdirs() || destination.isDirectory) {
                        "Cannot create restore folder: " + name
                    }
                } else {
                    val parent = destination.parentFile
                    require(parent != null && (parent.mkdirs() || parent.isDirectory)) {
                        "Cannot create restore folder for: " + name
                    }
                    val temporary = File(parent, destination.name + ".restore-tmp")
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            bytes += read
                            require(bytes <= MAX_UNPACKED_BYTES) {
                                "Backup expands beyond the 1 GiB safety limit."
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                    if (destination.exists() && !destination.delete()) {
                        temporary.delete()
                        throw IllegalStateException("Cannot replace existing file: " + name)
                    }
                    if (!temporary.renameTo(destination)) {
                        temporary.delete()
                        throw IllegalStateException("Cannot finish restoring file: " + name)
                    }
                }
                zip.closeEntry()
            }
        }
        return Result(count, bytes, "Backup restored: " + count + " archive entries (" + bytes + " bytes).")
    }
}
