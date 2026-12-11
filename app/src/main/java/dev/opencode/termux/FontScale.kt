package dev.opencode.termux

import kotlin.math.roundToInt

/**
 * Maps a pinch scale factor onto a terminal font size in sp.
 * Incremental factors near 1.0 still move by one step so a slow pinch is not stuck.
 */
object FontScale {
    const val MIN = 8
    const val MAX = 32
    const val DEFAULT = 14

    fun apply(current: Int, factor: Float): Int {
        if (factor.isNaN() || factor.isInfinite() || factor <= 0f) return current.coerceIn(MIN, MAX)
        val base = current.coerceIn(MIN, MAX)
        if (factor == 1f) return base
        val rounded = (base * factor).roundToInt().coerceIn(MIN, MAX)
        if (rounded != base) return rounded
        return when {
            factor >= 1.06f -> (base + 1).coerceAtMost(MAX)
            factor <= 0.94f -> (base - 1).coerceAtLeast(MIN)
            else -> base
        }
    }
}
