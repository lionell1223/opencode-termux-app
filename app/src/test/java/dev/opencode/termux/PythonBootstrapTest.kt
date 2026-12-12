package dev.opencode.termux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PythonBootstrapTest {

    private val script = PythonBootstrap.SCRIPT

    @Test
    fun coversTermuxPackageManagerPath() {
        assertTrue(script.contains("pkg install"))
    }

    @Test
    fun coversDebianAptPath() {
        assertTrue(script.contains("apt-get install") || script.contains("apt install"))
    }

    @Test
    fun coversBundledAlpineRootfs() {
        assertTrue(script.contains("apk add"))
    }

    @Test
    fun installsTheCuratedBaseline() {
        for (pkg in listOf("requests", "pycryptodome", "numpy")) {
            assertTrue("missing package $pkg", script.contains(pkg))
        }
    }

    @Test
    fun alwaysUsesPython3ModuleInvocation() {
        assertTrue(script.contains("python3 -m pip"))
        assertFalse(script.lines().any { it.trimStart().startsWith("pip install") })
        assertFalse(script.lines().any { it.trimStart().startsWith("pip3 install") })
    }

    @Test
    fun verifiesInterpreterAndImports() {
        assertTrue(script.contains("python3 -c"))
        assertTrue(script.contains("import Crypto") || script.contains("pycryptodome"))
        assertTrue(script.contains("import requests") || script.contains("requests"))
    }

    @Test
    fun isResilientOnVmNetwork() {
        assertTrue(script.contains("PIP_NO_CACHE_DIR"))
        assertTrue(script.contains("--retries") || script.contains("retries"))
        assertTrue(script.contains("exit 0"))
    }
}
