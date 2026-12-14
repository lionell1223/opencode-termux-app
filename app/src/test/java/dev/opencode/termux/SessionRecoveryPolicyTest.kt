package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionRecoveryPolicyTest {
    @Test
    fun onlySafeSessionTypesArePersisted() {
        assertEquals(
            "opencode,linux,python,shell",
            SessionRecoveryPolicy.encode(listOf("opencode", "bootstrap", "linux", "python", "shell"))
        )
    }

    @Test
    fun duplicateShellSessionsArePreserved() {
        assertEquals(
            listOf("linux", "shell", "shell"),
            SessionRecoveryPolicy.decode("linux,shell,shell")
        )
    }

    @Test
    fun invalidAndBootstrapModesAreIgnored() {
        assertEquals(listOf("opencode"), SessionRecoveryPolicy.decode("unknown,bootstrap,opencode"))
        assertEquals(emptyList<String>(), SessionRecoveryPolicy.decode(null))
    }
}
