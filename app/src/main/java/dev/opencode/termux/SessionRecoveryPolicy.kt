package dev.opencode.termux

/**
 * Session processes cannot survive an Android app-process death. Persist only
 * session types that are safe to start again as fresh processes.
 */
object SessionRecoveryPolicy {
    private val recoverableModes = setOf("opencode", "linux", "python", "shell", "bootstrap")

    fun encode(modes: List<String>): String =
        modes.filter { it in recoverableModes }.joinToString(",")

    fun decode(value: String?): List<String> =
        value.orEmpty().split(',').filter { it in recoverableModes }
}
