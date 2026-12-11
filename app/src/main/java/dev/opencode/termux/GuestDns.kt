package dev.opencode.termux

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Android does not give a PRoot guest a usable resolver. Writes a regular
 * /etc/resolv.conf inside the rootfs (never through a symlink) when the
 * current file has no nameserver lines.
 */
object GuestDns {
    val FALLBACK = listOf("1.1.1.1", "8.8.8.8")

    private val IPV4 = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$""")

    fun isAddress(value: String): Boolean {
        val v = value.trim()
        if (v.isEmpty() || v == "0.0.0.0" || v == "::" || v == "::1") return false
        if (IPV4.matches(v)) {
            return v.split('.').all { octet -> (octet.toIntOrNull() ?: 256) in 0..255 }
        }
        if (!v.contains(':') || v.any { it != ':' && it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
            return false
        }
        val halves = v.split("::")
        if (halves.size > 2) return false
        val groups = v.split(':').filter { it.isNotEmpty() }
        return groups.isNotEmpty() && groups.size <= 8 && groups.all { it.length <= 4 }
    }

    fun nameservers(candidates: List<String>): List<String> {
        val accepted = candidates.map { it.trim() }.filter { isAddress(it) }
        return (accepted + FALLBACK).distinct().take(3)
    }

    fun resolvConf(candidates: List<String>): String {
        return nameservers(candidates).joinToString(separator = "") { "nameserver $it\n" }
    }

    fun needsRewrite(existing: String?): Boolean {
        if (existing.isNullOrBlank()) return true
        return existing.lineSequence()
            .map { it.trim() }
            .none { line ->
                line.startsWith("nameserver ") && isAddress(line.removePrefix("nameserver ").trim())
            }
    }

    fun ensure(rootfs: File, candidates: List<String>) {
        val etc = File(rootfs, "etc")
        if (!etc.isDirectory && !etc.mkdirs() && !etc.isDirectory) return
        val file = File(etc, "resolv.conf")
        val link = Files.isSymbolicLink(file.toPath())
        val current = if (file.exists() || link) runCatching { file.readText() }.getOrNull() else null
        if (!link && !needsRewrite(current)) return
        if (link) Files.delete(file.toPath())
        file.writeText(resolvConf(candidates))
    }

    fun androidCandidates(): List<String> {
        return listOf("net.dns1", "net.dns2", "net.dns3").mapNotNull { prop ->
            runCatching {
                val process = ProcessBuilder("getprop", prop).redirectErrorStream(true).start()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    return@runCatching null
                }
                process.inputStream.bufferedReader().readText().trim().takeIf { it.isNotEmpty() }
            }.getOrNull()
        }
    }
}
