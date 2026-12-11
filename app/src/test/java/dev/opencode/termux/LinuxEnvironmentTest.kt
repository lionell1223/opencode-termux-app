package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LinuxEnvironmentTest {

    private fun tempRootfs(): File = Files.createTempDirectory("linux-env-test").toFile()

    private fun installSanity(rootfs: File) {
        LinuxEnvironment.SANITY_ENTRIES.forEach { path ->
            File(rootfs, path).apply {
                parentFile?.mkdirs()
                writeText("x")
            }
        }
    }

    @Test
    fun markerAloneIsNotTrusted() {
        val rootfs = tempRootfs()
        try {
            File(rootfs, LinuxEnvironment.ROOTFS_MARKER).writeText(LinuxEnvironment.ROOTFS_VERSION)
            assertFalse(LinuxEnvironment.isInstalled(rootfs))

            installSanity(rootfs)
            assertTrue(LinuxEnvironment.isInstalled(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun staleVersionIsNotInstalled() {
        val rootfs = tempRootfs()
        try {
            installSanity(rootfs)
            File(rootfs, LinuxEnvironment.ROOTFS_MARKER).writeText("0")
            assertFalse(LinuxEnvironment.isInstalled(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun reportsMissingSanityEntries() {
        val rootfs = tempRootfs()
        try {
            assertEquals(LinuxEnvironment.SANITY_ENTRIES, LinuxEnvironment.missingSanityEntries(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun requiresSpaceForTheExtractedRootfs() {
        assertFalse(LinuxEnvironment.hasEnoughSpace(10))
        assertTrue(LinuxEnvironment.hasEnoughSpace(LinuxEnvironment.ROOTFS_REQUIRED_BYTES))
    }

    @Test
    fun buildsResolvConfWithFallback() {
        val fallback = "nameserver 1.1.1.1\nnameserver 8.8.8.8\n"
        assertEquals(fallback, LinuxEnvironment.resolvConf(listOf(null, "bogus", "")))
        assertEquals("nameserver 9.9.9.9\n", LinuxEnvironment.resolvConf(listOf("9.9.9.9", "9.9.9.9")))
        assertEquals(
            "nameserver 8.8.4.4\nnameserver 2001:4860:4860::8888\n",
            LinuxEnvironment.resolvConf(listOf("8.8.4.4", "2001:4860:4860::8888"))
        )
    }

    @Test
    fun normalizesDnsAddresses() {
        assertEquals("1.2.3.4", LinuxEnvironment.normalizeDns(" 1.2.3.4 "))
        assertEquals("fe80::1", LinuxEnvironment.normalizeDns("fe80::1%wlan0"))
        assertEquals(null, LinuxEnvironment.normalizeDns("999.1.1.1"))
        assertEquals(null, LinuxEnvironment.normalizeDns("not-an-ip"))
        assertEquals(null, LinuxEnvironment.normalizeDns(null))
    }

    @Test
    fun writesResolvConfOnlyWhenMissingOrEmpty() {
        val rootfs = tempRootfs()
        try {
            File(rootfs, "etc").mkdirs()
            LinuxEnvironment.ensureDns(rootfs, listOf("10.0.0.1"))
            val resolv = File(rootfs, "etc/resolv.conf")
            assertEquals("nameserver 10.0.0.1\n", resolv.readText())

            LinuxEnvironment.ensureDns(rootfs, listOf("10.0.0.2"))
            assertEquals("nameserver 10.0.0.1\n", resolv.readText())

            resolv.writeText("")
            LinuxEnvironment.ensureDns(rootfs, listOf("10.0.0.3"))
            assertEquals("nameserver 10.0.0.3\n", resolv.readText())
        } finally {
            rootfs.deleteRecursively()
        }
    }
}
