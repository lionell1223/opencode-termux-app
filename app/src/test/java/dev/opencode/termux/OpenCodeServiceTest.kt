package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OpenCodeServiceTest {

    private val tcpHeader =
        "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"

    @Test
    fun findsTheManagedPortInode() {
        val lines = listOf(
            tcpHeader,
            "   0: 0100007F:C0DE 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 424242 1 0000000000000000 100 0 0 10 0",
            "   1: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 111111 1 0000000000000000 100 0 0 10 0"
        )
        assertEquals(setOf(424242L), OpenCodeService.parsePortInodes(lines, OpenCodeService.MANAGED_PORT))
    }

    @Test
    fun ignoresUnrelatedPortsAndZeroInodes() {
        val lines = listOf(
            tcpHeader,
            "   0: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 111111 1",
            "   1: 0100007F:C0DE 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 0 1"
        )
        assertTrue(OpenCodeService.parsePortInodes(lines, OpenCodeService.MANAGED_PORT).isEmpty())
    }

    @Test
    fun mapsSocketInodesToPids() {
        val proc = Files.createTempDirectory("proc-test").toFile()
        try {
            val pidDir = File(proc, "1234/fd")
            pidDir.mkdirs()
            Files.createSymbolicLink(File(pidDir, "7").toPath(), java.nio.file.Paths.get("socket:[424242]"))
            File(proc, "1234/cmdline").writeBytes("opencode\u0000serve\u0000".toByteArray())
            assertEquals(listOf(1234), OpenCodeService.findPidsForInodes(proc, setOf(424242L)))
            assertTrue(OpenCodeService.isOpenCodeProcess(proc, 1234))
        } finally {
            proc.deleteRecursively()
        }
    }

    @Test
    fun doesNotTreatOtherProcessesAsOpenCode() {
        val proc = Files.createTempDirectory("proc-test-other").toFile()
        try {
            val pidDir = File(proc, "77/fd")
            pidDir.mkdirs()
            Files.createSymbolicLink(File(pidDir, "3").toPath(), java.nio.file.Paths.get("socket:[99]"))
            File(proc, "77/cmdline").writeBytes("sshd\u0000".toByteArray())
            assertFalse(OpenCodeService.isOpenCodeProcess(proc, 77))
        } finally {
            proc.deleteRecursively()
        }
    }
}
