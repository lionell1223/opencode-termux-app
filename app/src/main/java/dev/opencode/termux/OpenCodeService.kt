package dev.opencode.termux

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * OpenCode's managed service defaults to port 0xC0DE (49374). A crashed or
 * backgrounded previous instance can keep that port bound. We only ever kill
 * processes owned by this app's UID that are verifiably OpenCode servers.
 */
object OpenCodeService {
    const val MANAGED_PORT = 0xC0DE

    data class CleanupResult(
        val killedPids: List<Int>,
        val portFree: Boolean
    )

    fun isPortFree(port: Int): Boolean {
        return runCatching {
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
        }.getOrDefault(false)
    }

    fun parsePortInodes(lines: List<String>, port: Int): Set<Long> {
        val hexPort = port.toString(16).uppercase().padStart(4, '0')
        return lines.asSequence()
            .drop(1)
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.size > 9 }
            .filter { row -> row[1].substringAfterLast(':').equals(hexPort, ignoreCase = true) }
            .mapNotNull { row -> row[9].toLongOrNull() }
            .filter { it != 0L }
            .toSet()
    }

    fun findPidsForInodes(procRoot: File, inodes: Set<Long>): List<Int> {
        if (inodes.isEmpty()) return emptyList()
        val targets = inodes.map { "socket:[$it]" }.toSet()
        val dirs = procRoot.listFiles() ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            val fds = File(dir, "fd").listFiles() ?: return@mapNotNull null
            val owns = fds.any { fd ->
                runCatching { Files.readSymbolicLink(fd.toPath()).toString() }.getOrNull() in targets
            }
            if (owns) pid else null
        }
    }

    fun isOpenCodeProcess(procRoot: File, pid: Int): Boolean {
        val cmdline = File(procRoot, "$pid/cmdline")
        if (!cmdline.isFile) return false
        val text = runCatching {
            cmdline.readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ')
        }.getOrDefault("")
        return text.contains("opencode", ignoreCase = true)
    }

    fun cleanup(procRoot: File = File("/proc"), port: Int = MANAGED_PORT): CleanupResult {
        if (isPortFree(port)) return CleanupResult(emptyList(), true)
        val lines = mutableListOf<String>()
        listOf("net/tcp", "net/tcp6").forEach { name ->
            val file = File(procRoot, name)
            if (file.isFile) lines += runCatching { file.readLines() }.getOrDefault(emptyList())
        }
        val inodes = parsePortInodes(lines, port)
        val pids = findPidsForInodes(procRoot, inodes)
        val killed = mutableListOf<Int>()
        pids.forEach { pid ->
            if (pid == android.os.Process.myPid()) return@forEach
            if (!isOpenCodeProcess(procRoot, pid)) return@forEach
            val sent = runCatching {
                Os.kill(pid, OsConstants.SIGTERM)
                true
            }.getOrDefault(false)
            if (sent) killed += pid
        }
        if (killed.isNotEmpty()) {
            repeat(10) {
                if (isPortFree(port)) return CleanupResult(killed, true)
                Thread.sleep(100)
            }
        }
        return CleanupResult(killed, isPortFree(port))
    }
}
