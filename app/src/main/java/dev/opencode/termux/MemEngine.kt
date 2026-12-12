package dev.opencode.termux

/**
 * JNI facade for libmemengine.so.
 * Primary agent path is the standalone `mem` binary on PATH;
 * this class is for in-app UI (Root vs Virtual toggle) and diagnostics.
 */
object MemEngine {
    init {
        try {
            System.loadLibrary("memengine")
        } catch (_: UnsatisfiedLinkError) {
            // Native lib may be absent on pure JVM unit-test hosts.
        }
    }

    external fun nativeAttach(pid: Int, mode: String): Boolean
    external fun nativeExec(args: Array<String>): String

    enum class Mode { ROOT, VIRTUAL }

    fun attach(pid: Int, mode: Mode): Boolean {
        return try {
            nativeAttach(pid, if (mode == Mode.ROOT) "root" else "virtual")
        } catch (_: Throwable) {
            false
        }
    }
}
