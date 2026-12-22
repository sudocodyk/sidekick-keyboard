package com.sudocodyk.sidekickkeyboard.engine

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.abs
import kotlin.math.ln

data class SuggestionResult(
    val asTyped: String,
    val primary: String,
    val willAutocorrect: Boolean,
    val pills: List<SuggestionPill>,
)

data class SuggestionPill(
    val label: String,
    val commitText: String,
    val isHighlighted: Boolean,
    val isLiteral: Boolean = false,
)

class SpellEngine(
    entries: List<Pair<String, Long>>,
    initialPersonalWords: Set<String> = emptySet(),
) {
    private val words: Array<String>
    private val freqs: LongArray
    private val wordToIndex: HashMap<String, Int>
    private val deleteIndex: HashMap<String, IntArray>
    private val personalWords: MutableSet<String> = initialPersonalWords.map { it.lowercase() }.toMutableSet()

    init {
        val sorted = entries.sortedByDescending { it.second }
        val size = sorted.size
        words = Array(size) { sorted[it].first }
        freqs = LongArray(size) { sorted[it].second }
        wordToIndex = HashMap(size * 2)

        val tempDeletes = HashMap<String, MutableList<Int>>(size * 5)
        for (idx in 0 until size) {
            val w = words[idx]
            wordToIndex[w] = idx
            if (w.length >= 2) {
                for (i in w.indices) {
                    val del = w.removeRange(i, i + 1)
                    val list = tempDeletes.getOrPut(del) { ArrayList(2) }
                    if (list.size < 12) {
                        list.add(idx)
                    }
                }
            }
        }
        deleteIndex = HashMap(tempDeletes.size * 2)
        for ((k, v) in tempDeletes) {
            deleteIndex[k] = v.toIntArray()
        }
    }

    val dictionarySize: Int get() = words.size

    @Synchronized
    fun addPersonalWord(word: String) {
        val clean = word.trim().lowercase()
        if (clean.isNotEmpty()) {
            personalWords.add(clean)
        }
    }

    @Synchronized
    fun removePersonalWord(word: String) {
        personalWords.remove(word.trim().lowercase())
    }

    @Synchronized
    fun setPersonalWords(wordsSet: Set<String>) {
        personalWords.clear()
        wordsSet.forEach { w ->
            val clean = w.trim().lowercase()
            if (clean.isNotEmpty()) personalWords.add(clean)
        }
    }

    @Synchronized
    fun isPersonalWord(word: String): Boolean = personalWords.contains(word.lowercase())

    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        return wordToIndex.containsKey(lower) || isPersonalWord(lower)
    }

    fun suggest(
        rawWord: String,
        autocorrectEnabled: Boolean = true,
        smartContractionsEnabled: Boolean = true,
    ): SuggestionResult {
        if (rawWord.isBlank()) {
            return SuggestionResult(rawWord, rawWord, false, emptyList())
        }

        val lower = rawWord.lowercase()

        if (isPersonalWord(lower)) {
            val alts = findCandidates(lower, limit = 2).filterNot { it.equals(lower, ignoreCase = true) }
            return buildPillsForValid(rawWord, alts)
        }

        if (smartContractionsEnabled) {
            val contraction = HIGH_CONFIDENCE_CONTRACTIONS[lower]
            if (contraction != null) {
                val cased = applyCasing(rawWord, contraction)
                val willCorrect = autocorrectEnabled && cased != rawWord
                val extra = findCandidates(lower, limit = 2)
                    .filterNot { it.equals(lower, true) || it.equals(contraction, true) }
                    .map { applyCasing(rawWord, it) }
                return buildPills(rawWord, cased, willCorrect, extra)
            }
        }

        val override = COMMON_MISSPELLINGS[lower]
        if (override != null) {
            val cased = applyCasing(rawWord, override)
            val extra = findCandidates(lower, limit = 2)
                .filterNot { it.equals(override, true) || it.equals(lower, true) }
                .map { applyCasing(rawWord, it) }
            return buildPills(rawWord, cased, autocorrectEnabled, extra)
        }

        val ambiguous = AMBIGUOUS_CONTRACTIONS[lower]
        if (ambiguous != null) {
            val alts = mutableListOf(applyCasing(rawWord, ambiguous))
            findPrefixCompletions(lower, limit = 1).forEach { alts.add(applyCasing(rawWord, it)) }
            return buildPillsForValid(rawWord, alts)
        }

        if (wordToIndex.containsKey(lower)) {
            val completions = findPrefixCompletions(lower, limit = 2).map { applyCasing(rawWord, it) }
            return buildPillsForValid(rawWord, completions)
        }

        if (!lower.all { it in 'a'..'z' || it == '\'' }) {
            return buildPillsForValid(rawWord, emptyList())
        }

        if ('\'' in lower) {
            if (lower.endsWith("'s") && lower.length > 3 && wordToIndex.containsKey(lower.dropLast(2))) {
                return buildPillsForValid(rawWord, emptyList())
            }
            val stripped = lower.replace("'", "")
            val contraction = HIGH_CONFIDENCE_CONTRACTIONS[stripped]
            if (contraction != null && smartContractionsEnabled) {
                val cased = applyCasing(rawWord, contraction)
                return buildPills(rawWord, cased, autocorrectEnabled, emptyList())
            }
        }

        val candidates = findCandidates(lower, limit = 3)
        if (candidates.isEmpty()) {
            return buildPillsForValid(rawWord, emptyList())
        }

        val top = candidates.first()
        val bestDist = QwertyLayout.weightedDistance(lower, top)
        val maxAllowedDist = when {
            lower.length <= 2 -> 0.60
            lower.length <= 4 -> 1.05
            else -> 1.85
        }

        val casedTop = applyCasing(rawWord, top)
        val shouldAutocorrect = autocorrectEnabled && bestDist <= maxAllowedDist && !casedTop.equals(rawWord, ignoreCase = false)
        val rest = candidates.drop(1).map { applyCasing(rawWord, it) }
        return buildPills(rawWord, casedTop, shouldAutocorrect, rest)
    }

    private fun buildPillsForValid(rawWord: String, extras: List<String>): SuggestionResult {
        val left = extras.getOrNull(0)
        val right = extras.getOrNull(1)
        val pills = buildList {
            if (left != null) add(SuggestionPill(left, left, isHighlighted = false))
            add(SuggestionPill(rawWord, rawWord, isHighlighted = true))
            if (right != null) add(SuggestionPill(right, right, isHighlighted = false))
        }
        return SuggestionResult(
            asTyped = rawWord,
            primary = rawWord,
            willAutocorrect = false,
            pills = pills,
        )
    }

    private fun buildPills(
        rawWord: String,
        primary: String,
        willAutocorrect: Boolean,
        extras: List<String>,
    ): SuggestionResult {
        val pills = buildList {
            add(
                SuggestionPill(
                    label = if (willAutocorrect) "\"$rawWord\"" else rawWord,
                    commitText = rawWord,
                    isHighlighted = !willAutocorrect,
                    isLiteral = true,
                )
            )
            if (primary != rawWord) {
                add(
                    SuggestionPill(
                        label = primary,
                        commitText = primary,
                        isHighlighted = willAutocorrect,
                    )
                )
            }
            val third = extras.firstOrNull { !it.equals(rawWord, true) && !it.equals(primary, true) }
            if (third != null) {
                add(SuggestionPill(label = third, commitText = third, isHighlighted = false))
            }
        }
        return SuggestionResult(
            asTyped = rawWord,
            primary = if (willAutocorrect) primary else rawWord,
            willAutocorrect = willAutocorrect,
            pills = pills,
        )
    }

    private fun findCandidates(query: String, limit: Int): List<String> {
        val candidateIndices = HashSet<Int>(64)

        deleteIndex[query]?.forEach { candidateIndices.add(it) }

        val deletes1 = HashSet<String>(query.length)
        if (query.length >= 2) {
            for (i in query.indices) {
                val d1 = query.removeRange(i, i + 1)
                deletes1.add(d1)
                wordToIndex[d1]?.let { candidateIndices.add(it) }
                deleteIndex[d1]?.forEach { candidateIndices.add(it) }
            }
        }

        if (query.length >= 5) {
            for (d1 in deletes1) {
                for (j in d1.indices) {
                    val d2 = d1.removeRange(j, j + 1)
                    wordToIndex[d2]?.let { candidateIndices.add(it) }
                }
            }
        }

        if (candidateIndices.isEmpty()) return emptyList()

        val maxLenDiff = if (query.length >= 5) 2 else 1
        val maxWeighted = if (query.length >= 5) 2.1 else 1.25

        val scored = ArrayList<Pair<String, Double>>(candidateIndices.size)
        for (idx in candidateIndices) {
            val cand = words[idx]
            if (abs(cand.length - query.length) > maxLenDiff) continue
            val dist = QwertyLayout.weightedDistance(query, cand)
            if (dist > maxWeighted) continue
            val freqBonus = ln(freqs[idx].coerceAtLeast(1L).toDouble()) * 0.085
            val score = dist - freqBonus
            scored.add(cand to score)
        }

        scored.sortBy { it.second }
        return scored.take(limit).map { it.first }
    }

    private fun findPrefixCompletions(prefix: String, limit: Int): List<String> {
        if (prefix.length < 3) return emptyList()
        val results = ArrayList<String>(limit)
        val cap = minOf(words.size, 6000)
        for (i in 0 until cap) {
            val w = words[i]
            if (w.length > prefix.length && w.startsWith(prefix)) {
                results.add(w)
                if (results.size >= limit) break
            }
        }
        return results
    }

    companion object {
        fun loadFromStream(
            inputStream: InputStream,
            personalWords: Set<String> = emptySet(),
        ): SpellEngine {
            val entries = ArrayList<Pair<String, Long>>(40500)
            BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val tab = line.indexOf('\t')
                    if (tab > 0 && tab < line.length - 1) {
                        val word = line.substring(0, tab)
                        val freq = line.substring(tab + 1).toLongOrNull() ?: 1L
                        entries.add(word to freq)
                    }
                    line = reader.readLine()
                }
            }
            return SpellEngine(entries, personalWords)
        }

        fun applyCasing(typed: String, candidate: String): String {
            if (typed.isEmpty() || candidate.isEmpty()) return candidate
            val letters = typed.filter { it.isLetter() }
            if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
                return candidate.uppercase()
            }
            if (typed.first().isUpperCase()) {
                return candidate.replaceFirstChar { it.uppercaseChar() }
            }
            return candidate
        }

        val HIGH_CONFIDENCE_CONTRACTIONS: Map<String, String> = mapOf(
            "i" to "I",
            "im" to "I'm",
            "ive" to "I've",
            "dont" to "don't",
            "doesnt" to "doesn't",
            "didnt" to "didn't",
            "cant" to "can't",
            "wont" to "won't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "hasnt" to "hasn't",
            "havent" to "haven't",
            "hadnt" to "hadn't",
            "thats" to "that's",
            "whats" to "what's",
            "heres" to "here's",
            "theres" to "there's",
            "wheres" to "where's",
            "whos" to "who's",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "youd" to "you'd",
            "theyre" to "they're",
            "theyve" to "they've",
            "theyll" to "they'll",
            "weve" to "we've",
            "hes" to "he's",
            "shes" to "she's",
            "lets" to "let's",
            "aint" to "ain't",
            "yall" to "y'all",
        )

        val AMBIGUOUS_CONTRACTIONS: Map<String, String> = mapOf(
            "ill" to "I'll",
            "id" to "I'd",
            "its" to "it's",
            "well" to "we'll",
            "were" to "we're",
            "shell" to "she'll",
            "hell" to "he'll",
            "wed" to "we'd",
        )

        val COMMON_MISSPELLINGS: Map<String, String> = mapOf(
            "teh" to "the",
            "abd" to "and",
            "qwerrty" to "qwerty",
            "definately" to "definitely",
            "definetly" to "definitely",
            "recieve" to "receive",
            "seperate" to "separate",
            "becuase" to "because",
            "thier" to "their",
            "tommorow" to "tomorrow",
            "tomorow" to "tomorrow",
            "freind" to "friend",
            "untill" to "until",
            "accomodate" to "accommodate",
            "occured" to "occurred",
            "wierd" to "weird",
            "beleive" to "believe",
            "acheive" to "achieve",
            "goverment" to "government",
            "enviroment" to "environment",
            "neccessary" to "necessary",
            "necesary" to "necessary",
            "buisness" to "business",
            "calender" to "calendar",
            "collegue" to "colleague",
            "commitee" to "committee",
            "existance" to "existence",
            "febuary" to "February",
            "wensday" to "Wednesday",
            "restaraunt" to "restaurant",
            "resturant" to "restaurant",
            "priviledge" to "privilege",
            "maintenence" to "maintenance",
            "independant" to "independent",
            "knowlege" to "knowledge",
            "occassion" to "occasion",
            "persistant" to "persistent",
            "recomend" to "recommend",
            "rythm" to "rhythm",
            "suprise" to "surprise",
            "truely" to "truly",
            "vaccuum" to "vacuum",
            "wich" to "which",
            "waht" to "what",
            "taht" to "that",
            "jsut" to "just",
        )
    }
}
