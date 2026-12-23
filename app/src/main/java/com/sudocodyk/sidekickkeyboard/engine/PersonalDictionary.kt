package com.sudocodyk.sidekickkeyboard.engine

/**
 * Tracks unknown words the user types as-is (without being autocorrected) and automatically
 * promotes any word typed [AUTO_LEARN_THRESHOLD] times to the Personal Dictionary,
 * preserving natural capitalization (e.g. a friend's name).
 */
class PersonalDictionary(
    initialCounts: Map<String, Int> = emptyMap(),
    initialCasing: Map<String, String> = emptyMap(),
) {
    private val counts: MutableMap<String, Int> = initialCounts.toMutableMap()
    private val preferredCasing: MutableMap<String, String> = initialCasing.toMutableMap()

    @Synchronized
    fun recordTypedUnknown(rawWord: String, wasAutoCapitalized: Boolean = false): String? {
        val trimmed = rawWord.trim()
        if (trimmed.length < MIN_LENGTH) return null
        if (!trimmed.all { it.isLetter() || it == '\'' }) return null
        if (trimmed.all { it == '\'' }) return null

        val lower = trimmed.lowercase()
        val nextCount = (counts[lower] ?: 0) + 1

        if (!wasAutoCapitalized && trimmed.any { it.isUpperCase() }) {
            preferredCasing[lower] = trimmed
        } else if (!preferredCasing.containsKey(lower)) {
            preferredCasing[lower] = if (wasAutoCapitalized) lower else trimmed
        }

        if (nextCount >= AUTO_LEARN_THRESHOLD) {
            counts.remove(lower)
            val promoted = preferredCasing.remove(lower) ?: lower
            return promoted
        }

        counts[lower] = nextCount
        return null
    }

    @Synchronized
    fun countFor(word: String): Int = counts[word.trim().lowercase()] ?: 0

    @Synchronized
    fun snapshotCounts(): Map<String, Int> = HashMap(counts)

    @Synchronized
    fun snapshotCasing(): Map<String, String> = HashMap(preferredCasing)

    @Synchronized
    fun clearCandidate(word: String) {
        val lower = word.trim().lowercase()
        counts.remove(lower)
        preferredCasing.remove(lower)
    }

    companion object {
        const val AUTO_LEARN_THRESHOLD = 3
        const val MIN_LENGTH = 3

        fun encodeState(counts: Map<String, Int>, casing: Map<String, String>): String {
            return counts.entries.joinToString("\n") { (lower, count) ->
                val display = casing[lower] ?: lower
                "$lower\t$count\t$display"
            }
        }

        fun decodeState(encoded: String?): Pair<Map<String, Int>, Map<String, String>> {
            if (encoded.isNullOrBlank()) return emptyMap<String, Int>() to emptyMap()
            val counts = HashMap<String, Int>()
            val casing = HashMap<String, String>()
            for (line in encoded.split('\n')) {
                val parts = line.split('\t')
                if (parts.size >= 2) {
                    val lower = parts[0].trim().lowercase()
                    val count = parts[1].toIntOrNull() ?: continue
                    if (lower.isNotEmpty() && count > 0) {
                        counts[lower] = count
                        val display = parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: lower
                        casing[lower] = display
                    }
                }
            }
            return counts to casing
        }
    }
}
