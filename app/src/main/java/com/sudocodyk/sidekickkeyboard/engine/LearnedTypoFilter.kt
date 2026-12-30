package com.sudocodyk.sidekickkeyboard.engine

/**
 * Identifies previously saved personal words that are obvious typos.
 *
 * v1.1.0 stored manually added words, Backspace-undo words, quoted-literal taps and
 * words auto-learned after being typed 3 times in the same set, so the source cannot
 * be recovered. Migration therefore drops only words that the dictionary-only engine
 * would confidently autocorrect into a different common word, and keeps anything the
 * user capitalized (likely a name) plus words the engine leaves alone.
 */
object LearnedTypoFilter {
    fun isObviousTypo(dictionaryOnlyEngine: SpellEngine, word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.length < 3) return false
        if (trimmed.any { it.isUpperCase() }) return false
        if (!trimmed.all { it in 'a'..'z' || it == '\'' }) return false
        if (dictionaryOnlyEngine.isKnownWord(trimmed)) return false
        val suggestion = dictionaryOnlyEngine.suggest(trimmed)
        if (!suggestion.willAutocorrect) return false
        val primary = suggestion.primary.lowercase()
        if (primary == trimmed.lowercase()) return false
        if (' ' in primary) return false
        return true
    }

    fun migrate(saved: Set<String>, dictionaryOnlyEngine: SpellEngine): Pair<Set<String>, Set<String>> {
        val kept = LinkedHashSet<String>()
        val dropped = LinkedHashSet<String>()
        for (word in saved) {
            if (isObviousTypo(dictionaryOnlyEngine, word)) dropped.add(word) else kept.add(word)
        }
        return kept to dropped
    }
}
