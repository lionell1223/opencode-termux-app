package dev.opencode.termux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChrootBackendTest {

    private val rootfs = "/data/user/0/dev.opencode.termux/files/linux/rootfs"
    private val script = ChrootBackend.launchScript(rootfs, "/storage/emulated/0", LinuxEnvironment.MODE_LINUX)

    @Test
    fun bindMountsKernelAndDeviceTrees() {
        assertTrue(script.contains("mount --bind /proc"))
        assertTrue(script.contains("mount --bind /sys"))
        assertTrue(script.contains("mount --bind /dev"))
        assertTrue(script.contains("mount --bind /dev/pts"))
    }

    @Test
    fun sharesStorageWhenGranted() {
        assertTrue(script.contains("mount --bind \"\$STORAGE\" \"\$ROOTFS/sdcard\""))
        val withoutStorage = ChrootBackend.launchScript(rootfs, null, LinuxEnvironment.MODE_LINUX)
        assertFalse(withoutStorage.contains("STORAGE="))
    }

    @Test
    fun attemptsHidepidZeroButNeverDisablesSelinux() {
        assertTrue(script.contains("hidepid=0"))
        assertFalse(script.contains("setenforce"))
        assertTrue(script.contains("SELinux was not changed"))
    }

    @Test
    fun cleansUpMountsOnExit() {
        assertTrue(script.contains("trap cleanup EXIT"))
        assertTrue(script.contains("umount \"\$ROOTFS/proc\""))
    }

    @Test
    fun entersTheChrootWithTheRequestedMode() {
        assertTrue(script.contains("chroot \"\$ROOTFS\" /bin/bash -l"))
        val python = ChrootBackend.launchScript(rootfs, null, LinuxEnvironment.MODE_PYTHON)
        assertTrue(python.contains("chroot \"\$ROOTFS\" /usr/bin/python3"))
        val bootstrap = ChrootBackend.launchScript(rootfs, null, LinuxEnvironment.MODE_BOOTSTRAP)
        assertTrue(bootstrap.contains(PythonBootstrap.GUEST_PATH))
    }

    @Test
    fun quotesPathsForTheRootShell() {
        val spaced = ChrootBackend.launchScript("/data/my rootfs", null, LinuxEnvironment.MODE_LINUX)
        assertTrue(spaced.contains("ROOTFS='/data/my rootfs'"))
    }
}
