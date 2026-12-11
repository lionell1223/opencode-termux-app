package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PkgShimTest {

    @Test
    fun mapsTermuxNamesToAlpinePackages() {
        assertEquals("python3", PkgShim.PACKAGE_MAP["python"])
        assertEquals("py3-pip", PkgShim.PACKAGE_MAP["python-pip"])
        assertEquals("build-base", PkgShim.PACKAGE_MAP["build-essential"])
    }

    @Test
    fun delegatesToApk() {
        assertTrue(PkgShim.SCRIPT.contains("apk add"))
        assertTrue(PkgShim.SCRIPT.contains("apk update"))
        assertFalse(PkgShim.SCRIPT.contains("apt install"))
    }

    @Test
    fun supportsInstallUpdateAndSearch() {
        assertTrue(PkgShim.SCRIPT.contains("update) apk update"))
        assertTrue(PkgShim.SCRIPT.contains("install|add|reinstall)"))
        assertTrue(PkgShim.SCRIPT.contains("pkg install: no packages given"))
        assertTrue(PkgShim.SCRIPT.contains("search) apk search"))
        assertEquals("nodejs", PkgShim.PACKAGE_MAP["node"])
        assertEquals("build-base", PkgShim.PACKAGE_MAP["gcc"])
    }

    @Test
    fun livesOnTheGuestPath() {
        assertEquals("/home/opencode/.local/bin/pkg", PkgShim.GUEST_PATH)
    }
}
