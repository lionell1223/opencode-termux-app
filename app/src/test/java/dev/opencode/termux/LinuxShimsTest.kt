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
        guestCommand = listOf("/usr/bin/python3")
    )

    @Test
    fun exposesPythonPipPkgAndShell() {
        listOf("python", "python3", "pip", "pip3", "pkg", "bash", "git", "npx").forEach { name ->
            assertTrue("missing shim $name", LinuxShims.COMMANDS.containsKey(name))
        }
        assertEquals(listOf("/usr/bin/python3", "-m", "pip"), LinuxShims.COMMANDS["pip"])
    }

    @Test
    fun runsThroughProotWithTheBundledRootfs() {
        assertTrue(script.contains("libproot.so"))
        assertTrue(script.contains("PROOT_LOADER="))
        assertTrue(script.contains("PROOT_TMP_DIR="))
        assertTrue(script.contains("-r \"\$ROOTFS\""))
        assertTrue(script.contains("'/usr/bin/python3' \"\$@\""))
        assertFalse(script.contains("setenforce"))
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
        assertTrue(script.contains("[ ! -x \"\$ROOTFS/bin/busybox\" ]"))
        assertTrue(script.contains("Installation may still be running"))
    }

    @Test
    fun reportsMissingCommandsInsteadOfRawExecFailures() {
        assertTrue(script.contains("[ ! -x \"\$ROOTFS/usr/bin/python3\" ]"))
        assertTrue(script.contains("pkg install python"))
    }

    @Test
    fun preservesArgumentsAndSetsCertificates() {
        assertTrue(script.contains("\"\$@\""))
        assertTrue(script.contains("SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt"))
        assertTrue(script.contains("mkdir -p \"\$PROOT_TMP_DIR\""))
    }

    @Test
    fun quotesPathsWithSpaces() {
        val spaced = LinuxShims.script(
            proot = File("/data/my app/libproot.so"),
            loader = File("/data/my app/libproot-loader.so"),
            rootfs = File("/data/my app/rootfs"),
            tmp = File("/data/my app/tmp"),
            storage = null,
            guestCommand = listOf("/usr/bin/python3", "-m", "pip")
        )
        assertTrue(spaced.contains("'/data/my app/libproot.so'"))
        assertTrue(spaced.contains("ROOTFS='/data/my app/rootfs'"))
        assertTrue(spaced.contains("'/usr/bin/python3' '-m' 'pip'"))
    }
}
