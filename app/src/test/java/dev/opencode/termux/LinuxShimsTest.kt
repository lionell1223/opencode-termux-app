package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LinuxShimsTest {

    private val script = LinuxShims.script(
        proot = File("/data/app/lib/libproot.so"),
        loader = File("/data/app/lib/libproot-loader.so"),
        rootfs = File("/data/user/0/dev.opencode.termux/files/linux/rootfs"),
        tmp = File("/data/user/0/dev.opencode.termux/cache/linux-tmp"),
        storage = File("/storage/emulated/0"),
        guestCommand = "/usr/bin/python3"
    )

    @Test
    fun exposesPythonPipPkgAndShell() {
        listOf("python", "python3", "pip", "pip3", "pkg", "bash", "git").forEach { name ->
            assertTrue("missing shim $name", LinuxShims.COMMANDS.containsKey(name))
        }
        assertTrue(LinuxShims.COMMANDS.getValue("pip").contains("-m pip"))
    }

    @Test
    fun runsThroughProotWithTheBundledRootfs() {
        assertTrue(script.contains("libproot.so"))
        assertTrue(script.contains("PROOT_LOADER="))
        assertTrue(script.contains("PROOT_TMP_DIR="))
        assertTrue(script.contains("-r \"\$ROOTFS\""))
        assertTrue(script.contains("/usr/bin/python3 \"\$@\""))
        assertTrue(script.contains("is not in the Linux rootfs"))
        assertTrue(script.contains("nameserver 1.1.1.1"))
        assertTrue(script.contains("-L \"\$ROOTFS/etc/resolv.conf\""))
        assertTrue(script.contains("SSL_CERT_FILE="))
        assertFalse(script.contains("setenforce"))
        assertEquals("/usr/bin/python3", LinuxShims.guestExecutable("/usr/bin/python3 -m pip"))
    }

    @Test
    fun sharesStorageAtTermuxAndAndroidPaths() {
        assertTrue(script.contains("/sdcard"))
        assertTrue(script.contains("/mnt/sdcard"))
        assertTrue(script.contains("/storage/emulated/0"))
    }

    @Test
    fun refusesToRunBeforeTheRootfsIsInstalled() {
        assertTrue(script.contains(".opencode-rootfs-version"))
        assertTrue(script.contains("Open the Linux shell"))
    }

    @Test
    fun quotesPathsWithSpaces() {
        val spaced = LinuxShims.script(
            proot = File("/data/my app/libproot.so"),
            loader = File("/data/my app/libproot-loader.so"),
            rootfs = File("/data/my app/rootfs"),
            tmp = File("/data/my app/tmp"),
            storage = null,
            guestCommand = "/usr/bin/python3"
        )
        assertTrue(spaced.contains("'/data/my app/libproot.so'"))
        assertTrue(spaced.contains("ROOTFS='/data/my app/rootfs'"))
    }
}
