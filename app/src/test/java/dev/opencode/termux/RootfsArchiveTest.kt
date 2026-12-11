package dev.opencode.termux

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPOutputStream

class RootfsArchiveTest {

    @Test
    fun extractsBundledRootfsWithExecutablesAndSymlinks() {
        val stream = javaClass.classLoader?.getResourceAsStream("linux-rootfs.tar.gz.bin")
            ?: error("linux-rootfs.tar.gz.bin is missing from the test resources")
        val destination = Files.createTempDirectory("opencode-rootfs-test").toFile()
        try {
            RootfsArchive.extract(stream, destination)

            assertTrue(File(destination, "bin/busybox").isFile)
            assertTrue(File(destination, "usr/bin/python3.14").canExecute())
            assertTrue(File(destination, "usr/bin/nano").isFile)
            assertTrue(File(destination, "home/opencode/.bashrc").isFile)
            assertEquals(
                Paths.get("/bin/busybox"),
                Files.readSymbolicLink(File(destination, "bin/sh").toPath())
            )
        } finally {
            stream.close()
            destination.deleteRecursively()
        }
    }

    @Test
    fun handlesAbsoluteSymlinksRelativeSymlinksAndLateHardLinks() {
        val archive = archive { tar ->
            tar.dir("bin/")
            tar.file("bin/busybox", "elf", 0b111_101_101)
            tar.symlink("bin/sh", "/bin/busybox")
            tar.dir("etc/ssl/certs/")
            tar.file("etc/ssl/certs/ca.crt", "ca", 0b110_100_100)
            tar.symlink("etc/ssl1.1/certs", "/etc/ssl/certs")
            tar.hardlink("usr/bin/tool", "usr/bin/target")
            tar.file("usr/bin/target", "payload", 0b111_101_101)
            tar.file("long/" + "a".repeat(160), "long-name", 0b110_100_100)
        }
        val destination = Files.createTempDirectory("rootfs-fixture").toFile()
        val warnings = mutableListOf<String>()
        try {
            RootfsArchive.extract(ByteArrayInputStream(archive), destination) { warnings += it }

            assertEquals(
                Paths.get("/bin/busybox"),
                Files.readSymbolicLink(File(destination, "bin/sh").toPath())
            )
            assertEquals(
                Paths.get("/etc/ssl/certs"),
                Files.readSymbolicLink(File(destination, "etc/ssl1.1/certs").toPath())
            )
            assertEquals("payload", File(destination, "usr/bin/tool").readText())
            assertTrue(File(destination, "long/" + "a".repeat(160)).isFile)
            assertTrue(warnings.isEmpty())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun skipsFilesWhoseParentIsASymlinkInsteadOfWritingThroughIt() {
        val outside = Files.createTempDirectory("outside").toFile()
        val archive = archive { tar ->
            tar.dir("etc/")
            tar.symlink("etc/alias", outside.absolutePath)
            tar.file("etc/alias/escaped.txt", "nope")
        }
        val destination = Files.createTempDirectory("rootfs-symlink-parent").toFile()
        val warnings = mutableListOf<String>()
        try {
            RootfsArchive.extract(ByteArrayInputStream(archive), destination) { warnings += it }

            assertFalse(File(outside, "escaped.txt").exists())
            assertFalse(File(destination, "etc/alias/escaped.txt").exists())
            assertTrue(warnings.any { it.contains("symlink") })
        } finally {
            destination.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversal() {
        val archive = archive { tar -> tar.file("../evil.txt", "evil") }
        val destination = Files.createTempDirectory("rootfs-traversal").toFile()
        try {
            assertThrows(IOException::class.java) {
                RootfsArchive.extract(ByteArrayInputStream(archive), destination)
            }
            assertFalse(File(destination.parentFile, "evil.txt").exists())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun normalizesNamesLexically() {
        assertEquals("a/b", RootfsArchive.normalizeEntryName("./a/./b"))
        assertEquals("a/b", RootfsArchive.normalizeEntryName("/a/b"))
        assertThrows(IOException::class.java) {
            RootfsArchive.normalizeEntryName("a/../../evil")
        }
    }

    private fun archive(build: (TarArchiveOutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { gzip ->
            TarArchiveOutputStream(gzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                build(tar)
            }
        }
        return bytes.toByteArray()
    }

    private fun TarArchiveOutputStream.dir(name: String, mode: Int = 0b111_101_101) {
        val entry = TarArchiveEntry(if (name.endsWith("/")) name else "$name/")
        entry.mode = mode
        putArchiveEntry(entry)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.file(name: String, content: String, mode: Int = 0b110_100_100) {
        val data = content.toByteArray()
        val entry = TarArchiveEntry(name)
        entry.size = data.size.toLong()
        entry.mode = mode
        putArchiveEntry(entry)
        write(data)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.symlink(name: String, target: String) {
        val entry = TarArchiveEntry(name, TarConstants.LF_SYMLINK)
        entry.linkName = target
        putArchiveEntry(entry)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.hardlink(name: String, target: String) {
        val entry = TarArchiveEntry(name, TarConstants.LF_LINK)
        entry.linkName = target
        putArchiveEntry(entry)
        closeArchiveEntry()
    }
}
