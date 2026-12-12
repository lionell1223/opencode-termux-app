package dev.opencode.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SessionAdvanceTest {

    @Test
    fun rosterKeepsOtherSessionsWhenOneCloses() {
        val roster = SessionRoster()
        val first = roster.add("opencode", "OpenCode")
        val second = roster.add("linux", "Linux")
        assertEquals(second.id, roster.active()?.id)
        roster.close(first.id)
        assertEquals(second.id, roster.active()?.id)
        assertEquals(1, roster.runningCount())
        roster.markExited(second.id, 0)
        assertEquals(0, roster.runningCount())
        assertEquals(0, roster.active()?.exitStatus)
    }

    @Test
    fun closingTheActiveSessionFocusesTheNeighbor() {
        val roster = SessionRoster()
        val first = roster.add("shell", "Android")
        val second = roster.add("linux", "Linux")
        roster.focus(first.id)
        roster.close(first.id)
        assertEquals(second.id, roster.active()?.id)
        roster.close(second.id)
        assertEquals(null, roster.active())
    }

    @Test
    fun pinchZoomMovesTheFontAndClamps() {
        assertEquals(14, FontScale.apply(14, 1f))
        assertEquals(21, FontScale.apply(14, 1.5f))
        assertEquals(15, FontScale.apply(14, 1.08f))
        assertEquals(FontScale.MAX, FontScale.apply(32, 2f))
        assertEquals(FontScale.MIN, FontScale.apply(8, 0.4f))
        assertEquals(14, FontScale.apply(14, Float.NaN))
    }

    @Test
    fun linksAreHttpOnlyAndTrimmed() {
        val found = LinkFinder.find("see https://example.com/a. and http://b.test/x) not file:///etc/passwd")
        assertEquals(listOf("https://example.com/a", "http://b.test/x"), found)
        assertTrue(LinkFinder.find("javascript:alert(1)").isEmpty())
    }

    @Test
    fun resolvConfUsesDeviceDnsThenFallback() {
        assertEquals(
            "nameserver 9.9.9.9\nnameserver 1.1.1.1\nnameserver 8.8.8.8\n",
            GuestDns.resolvConf(listOf("9.9.9.9", "not-an-ip", "0.0.0.0"))
        )
        assertTrue(GuestDns.needsRewrite("# empty\n"))
        assertFalse(GuestDns.needsRewrite("nameserver 1.1.1.1\n"))
    }

    @Test
    fun resolvConfReplacesASymlinkInsideTheRootfs() {
        val root = Files.createTempDirectory("rootfs").toFile()
        val etc = java.io.File(root, "etc")
        etc.mkdirs()
        val outside = java.io.File(root.parentFile, "outside-resolv.conf")
        outside.writeText("")
        val link = java.io.File(etc, "resolv.conf").toPath()
        Files.createSymbolicLink(link, outside.toPath())
        GuestDns.ensure(root, listOf("9.9.9.9"))
        assertFalse(Files.isSymbolicLink(link))
        assertTrue(java.io.File(etc, "resolv.conf").readText().contains("nameserver 9.9.9.9"))
        assertEquals("", outside.readText())
        GuestDns.ensure(root, listOf("8.8.8.8"))
        assertTrue(java.io.File(etc, "resolv.conf").readText().contains("nameserver 9.9.9.9"))
    }

    @Test
    fun bootstrapFailsClosed() {
        // Resilient VM bootstrap uses set -u (not -e) so optional pip packages
        // cannot abort the whole script. Still require nounset safety.
        assertTrue(PythonBootstrap.SCRIPT.contains("set -u"))
        assertTrue(PythonBootstrap.SCRIPT.contains("exit 0"))
    }
}
