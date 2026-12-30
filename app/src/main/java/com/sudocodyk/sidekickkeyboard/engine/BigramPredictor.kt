package com.sudocodyk.sidekickkeyboard.engine

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Lightweight conversational next-word predictor + contextual disambiguator
 * for common pairs (its/it's, their/there) and context-aware candidate ranking.
 */
class BigramPredictor(
    private var bigrams: Map<String, List<String>>,
) {
    val size: Int get() = bigrams.size

    fun install(loaded: BigramPredictor) {
        bigrams = loaded.bigrams
    }

    fun predictNext(
        previousWord: String,
        limit: Int = 3,
        capitalizeFirst: Boolean = false,
    ): List<String> {
        val key = previousWord.trim().lowercase()
        if (key.isEmpty() || limit <= 0) return emptyList()
        val raw = bigrams[key] ?: return emptyList()
        return raw.take(limit).map { word ->
            val display = DISPLAY_CASING[word] ?: word
            if (capitalizeFirst) {
                display.replaceFirstChar { it.uppercaseChar() }
            } else {
                display
            }
        }
    }

    /**
     * Returns 0-based rank if [candidate] is a predicted next word after [previousWord],
     * or -1 if not found. Used by [SpellEngine] to break ties between competing typo candidates
     * using the previous word (e.g. "going thre" -> "there", "coming fomr" -> "from").
     */
    fun bigramRank(previousWord: String?, candidate: String): Int {
        val prev = previousWord?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return -1
        val list = bigrams[prev] ?: return -1
        val target = candidate.lowercase()
        return list.indexOfFirst { it.equals(target, ignoreCase = true) }
    }

    /**
     * Returns a contextually preferred alternative for ambiguous pairs (its/it's, their/there)
     * given [previousWord], or null if no strong contextual preference applies.
     */
    fun contextualPreference(previousWord: String?, typedWord: String): String? {
        val prev = previousWord?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val lower = typedWord.lowercase()
        return when (lower) {
            "its" -> when {
                prev == null || prev in PREFERS_IT_IS -> "it's"
                prev in PREFERS_ITS -> null
                else -> null
            }
            "it's" -> when {
                prev != null && prev in PREFERS_ITS -> "its"
                else -> null
            }
            "their" -> when {
                prev != null && prev in PREFERS_THERE -> "there"
                else -> null
            }
            "there" -> when {
                prev != null && prev in PREFERS_THEIR -> "their"
                else -> null
            }
            else -> null
        }
    }

    companion object {
        fun empty(): BigramPredictor = BigramPredictor(emptyMap())

        fun loadFromStream(inputStream: InputStream): BigramPredictor {
            val map = HashMap<String, List<String>>(512)
            BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val tab = line.indexOf('\t')
                    if (tab > 0 && tab < line.length - 1) {
                        val key = line.substring(0, tab).trim().lowercase()
                        val values = line.substring(tab + 1)
                            .split(',')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        if (key.isNotEmpty() && values.isNotEmpty()) {
                            map[key] = values
                        }
                    }
                    line = reader.readLine()
                }
            }
            return BigramPredictor(map)
        }

        private val DISPLAY_CASING: Map<String, String> = mapOf(
            "i" to "I",
            "i'm" to "I'm",
            "i'll" to "I'll",
            "i've" to "I've",
            "i'd" to "I'd",
            "epcot" to "Epcot",
            "disney" to "Disney",
            "orlando" to "Orlando",
            "dan" to "Dan",
            "cody" to "Cody",
            "bluebubbles" to "BlueBubbles",
            "sidekick" to "Sidekick",
            "skyliner" to "Skyliner",
            "christmas" to "Christmas",
        )

        private val PREFERS_IT_IS: Set<String> = setOf(
            "think", "hope", "know", "guess", "bet", "said", "says", "maybe",
            "yeah", "yep", "nah", "no", "yes", "well", "if", "when", "that",
            "and", "but", "so", "because", "cause", "cuz", "tho", "actually",
            "honestly", "probably", "prolly", "looks", "sounds", "feels", "seems",
            "like", "since", "while", "unless", "until", "where", "what", "why",
            "how", "tbh", "omg", "lol", "lmao", "haha", "glad", "sure", "weird",
        )

        private val PREFERS_ITS: Set<String> = setOf(
            "on", "in", "at", "of", "with", "for", "by", "to", "from", "into",
            "onto", "under", "over", "about", "lost", "kept", "has", "had",
            "took", "got", "own", "all", "both", "check", "checked", "love",
        )

        private val PREFERS_THERE: Set<String> = setOf(
            "over", "right", "out", "up", "down", "back", "here", "hi", "hey",
            "hello", "is", "are", "was", "were", "be", "been", "go", "going",
            "went", "get", "got", "getting", "stay", "staying", "still", "almost",
            "already", "nearly", "somewhere", "anywhere", "nowhere", "everywhere",
            "stop", "wait", "waiting", "put", "sit", "stand", "live", "work",
            "park", "meet", "heading", "head",
        )

        private val PREFERS_THEIR: Set<String> = setOf(
            "in", "on", "at", "with", "for", "from", "to", "by", "of", "about",
            "like", "love", "hate", "see", "saw", "met", "found", "lost", "took",
            "brought", "bought", "have", "had", "use", "using", "check", "checked",
            "called", "texted", "told", "asked", "helped", "visited", "all", "both",
        )
    }
}
