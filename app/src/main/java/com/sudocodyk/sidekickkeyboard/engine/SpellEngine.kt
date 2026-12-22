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

/**
 * Dictionary + autocorrect engine.
 *
 * Autocorrect-on-Space policy (v1.0.2):
 *  1. Words the user accepted (personal dictionary / undo of an autocorrect) are never changed.
 *  2. Unambiguous contractions (im -> I'm, dont -> don't, i -> I, ...) are applied.
 *  3. Any known dictionary word or built-in everyday/texting/Disney whitelist word is never changed.
 *  4. Words with digits, words with capitals anywhere but the first letter (NASA, iPhone, McD),
 *     stretched/expressive spellings whose collapsed form is known (soooo, hahaha, ohh, nooo),
 *     and every other 1-2 letter word are never changed.
 *  5. Unknown 3-4 letter words: only a single edit (transposition, adjacent-key substitution,
 *     missing/extra/duplicate letter) to a common English word, with a clear margin.
 *  6. Unknown 5+ letter words: up to two edits to a common English word, ranked by QWERTY-weighted
 *     distance and frequency, with a clear margin over the runner-up.
 * Suggestions may still appear on the bar even when nothing is auto-committed.
 */
class SpellEngine(
    entries: List<Pair<String, Long>>,
    initialPersonalWords: Set<String> = emptySet(),
) {
    private val words: Array<String>
    private val freqs: LongArray
    private val wordToIndex: HashMap<String, Int>
    private val deleteIndex: HashMap<String, IntArray>
    private val personalWords: MutableSet<String> = initialPersonalWords.map { it.lowercase() }.toMutableSet()
    private val commonRankCutoff: Int

    init {
        val sorted = entries.sortedByDescending { it.second }
        val size = sorted.size
        words = Array(size) { sorted[it].first }
        freqs = LongArray(size) { sorted[it].second }
        wordToIndex = HashMap(size * 2)

        // "Common" = among the most frequent words (rank-based), so obscure words are never auto-committed.
        commonRankCutoff = minOf(size, COMMON_RANK_LIMIT)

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

    fun isWhitelisted(word: String): Boolean = EVERYDAY_WHITELIST.contains(word.lowercase())

    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        return wordToIndex.containsKey(lower) || EVERYDAY_WHITELIST.contains(lower) || isPersonalWord(lower)
    }

    private fun isDictionaryOrWhitelist(lower: String): Boolean =
        wordToIndex.containsKey(lower) || EVERYDAY_WHITELIST.contains(lower)

    private fun frequencyOf(lower: String): Long =
        wordToIndex[lower]?.let { freqs[it] } ?: if (EVERYDAY_WHITELIST.contains(lower)) WHITELIST_FREQ else 0L

    private fun isCommonWord(lower: String): Boolean {
        if (EVERYDAY_WHITELIST.contains(lower)) return true
        val idx = wordToIndex[lower] ?: return false
        return idx < commonRankCutoff
    }

    private class Candidate(val word: String, val edits: Int, val weighted: Double, val score: Double)

    fun suggest(
        rawWord: String,
        autocorrectEnabled: Boolean = true,
        smartContractionsEnabled: Boolean = true,
    ): SuggestionResult {
        if (rawWord.isBlank()) {
            return SuggestionResult(rawWord, rawWord, false, emptyList())
        }

        val lower = rawWord.lowercase()

        // 1. Words the user explicitly accepted (personal dictionary, undo, verbatim tap) always win.
        if (isPersonalWord(lower)) {
            val alts = findCandidates(lower, limit = 2).filterNot { it.equals(lower, ignoreCase = true) }
            return buildPillsForValid(rawWord, alts)
        }

        // Words containing digits (v1, 2x, 50mp) are never touched.
        if (rawWord.any { it.isDigit() }) {
            return buildPillsForValid(rawWord, emptyList())
        }

        // Capitals anywhere except the first letter: acronyms (NASA, WDW) and mixed-case names
        // (iPhone, McDonald) are left alone. Sentence-start "Teh"/"Dont" still get corrected.
        val letters = rawWord.filter { it.isLetter() }
        val unusualCaps = letters.length >= 2 && letters.drop(1).any { it.isUpperCase() }

        // 2. Unambiguous contractions.
        if (smartContractionsEnabled) {
            val contraction = HIGH_CONFIDENCE_CONTRACTIONS[lower]
            if (contraction != null) {
                val cased = if (unusualCaps && letters.all { it.isUpperCase() }) contraction.uppercase()
                    else applyCasing(rawWord, contraction)
                val willCorrect = autocorrectEnabled && !unusualCaps && cased != rawWord
                val extra = findCandidates(lower, limit = 2)
                    .filterNot { it.equals(lower, true) || it.equals(contraction, true) }
                    .map { applyCasing(rawWord, it) }
                return buildPills(rawWord, cased, willCorrect, extra)
            }
        }

        if (unusualCaps) {
            return buildPillsForValid(rawWord, emptyList())
        }

        // Explicit common misspellings (only for words that are not themselves valid words).
        val override = COMMON_MISSPELLINGS[lower]
        if (override != null && !isDictionaryOrWhitelist(lower)) {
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

        // 3. Known valid words are never auto-replaced.
        if (isDictionaryOrWhitelist(lower)) {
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
            return buildPillsForValid(rawWord, emptyList())
        }

        // 4a. Stretched / expressive spellings: if collapsing repeated letters gives a known word
        // (soooo -> soo -> so, hahaha, ohhh -> oh, yesss -> yes, nooo -> no), keep it as typed.
        if (hasRepeatedRun(lower)) {
            val stretched = stretchedBase(lower)
            if (stretched != null) {
                val (base, expressive) = stretched
                if (expressive || !autocorrectEnabled) {
                    // soooo, nooo, yesss, hahaha: keep exactly as typed; offer the base on the bar.
                    val extra = if (base != lower) listOf(applyCasing(rawWord, base)) else emptyList()
                    return buildPillsForValid(rawWord, extra)
                }
                // helllo -> hello, goood -> good: a clean collapse of a duplicated letter.
                val cased = applyCasing(rawWord, base)
                return buildPills(rawWord, cased, cased != rawWord, emptyList())
            }
        }

        val scored = scoredCandidates(lower)

        // 4b. 1-2 letter words are never hijacked on Space; suggestions may still show.
        if (lower.length <= 2) {
            val alts = scored.take(2).map { applyCasing(rawWord, it.word) }
            return buildPillsForValid(rawWord, alts)
        }

        if (scored.isEmpty()) {
            return buildPillsForValid(rawWord, emptyList())
        }

        var best = scored.first()
        // Swapped adjacent letters are a very specific slip: prefer a common transposition
        // candidate (peice -> piece, wnat -> want) over a more frequent substitution (price, what).
        if (best.edits == 1 && !isAdjacentTransposition(lower, best.word)) {
            val transposed = scored.firstOrNull {
                it.edits == 1 && isAdjacentTransposition(lower, it.word) && isCommonWord(it.word) &&
                    it.score - best.score <= TRANSPOSITION_PREFERENCE
            }
            if (transposed != null) best = transposed
        }
        val others = scored.filter { it !== best }
        val runnerUp = others.firstOrNull()
        val bestFreq = frequencyOf(best.word)
        // Clear winner: a real score gap; OR the best word is far more common than the runner-up
        // (helo -> help over hell, nad -> and over had); OR the best is a swapped-letter fix and no
        // other plausible single typo is close behind.
        val clearMargin = runnerUp == null ||
            runnerUp.score - best.score >= MARGIN ||
            (best.score < runnerUp.score && bestFreq >= FREQUENCY_DOMINANCE * frequencyOf(runnerUp.word).coerceAtLeast(1L)) ||
            (best.edits == 1 && isAdjacentTransposition(lower, best.word) &&
                others.none { it.score - best.score < MARGIN && it.edits == 1 && isAdjacentTransposition(lower, it.word) })

        val eligible = best.word.length >= 3 && if (lower.length <= 4) {
            best.edits == 1 &&
                isSinglePlausibleTypo(lower, best.word) &&
                isCommonWord(best.word) &&
                clearMargin
        } else {
            best.edits in 1..2 &&
                best.weighted <= (if (best.edits == 1) 1.05 else 1.6) &&
                // Two-edit fixes must not chop the word down (fxeoo -> foo).
                (best.edits == 1 || abs(best.word.length - lower.length) <= 1) &&
                isCommonWord(best.word) &&
                clearMargin
        }

        val casedTop = applyCasing(rawWord, best.word)
        val shouldAutocorrect = autocorrectEnabled && eligible && casedTop != rawWord
        val rest = scored.drop(1).take(2).map { applyCasing(rawWord, it.word) }
        return buildPills(rawWord, casedTop, shouldAutocorrect, rest)
    }

    private fun hasRepeatedRun(lower: String): Boolean =
        lower.indices.any { i -> i > 0 && lower[i] == lower[i - 1] }

    /**
     * If collapsing repeated letters turns [lower] into a known word, returns that base word plus
     * whether the spelling is expressive (should be kept as typed). Expressive: a run of 4+ letters,
     * a short base (<= 3 letters, e.g. so, no, yes, oh), or a whitelist interjection/slang word.
     * Returns null when no collapsed form is a known word.
     */
    private fun stretchedBase(lower: String): Pair<String, Boolean>? {
        val c2 = collapseRuns(lower, 2)
        val c1 = collapseRuns(lower, 1)
        val base = when {
            c2 != lower && isDictionaryOrWhitelist(c2) -> c2
            c1 != lower && isDictionaryOrWhitelist(c1) -> c1
            else -> return null
        }
        val longRun = run {
            var runLen = 1
            var found = false
            for (i in 1 until lower.length) {
                runLen = if (lower[i] == lower[i - 1]) runLen + 1 else 1
                if (runLen >= 4) found = true
            }
            found
        }
        val expressive = longRun || base.length <= 3 || EVERYDAY_WHITELIST.contains(base)
        return base to expressive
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

    private fun findCandidates(query: String, limit: Int): List<String> =
        scoredCandidates(query).take(limit).map { it.word }

    private fun scoredCandidates(query: String): List<Candidate> {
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

        // Two-edit lookup for words of 5+ letters (one-edit lookup for shorter words is enough
        // for suggestions, and short words never auto-commit on two edits anyway).
        if (query.length >= 4) {
            for (d1 in deletes1) {
                for (j in d1.indices) {
                    val d2 = d1.removeRange(j, j + 1)
                    wordToIndex[d2]?.let { candidateIndices.add(it) }
                    if (query.length >= 5) {
                        deleteIndex[d2]?.forEach { candidateIndices.add(it) }
                    }
                }
            }
        }

        if (candidateIndices.isEmpty()) return emptyList()

        val maxEdits = if (query.length >= 5) 2 else 1
        val maxLenDiff = maxEdits
        val maxWeighted = if (query.length >= 5) 2.1 else 1.25

        val scored = ArrayList<Candidate>(candidateIndices.size)
        for (idx in candidateIndices) {
            val cand = words[idx]
            if (cand == query) continue
            if (abs(cand.length - query.length) > maxLenDiff) continue
            val edits = damerauLevenshtein(query, cand)
            if (edits > maxEdits + 1) continue
            val dist = QwertyLayout.weightedDistance(query, cand)
            if (dist > maxWeighted && edits > maxEdits) continue
            val freqBonus = ln(freqs[idx].coerceAtLeast(1L).toDouble()) * 0.085
            val score = dist + (edits - 1).coerceAtLeast(0) * 0.25 - freqBonus
            scored.add(Candidate(cand, edits, dist, score))
        }

        scored.sortBy { it.score }
        return scored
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
        private const val COMMON_RANK_LIMIT = 20000
        private const val WHITELIST_FREQ = 15_000_000L
        private const val MARGIN = 0.30
        private const val FREQUENCY_DOMINANCE = 5L
        private const val TRANSPOSITION_PREFERENCE = 0.45

        /** True when [cand] is [typed] with exactly one pair of adjacent letters swapped. */
        fun isAdjacentTransposition(typed: String, cand: String): Boolean {
            if (typed.length != cand.length || typed == cand) return false
            val diffs = typed.indices.filter { typed[it] != cand[it] }
            if (diffs.size != 2 || diffs[1] != diffs[0] + 1) return false
            val i = diffs[0]
            return typed[i] == cand[i + 1] && typed[i + 1] == cand[i]
        }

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

        /** Collapses runs of the same letter to at most [maxRun] letters. */
        fun collapseRuns(s: String, maxRun: Int): String {
            val sb = StringBuilder(s.length)
            var run = 0
            for (i in s.indices) {
                run = if (i > 0 && s[i] == s[i - 1]) run + 1 else 1
                if (run <= maxRun) sb.append(s[i])
            }
            return sb.toString()
        }

        /** Optimal-string-alignment Damerau-Levenshtein edit count (transposition counts as one edit). */
        fun damerauLevenshtein(a: String, b: String): Int {
            val m = a.length
            val n = b.length
            if (m == 0) return n
            if (n == 0) return m
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in 0..m) dp[i][0] = i
            for (j in 0..n) dp[0][j] = j
            for (i in 1..m) {
                for (j in 1..n) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var best = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        best = minOf(best, dp[i - 2][j - 2] + 1)
                    }
                    dp[i][j] = best
                }
            }
            return dp[m][n]
        }

        /**
         * True when [cand] differs from [typed] by exactly one plausible typing slip:
         * an adjacent transposition, an adjacent-key substitution, a missing letter,
         * or an extra/duplicate letter.
         */
        fun isSinglePlausibleTypo(typed: String, cand: String): Boolean {
            if (typed == cand) return false
            if (typed.length == cand.length) {
                val diffs = typed.indices.filter { typed[it] != cand[it] }
                if (diffs.size == 1) {
                    val i = diffs[0]
                    return QwertyLayout.areAdjacentKeys(typed[i], cand[i])
                }
                if (diffs.size == 2 && diffs[1] == diffs[0] + 1) {
                    val i = diffs[0]
                    return typed[i] == cand[i + 1] && typed[i + 1] == cand[i]
                }
                return false
            }
            if (abs(typed.length - cand.length) == 1) {
                val (longer, shorter) = if (typed.length > cand.length) typed to cand else cand to typed
                for (i in longer.indices) {
                    if (longer.removeRange(i, i + 1) == shorter) return true
                }
            }
            return false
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

        /**
         * Everyday texting words, interjections, slang, Disney terms and names that must never be
         * auto-replaced, even if a dictionary build happens to omit them.
         */
        val EVERYDAY_WHITELIST: Set<String> = setOf(
            "oh", "ok", "okay", "hi", "hey", "yo", "ha", "haha", "hahaha", "hahahaha", "ah", "ahh",
            "eh", "um", "umm", "uh", "uhh", "ya", "yea", "yeah", "yep", "yup", "nah", "nope", "oof",
            "hmm", "hmmm", "ugh", "meh", "aww", "awww", "ooh", "yay", "wow", "whoa", "woah", "lol",
            "lmao", "lmfao", "rofl", "omg", "idk", "idc", "tbh", "btw", "brb", "gtg", "rn", "af",
            "tho", "thru", "cuz", "bc", "pls", "plz", "thx", "ty", "tysm", "np", "gn", "gm", "gg",
            "wyd", "wya", "lmk", "smh", "fr", "ngl", "imo", "imho", "fyi", "asap", "tbd", "eta",
            "irl", "dm", "dms", "pic", "pics", "app", "apps", "wifi", "fav", "fave", "vibe", "vibes",
            "gonna", "wanna", "gotta", "kinda", "sorta", "dunno", "yall", "probs", "prob", "def",
            "wdw", "epcot", "disney", "mickey", "minnie", "goofy", "donald", "daisy", "pluto",
            "skyliner", "monorail", "titan", "sidekick", "bluebubbles", "gcam", "cody", "dan",
            // other very common short texting / everyday words
            "ur", "u", "k", "kk", "aw", "ow", "ew", "hm", "mm", "mmm", "yup", "hehe", "ikr", "ily",
            "ttyl", "nvm", "jk", "ofc", "tv", "ad", "bf", "gf", "bff", "sup", "wassup", "gotcha",
            "aight", "yikes", "oops", "duh", "huh", "phew", "shh", "psst", "xoxo", "bye", "byee",
            "heh", "eww", "yum", "yuck", "bro", "sis", "wah", "woo", "yayy", "argh", "grr", "mwah",
            "lolol", "lolz", "boo", "ps", "xo", "mwahaha", "rawr", "blah", "bleh", "pfft", "tsk",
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
            "tommorrow" to "tomorrow",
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
            "wendsday" to "Wednesday",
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
