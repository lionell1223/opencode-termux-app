package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessVisibilityTest {

    @Test
    fun usesRishWhenShizukuShellIsAvailable() {
        assertEquals("rish -c 'ps -A'", ProcessVisibility.psAllCommand(rishAvailable = true))
    }

    @Test
    fun fallsBackToPlainPsWithoutRish() {
        assertEquals("ps -A", ProcessVisibility.psAllCommand(rishAvailable = false))
    }

    @Test
    fun documentsAdbShizukuAndTheHidepidLimitation() {
        val text = ProcessVisibility.adbInstructions()
        assertTrue(text.contains("adb shell ps -A"))
        assertTrue(text.contains("rish -c 'ps -A'"))
        assertTrue(text.contains("hidepid=2"))
        assertTrue(text.contains("not root"))
        assertTrue(text.contains("PRoot cannot bypass"))
    }
}
