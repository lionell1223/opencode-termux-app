package dev.opencode.termux

/**
 * Pulls http(s) URLs out of terminal text. Trailing punctuation that shells
 * wrap around links is stripped; the scheme is restricted so a long-press
 * cannot launch file: or intent: URIs.
 */
object LinkFinder {
    private val URL = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
    private val TRAILING = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '\'', '"')

    fun find(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return URL.findAll(text)
            .map { clean(it.value) }
            .filter { it.length > "https://".length }
            .filter { url ->
                val scheme = url.substringBefore(':').lowercase()
                scheme == "http" || scheme == "https"
            }
            .distinct()
            .toList()
    }

    private fun clean(raw: String): String {
        var value = raw
        while (value.length > 8 && value.last() in TRAILING) {
            value = value.dropLast(1)
        }
        return value
    }
}
