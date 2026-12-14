package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionRecoveryPolicyTest {
    @Test
    fun onlySafeSessionTypesArePersisted() {
        assertEquals(
            "opencode,bootstrap,linux,python,shell,bootstrap",
            SessionRecoveryPolicy.encode(listOf("opencode", "bootstrap", "linux", "python", "shell", "bootstrap"))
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
    fun invalidModesAreIgnoredAndBootstrapCanBeRecovered() {
        assertEquals(listOf("bootstrap", "opencode"), SessionRecoveryPolicy.decode("unknown,bootstrap,opencode"))
        assertEquals(emptyList<String>(), SessionRecoveryPolicy.decode(null))
    }
}
