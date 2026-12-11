package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeManagerTest {

    @Test
    fun defaultsToProotWithoutRootRequest() {
        assertEquals(RuntimeKind.PROOT, RuntimeManager.select(rootRequested = false, rootAvailable = true))
        assertEquals(RuntimeKind.PROOT, RuntimeManager.select(rootRequested = false, rootAvailable = false))
    }

    @Test
    fun usesChrootOnlyWhenRootIsRequestedAndSuExists() {
        assertEquals(RuntimeKind.CHROOT, RuntimeManager.select(rootRequested = true, rootAvailable = true))
    }

    @Test
    fun fallsBackToProotWhenSuIsMissing() {
        assertEquals(RuntimeKind.PROOT, RuntimeManager.select(rootRequested = true, rootAvailable = false))
    }

    @Test
    fun privilegeDescriptionNeverClaimsRealRootWithoutSu() {
        val unavailable = RuntimeManager.describePrivilege(rootAvailable = false)
        assertEquals(true, unavailable.contains("simulates uid 0"))
        assertEquals(true, unavailable.contains("no real privileges"))
    }
}
