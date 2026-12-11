package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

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
}
