package dev.opencode.termux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PythonBootstrapTest {

    private val script = PythonBootstrap.SCRIPT

    @Test
    fun coversTermuxPackageManagerPath() {
        assertTrue(script.contains("pkg update"))
        assertTrue(script.contains("pkg install python python-pip clang cmake ninja git -y"))
    }

    @Test
    fun coversDebianAptPath() {
        assertTrue(script.contains("apt update"))
        assertTrue(
            script.contains(
                "apt install -y python3 python3-pip python3-venv build-essential git clang cmake"
            )
        )
    }

    @Test
    fun coversBundledAlpineRootfs() {
        assertTrue(script.contains("apk update"))
        assertTrue(script.contains("apk add python3 py3-pip"))
    }

    @Test
    fun installsTheCuratedBaseline() {
        PythonBootstrap.PACKAGES.forEach { pkg ->
            assertTrue("missing package $pkg", script.contains(pkg))
        }
    }

    @Test
    fun alwaysUsesPython3ModuleInvocation() {
        assertTrue(script.contains("python3 -m pip install"))
        assertFalse(script.lines().any { it.trimStart().startsWith("pip install") })
        assertFalse(script.lines().any { it.trimStart().startsWith("pip3 install") })
    }

    @Test
    fun verifiesInterpreterAndImports() {
        assertTrue(script.contains("python3 -c \"print('ok')\""))
        assertTrue(script.contains("import Crypto"))
        assertTrue(script.contains("import requests"))
    }
}
