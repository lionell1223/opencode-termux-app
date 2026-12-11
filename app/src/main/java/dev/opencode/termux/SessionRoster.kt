package dev.opencode.termux

/**
 * In-memory session list. The foreground service owns the processes; this
 * object only tracks identity, focus and exit so the rules can be tested
 * without Android.
 */
class SessionRoster {
    data class Entry(
        val id: Long,
        val mode: String,
        var label: String,
        var running: Boolean = true,
        var exitStatus: Int? = null
    )

    private val entries = mutableListOf<Entry>()
    private var nextId = 1L
    var activeId: Long = -1
        private set

    fun all(): List<Entry> = entries.toList()

    fun active(): Entry? = entries.firstOrNull { it.id == activeId }

    fun runningCount(): Int = entries.count { it.running }

    fun findRunning(mode: String): Entry? = entries.firstOrNull { it.mode == mode && it.running }

    fun add(mode: String, label: String): Entry {
        val entry = Entry(id = nextId++, mode = mode, label = label)
        entries += entry
        activeId = entry.id
        return entry
    }

    fun focus(id: Long): Boolean {
        if (entries.none { it.id == id }) return false
        activeId = id
        return true
    }

    fun rename(id: Long, label: String) {
        entries.firstOrNull { it.id == id }?.label = label
    }

    fun markExited(id: Long, status: Int) {
        val entry = entries.firstOrNull { it.id == id } ?: return
        entry.running = false
        entry.exitStatus = status
    }

    /**
     * Removes a tab. Focus moves to the nearest remaining entry so closing
     * one session never drops the user out of the terminal when others live.
     */
    fun close(id: Long): Entry? {
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return null
        val removed = entries.removeAt(index)
        if (activeId == id) {
            activeId = when {
                entries.isEmpty() -> -1
                index <= entries.lastIndex -> entries[index].id
                else -> entries.last().id
            }
        }
        return removed
    }
}
