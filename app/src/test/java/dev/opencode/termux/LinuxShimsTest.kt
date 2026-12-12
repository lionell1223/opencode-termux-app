package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LinuxShimsTest {

    private val script = LinuxShims.script(
        proot = File("/data/app/lib/libproot.so"),
        loader = File("/data/app/lib/libproot-loader.so"),
        rootfs = File("/data/user/0/dev.opencode.termux/files/linux/rootfs"),
        tmp = File("/data/user/0/dev.opencode.termux/cache/linux-tmp"),
        storage = File("/storage/emulated/0"),
        guestCommand = "/usr/bin/python3",
        projectsDir = File("/data/user/0/dev.opencode.termux/files/projects"),
        homeDir = File("/data/user/0/dev.opencode.termux/files/home"),
        cacheDir = File("/data/user/0/dev.opencode.termux/cache")
    )

    @Test
    fun exposesCoreCommandsOnly() {
        listOf("python", "python3", "pip", "pip3", "pkg", "bash", "git", "node", "npm", "npx", "rea-agents").forEach { name ->
            assertTrue("missing shim $name", LinuxShims.COMMANDS.containsKey(name))
        }
        assertTrue(LinuxShims.COMMANDS.getValue("pip").contains("-m pip"))
        // Dead commands removed (BUG 3)
        listOf("vim", "ssh", "sqlite3", "openssl", "zip").forEach { name ->
            assertFalse("dead shim $name should not be in COMMANDS", LinuxShims.COMMANDS.containsKey(name))
        }
    }

    @Test
    fun runsThroughProotWithProjectsBindAndDynamicWd() {
        assertTrue(script.contains("libproot.so"))
        assertTrue(script.contains("PROOT_LOADER="))
        assertTrue(script.contains("PROOT_TMP_DIR="))
        assertTrue(script.contains("-r \"\$ROOTFS\""))
        assertTrue(script.contains("/usr/bin/python3 \"\$@\""))
        assertTrue(script.contains("is not in the Linux rootfs"))
        assertTrue(script.contains("SSL_CERT_FILE="))
        assertFalse(script.contains("setenforce"))
        // BUG 5: resolv.conf repair moved out of per-command script
        assertFalse(script.contains("nameserver 1.1.1.1"))
        assertFalse(script.contains("-L \"\$ROOTFS/etc/resolv.conf\""))
        assertEquals("/usr/bin/python3", LinuxShims.guestExecutable("/usr/bin/python3 -m pip"))
    }

    @Test
    fun scriptContainsProjectsBind() {
        assertTrue(script.contains("-b '/data/user/0/dev.opencode.termux/files/projects':'/data/user/0/dev.opencode.termux/files/projects'"))
        assertTrue(script.contains("-b '/data/user/0/dev.opencode.termux/files/home':'/data/user/0/dev.opencode.termux/files/home'"))
        assertTrue(script.contains("-b '/data/user/0/dev.opencode.termux/cache':'/data/user/0/dev.opencode.termux/cache'"))
    }

    @Test
    fun scriptContainsDynamicWdCase() {
        assertTrue(script.contains("WD=/home/opencode"))
        assertTrue(script.contains("case \"\$PWD\" in"))
        assertTrue(script.contains("esac"))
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

    @Test
    fun nativeDispatcherTableMatchesKotlin() {
        // guestcmd.c mirrors LinuxShims.COMMANDS; drift silently disables shims.
        val source = File("src/main/jni/guestcmd.c")
        if (!source.isFile) return
        val native = Regex("""\{"([a-z0-9-]+)",\s*"([^"]+)"\}""")
            .findAll(source.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(LinuxShims.COMMANDS, native)
    }

    @Test
    fun commandsAreConsistentWithRootfsBinaries() {
        val rootfs = File("/data/user/0/dev.opencode.termux/files/linux/rootfs")
        if (!rootfs.isDirectory) return // device-only test; rootfs not installed in CI
        LinuxShims.COMMANDS.forEach { (name, guestCommand) ->
            val exe = LinuxShims.guestExecutable(guestCommand)
            val guestPath = File(rootfs, exe.removePrefix("/"))
            assertTrue("command '$name' -> '$exe' not found in rootfs at ${guestPath.absolutePath}",
                guestPath.isFile || Files.isSymbolicLink(guestPath.toPath()))
        }
    }
}
