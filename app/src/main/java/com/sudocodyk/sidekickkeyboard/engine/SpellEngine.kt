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
    val isNextWordPrediction: Boolean = false,
)

data class SuggestionPill(
    val label: String,
    val commitText: String,
    val isHighlighted: Boolean,
    val isLiteral: Boolean = false,
)

/**
 * Dictionary + iPhone-style autocorrect engine (v1.2.0).
 *
 * Autocorrect-on-Space policy:
 *  1. Words the user explicitly accepted (personal dictionary via Backspace undo or literal pill tap)
 *     are never changed.
 *  2. Unambiguous contractions (im -> I'm, dont -> don't, i -> I, ...) are applied.
 *  3. Explicit common & phonetic misspellings & run-together phrase splits.
 *  4. Known dictionary words & everyday/casual/Disney whitelist words are never changed.
 *  5. Plurals of known words (epcots, todays, disneys, mickeys, moms) are protected unless the
 *     typed token is a high-confidence adjacent-key typo of a much more common word (e.g. goos -> good).
 *  6. Bounced physical keys (thhe -> the, annd -> and, pllanning -> planning) are fixed, while
 *     expressive stretches (soooo, nooo, yaaay, heyy, yess) stay as typed.
 *  7. Context-aware noisy-channel candidate ranking using previousWord + BigramPredictor,
 *     QWERTY adjacency, transpositions, first-letter fidelity, and 2-edit support for longer
 *     words and adjacent-key 4-letter typos (gppd/giid -> good).
 *  8. 3-slot iPhone-style suggestion pills: left = quoted literal typed word, middle = highlighted
 *     pending correction, right = alternative suggestion.
 */
class SpellEngine(
    entries: List<Pair<String, Long>>,
    initialPersonalWords: Set<String> = emptySet(),
) {
    private var words: Array<String>
    private var freqs: LongArray
    private var wordToIndex: HashMap<String, Int>
    private var deleteIndex: DeleteIndex
    private val personalWords: MutableSet<String> = initialPersonalWords.map { it.lowercase() }.toMutableSet()
    private var commonRankCutoff: Int

    init {
        val sorted = entries.sortedByDescending { it.second }
        val size = sorted.size
        words = Array(size) { sorted[it].first }
        freqs = LongArray(size) { sorted[it].second }
        wordToIndex = HashMap(size * 2)

        commonRankCutoff = minOf(size, COMMON_RANK_LIMIT)

        for (idx in 0 until size) {
            wordToIndex[words[idx]] = idx
        }
        deleteIndex = DeleteIndex(words)
    }

    val dictionarySize: Int get() = words.size

    /** Install a dictionary loaded on a background thread. Keeps current personal words. */
    fun installDictionary(loaded: SpellEngine) {
        words = loaded.words
        freqs = loaded.freqs
        wordToIndex = loaded.wordToIndex
        deleteIndex = loaded.deleteIndex
        commonRankCutoff = loaded.commonRankCutoff
    }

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

    private fun rankOf(lower: String): Int =
        wordToIndex[lower] ?: if (EVERYDAY_WHITELIST.contains(lower)) 1500 else Int.MAX_VALUE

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
        previousWord: String? = null,
        bigramPredictor: BigramPredictor? = null,
    ): SuggestionResult {
        if (rawWord.isBlank()) {
            return SuggestionResult(rawWord, rawWord, false, emptyList())
        }

        val lower = rawWord.lowercase()

        // 1. Words the user explicitly accepted (personal dictionary, undo, verbatim tap) always win.
        if (isPersonalWord(lower)) {
            val alts = findCandidates(lower, limit = 2, previousWord = previousWord, bigramPredictor = bigramPredictor)
                .filterNot { it.equals(lower, ignoreCase = true) }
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
                val extra = findCandidates(lower, limit = 2, previousWord = previousWord, bigramPredictor = bigramPredictor)
                    .filterNot { it.equals(lower, true) || it.equals(contraction, true) }
                    .map { applyCasing(rawWord, it) }
                return buildPills(rawWord, cased, willCorrect, extra)
            }
        }

        if (unusualCaps) {
            val shiftFix = accidentalShiftCorrection(rawWord)
            if (shiftFix != null) {
                return buildPills(rawWord, shiftFix, autocorrectEnabled, emptyList())
            }
            return buildPillsForValid(rawWord, emptyList())
        }

        // A capitalized word after another word is usually a name (Athos, Aramis).
        // Leave it alone. Sentence-start capitals have no previous word and still correct.
        if (previousWord != null && rawWord.length >= 2 && rawWord[0].isUpperCase() && rawWord.drop(1).all { !it.isUpperCase() }) {
            return buildPillsForValid(rawWord, emptyList())
        }

        // 3a. Explicit common & phonetic misspellings & run-together phrase splits (for non-valid words).
        val override = COMMON_MISSPELLINGS[lower] ?: PHRASE_SPLITS[lower]
        if (override != null && !EVERYDAY_WHITELIST.contains(lower)) {
            val cased = applyCasing(rawWord, override)
            val extra = findCandidates(lower, limit = 2, previousWord = previousWord, bigramPredictor = bigramPredictor)
                .filterNot { it.equals(override, true) || it.equals(lower, true) }
                .map { applyCasing(rawWord, it) }
            return buildPills(rawWord, cased, autocorrectEnabled, extra)
        }

        // 3b. Ambiguous contractions (ill -> I'll, its -> it's, ...), with contextual ranking.
        val ambiguous = AMBIGUOUS_CONTRACTIONS[lower]
        if (ambiguous != null) {
            val contextual = bigramPredictor?.contextualPreference(previousWord, lower)
            val alts = mutableListOf<String>()
            if (contextual != null) {
                alts.add(applyCasing(rawWord, contextual))
            }
            val casedAmb = applyCasing(rawWord, ambiguous)
            if (alts.none { it.equals(casedAmb, true) }) {
                alts.add(casedAmb)
            }
            findPrefixCompletions(lower, limit = 1).forEach { c ->
                val cased = applyCasing(rawWord, c)
                if (alts.size < 2 && alts.none { it.equals(cased, true) }) alts.add(cased)
            }
            return buildPillsForValid(rawWord, alts)
        }

        // 4. Known valid words are never auto-replaced (contextual pair alternative shown on bar).
        if (isDictionaryOrWhitelist(lower)) {
            val contextual = bigramPredictor?.contextualPreference(previousWord, lower)
            val alts = mutableListOf<String>()
            if (contextual != null) {
                alts.add(applyCasing(rawWord, contextual))
            }
            findPrefixCompletions(lower, limit = 2).forEach { c ->
                val cased = applyCasing(rawWord, c)
                if (alts.size < 2 && alts.none { it.equals(cased, true) }) alts.add(cased)
            }
            return buildPillsForValid(rawWord, alts)
        }

        if (!lower.all { it in 'a'..'z' || it == '\'' }) {
            return buildPillsForValid(rawWord, emptyList())
        }

        if ('\'' in lower) {
            val contextual = bigramPredictor?.contextualPreference(previousWord, lower)
            if (lower == "it's" && contextual != null) {
                return buildPillsForValid(rawWord, listOf(applyCasing(rawWord, contextual)))
            }
            if (lower.endsWith("'s") && lower.length > 3 && isKnownWord(lower.dropLast(2))) {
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

        val scored = scoredCandidates(lower, previousWord, bigramPredictor, boostOmissions = rawWord.none { it.isUpperCase() })

        // 5. Plural & possessive protection: if word ends in 's' (not 'ss', len >= 4) and
        // word.dropLast(1) is a known word (epcots, todays, disneys, mickeys, moms, dans),
        // protect it — UNLESS the typed word is a 1-adjacent-key typo of a much more common word
        // (e.g. "goos" -> "good" instead of "goo's").
        if (lower.endsWith("s") && lower.length >= 4 && !lower.endsWith("ss")) {
            val stem = lower.dropLast(1)
            if (isKnownWord(stem)) {
                val topAdj = scored.firstOrNull {
                    it.edits == 1 &&
                        it.word.length == lower.length &&
                        isSinglePlausibleTypo(lower, it.word) &&
                        rankOf(it.word) < 1500 &&
                        frequencyOf(it.word) >= 25L * frequencyOf(stem).coerceAtLeast(1L)
                }
                val topOmit = if (rawWord.none { it.isUpperCase() }) scored.firstOrNull() else null
                val obviousOmission = topAdj == null && topOmit != null &&
                    topOmit.edits == 1 && topOmit.word.length == lower.length + 1 &&
                    isSinglePlausibleTypo(lower, topOmit.word) &&
                    rankOf(topOmit.word) < 2000 &&
                    frequencyOf(topOmit.word) >= 10L * frequencyOf(stem).coerceAtLeast(1L)
                if (topAdj == null && !obviousOmission) {
                    val possessive = rawWord.dropLast(1) + "'s"
                    return buildPillsForValid(rawWord, listOf(possessive))
                }
            }
        }

        // 6. Bounced physical keys & stretched/expressive spellings.
        if (lower.length > 2 && hasRepeatedRun(lower)) {
            val stretched = stretchedBase(lower)
            if (stretched != null) {
                val (base, expressive) = stretched
                if (expressive || !autocorrectEnabled) {
                    val extra = if (base != lower) listOf(applyCasing(rawWord, base)) else emptyList()
                    return buildPillsForValid(rawWord, extra)
                }
                val top = scored.firstOrNull()
                val preferTop = rawWord.none { it.isUpperCase() } && top != null &&
                    top.word != base && top.edits == 1 && top.weighted <= 0.95 &&
                    isSinglePlausibleTypo(lower, top.word) && rankOf(top.word) < 4000 &&
                    frequencyOf(top.word) >= 3L * frequencyOf(base).coerceAtLeast(1L)
                if (!preferTop) {
                    val cased = applyCasing(rawWord, base)
                    val alts = scored.filterNot { it.word.equals(base, true) }.take(2).map { applyCasing(rawWord, it.word) }
                    return buildPills(rawWord, cased, cased != rawWord, alts)
                }
            }
        }

        if (lower.length >= 5 && lower.endsWith("in") && rankOf(lower + "g") < 5000 &&
            rawWord.none { it.isUpperCase() }) {
            return buildPillsForValid(rawWord, listOf(lower + "g"))
        }

        // 7. 1-2 letter words are never hijacked on Space; suggestions may still show.
        if (lower.length <= 2) {
            val alts = scored.take(2).map { applyCasing(rawWord, it.word) }
            return buildPillsForValid(rawWord, alts)
        }

        if (scored.isNotEmpty()) {
            var best = scored.first()
            val lowercaseInput = rawWord.none { it.isUpperCase() }
            if (best.edits == 1 && !isAdjacentTransposition(lower, best.word)) {
                val transposed = scored.firstOrNull {
                    it.edits == 1 && isAdjacentTransposition(lower, it.word) && isCommonWord(it.word) &&
                        it.score - best.score <= TRANSPOSITION_PREFERENCE &&
                        (!lowercaseInput || best.word.length <= lower.length ||
                            frequencyOf(best.word) < 8L * frequencyOf(it.word).coerceAtLeast(1L))
                }
                if (transposed != null) best = transposed
            }
            // Prefer a far more common word when it is also a plausible single-key typo.
            if (lowercaseInput && best.edits == 1 && !isAdjacentTransposition(lower, best.word)) {
                val current = best
                val dominant = scored.take(8).filter {
                    it !== current && it.edits == 1 && it.weighted <= 0.95 &&
                        rankOf(it.word) < 4000 && it.word.length >= 3 &&
                        isSinglePlausibleTypo(lower, it.word) &&
                        frequencyOf(it.word) >= 8L * frequencyOf(current.word).coerceAtLeast(1L) &&
                        it.score - current.score <= 0.35
                }.maxByOrNull { frequencyOf(it.word) }
                if (dominant != null) best = dominant
            }
            val others = scored.filter { it !== best }
            val runnerUp = others.firstOrNull()
            val bestFreq = frequencyOf(best.word)
            val clearMargin = runnerUp == null ||
                runnerUp.score - best.score >= MARGIN ||
                (best.score < runnerUp.score && bestFreq >= FREQUENCY_DOMINANCE * frequencyOf(runnerUp.word).coerceAtLeast(1L)) ||
                (best.edits == 1 && isAdjacentTransposition(lower, best.word) &&
                    others.none { it.score - best.score < MARGIN && it.edits == 1 && isAdjacentTransposition(lower, it.word) }) ||
                (bigramPredictor != null && previousWord != null &&
                    bigramPredictor.bigramRank(previousWord, best.word) >= 0 &&
                    bigramPredictor.bigramRank(previousWord, runnerUp.word) < 0) ||
                (lowercaseInput && best.edits == 1 && best.weighted <= 0.95 &&
                    isSinglePlausibleTypo(lower, best.word) &&
                    rankOf(best.word) < 3000 &&
                    best.word !in setOf("fuck", "shit", "cum", "cunt", "dick", "cock", "porn", "ass", "bitch") &&
                    bestFreq >= frequencyOf(runnerUp!!.word))

            val eligible = best.word.length >= 3 && if (lower.length <= 4) {
                val singleEditOk = best.edits == 1 &&
                    isSinglePlausibleTypo(lower, best.word) &&
                    isCommonWord(best.word) &&
                    clearMargin
                val adjDoubleEditOk = lower.length == 4 &&
                    best.edits == 2 &&
                    best.word.length == 4 &&
                    best.weighted <= 1.05 &&
                    rankOf(best.word) < 2500 &&
                    clearMargin
                singleEditOk || adjDoubleEditOk
            } else {
                best.edits in 1..2 &&
                    best.weighted <= (if (best.edits == 1) 1.15 else 1.75) &&
                    (best.edits == 1 || abs(best.word.length - lower.length) <= 2) &&
                    isCommonWord(best.word) &&
                    clearMargin
            }

            if (eligible) {
                val casedTop = applyCasing(rawWord, best.word)
                val shouldAutocorrect = autocorrectEnabled && casedTop != rawWord
                val rest = others.take(2).map { applyCasing(rawWord, it.word) }
                return buildPills(rawWord, casedTop, shouldAutocorrect, rest)
            }
        }

        // Fallback for remaining lowercase everyday typos. Existing confident corrections above
        // keep their priority.
        if (lower.length >= 3 && rawWord.none { it.isUpperCase() }) {
            val ranked = ArrayList<Pair<Candidate, Double>>()
            val fallbackCandidates = if (lower.length in 4..12) {
                val expanded = scoredCandidates(lower, previousWord, bigramPredictor, boostOmissions = true, includeCombined = true)
                // Keep all original candidates, including the original scoring.
                (scored.take(24) + expanded.take(24)).distinctBy { it.word }
            } else scored.take(24)
            for (cand in fallbackCandidates) {
                val w = cand.word
                if (w.length < 3 || rankOf(w) >= 5000 || w in NO_NEW_PROFANITY) continue
                var penalty = when {
                    cand.edits == 1 && w.length == lower.length + 1 && lower.length <= 6 -> {
                        if (lower[0] == w[0]) 0.02 else 0.22
                    }
                    cand.edits == 1 && w.length + 1 == lower.length && isExtraAdjacentKey(lower, w) -> 0.0
                    cand.edits == 1 && w.length == lower.length -> {
                        val diff = lower.indices.filter { lower[it] != w[it] }
                        if (diff.size != 1) 9.0 else {
                            val i = diff[0]
                            val d = QwertyLayout.distance(lower[i], w[i])
                            val a = lower[i]
                            val b = w[i]
                            val vowelSwap = a in "aeiou" && b in "aeiou"
                            when {
                                d <= 1.55 -> 0.08
                                (d <= 2.15 || vowelSwap) && lower.length >= 4 &&
                                    (i > 0 || lower.length >= 5) -> 0.18
                                (d <= 2.15 || vowelSwap) && i > 0 && rankOf(w) < 500 -> 0.30
                                else -> 9.0
                            }
                        }
                    }
                    cand.edits == 2 && lower.length >= 4 && w.length == lower.length + 1 &&
                        cand.weighted <= 1.45 && rankOf(w) < 3000 -> 0.12
                    else -> 9.0
                }
                if (penalty < 9.0) {
                    if (rankOf(w) >= 2500) penalty += 0.12
                    ranked.add(cand to (cand.score + penalty))
                }
            }
            ranked.sortBy { it.second }
            val chosen = ranked.firstOrNull()
            if (chosen != null) {
                val c = chosen.first
                val runner = ranked.getOrNull(1)
                val top = scored.firstOrNull()
                val confident = (runner == null || runner.second - chosen.second >= 0.08 ||
                    frequencyOf(c.word) >= 3L * frequencyOf(runner.first.word).coerceAtLeast(1L))
                // Do not jump over a much better-scoring interpretation of the same typo.
                val consistent = top == null || c.score - top.score <= (if (top.word.length <= 2) 0.65 else 0.38)
                if (confident && consistent) {
                    val cased = applyCasing(rawWord, c.word)
                    return buildPills(
                        rawWord,
                        cased,
                        autocorrectEnabled && cased != rawWord,
                        scored.filter { it.word != c.word }.take(2).map { applyCasing(rawWord, it.word) },
                    )
                }
            }
        }

        // 8. Conservative general two-word split fallback for unknown words >= 6 chars
        // when no eligible single-word typo correction matched.
        val capitalized = rawWord.isNotEmpty() && rawWord[0].isUpperCase()
        if (lower.length == 5 && !capitalized) {
            val split = findTwoWordSplit(lower)
            if (split != null) {
                val parts = split.split(" ")
                if (parts.all { rankOf(it) < 700 } && scored.none { it.edits == 1 && it.weighted <= 0.95 && rankOf(it.word) < 3000 }) {
                    return buildPills(rawWord, split, autocorrectEnabled, emptyList())
                }
            }
        }
        if (lower.length >= 6 && !capitalized) {
            val split = findTwoWordSplit(lower)
            if (split != null && scored.none { it.weighted <= 1.2 }) {
                val cased = applyCasing(rawWord, split)
                val rest = scored.take(2).map { applyCasing(rawWord, it.word) }
                return buildPills(rawWord, cased, autocorrectEnabled, rest)
            }
        }

        if (scored.isEmpty()) {
            return buildPillsForValid(rawWord, emptyList())
        }
        val casedTop = applyCasing(rawWord, scored.first().word)
        val rest = scored.drop(1).take(2).map { applyCasing(rawWord, it.word) }
        return buildPills(rawWord, casedTop, false, rest)
    }


    /** THe, heLlo, hellO: one accidental Shift. Keep brands, acronyms and camel case. */
    private fun accidentalShiftCorrection(word: String): String? {
        if (word.length < 3 || !word.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        val lower = word.lowercase()
        if (lower in CAMEL_CASE_WORDS || word in CAMEL_CASE_WORDS) return null
        if (isPersonalWord(lower)) return null
        val idx = wordToIndex[lower] ?: return null
        if (idx >= 5000) return null
        val uppers = word.indices.filter { word[it].isUpperCase() }
        if (uppers.size == 2 && uppers[0] == 0 && uppers[1] == 1 && word.length >= 3) {
            // Two-letter prefixes such as PCs or IDs are excluded by the pattern below.
            return word[0] + lower.substring(1)
        }
        if (uppers.size == 1 && word.length >= 4) {
            val i = uppers[0]
            if (i >= 2) {
                // Lowercase-initial camel case usually changes case between meaningful words.
                val left = lower.substring(0, i)
                val right = lower.substring(i)
                if (left.length >= 2 && right.length >= 2 &&
                    rankOf(left) < 8000 && rankOf(right) < 8000 && i != word.length - 1
                ) return null
                return lower
            }
        }
        return null
    }

    fun isKnownPhysicalWord(word: String): Boolean {
        val lower = word.lowercase()
        if (isPersonalWord(lower)) return false
        return rankOf(lower) < 5000 && lower !in NO_NEW_PROFANITY
    }

    fun physicalJoinedWord(previous: String, current: String): String? {
        if (previous.isEmpty() || current.isEmpty()) return null
        if (!previous.all { it.isLetter() } || !current.all { it.isLetter() }) return null
        if (previous.drop(1).any { it.isUpperCase() } || current.any { it.isUpperCase() }) return null
        val left = previous.lowercase()
        val right = current.lowercase()
        if (isPersonalWord(left) || isPersonalWord(right)) return null
        val leftKnown = isKnownWord(left)
        val rightKnown = isKnownWord(right)
        if (leftKnown && rightKnown) return null
        if (left.length + right.length < 5) return null
        val joined = left + right
        if (!isKnownPhysicalWord(joined)) return null
        // A single-letter fragment is joined only to an unknown fragment.
        if ((left.length == 1 && rightKnown) || (right.length == 1 && leftKnown)) return null
        return applyCasing(previous, joined)
    }

    private fun hasRepeatedRun(lower: String): Boolean =
        lower.indices.any { i -> i > 0 && lower[i] == lower[i - 1] }

    private fun stretchedBase(lower: String): Pair<String, Boolean>? {
        val runs = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < lower.length) {
            var j = i + 1
            while (j < lower.length && lower[j] == lower[i]) j++
            val len = j - i
            if (len >= 2) runs.add(i to len)
            i = j
        }
        if (runs.isEmpty()) return null

        val candidates = LinkedHashSet<String>()
        val c2 = collapseRuns(lower, 2)
        if (c2 != lower && isDictionaryOrWhitelist(c2)) candidates.add(c2)

        for ((start, len) in runs) {
            val minus1 = lower.removeRange(start, start + 1)
            if (isDictionaryOrWhitelist(minus1)) candidates.add(minus1)
            if (len >= 3) {
                val to2 = lower.removeRange(start, start + (len - 2))
                if (isDictionaryOrWhitelist(to2)) candidates.add(to2)
                val to1 = lower.removeRange(start, start + (len - 1))
                if (isDictionaryOrWhitelist(to1)) candidates.add(to1)
            }
        }

        val bestDirect = candidates.maxByOrNull { frequencyOf(it) }
        val base = bestDirect ?: run {
            val c1 = collapseRuns(lower, 1)
            if (c1 != lower && isDictionaryOrWhitelist(c1)) c1 else return null
        }

        val maxRun = runs.maxOf { it.second }
        val hasVowelOrTrailingStretch = runs.any { (start, len) ->
            val ch = lower[start]
            ch in "aeiouy" || start + len == lower.length
        }
        val expressive = when {
            base in EXPRESSIVE_BASES || collapseRuns(base, 1) in EXPRESSIVE_BASES ->
                maxRun >= 3 || (maxRun == 2 && hasVowelOrTrailingStretch)
            maxRun >= 4 ->
                runs.any { (start, len) ->
                    len >= 4 && (lower[start] in "aeiouy" || start + len == lower.length)
                }
            else -> false
        }
        return base to expressive
    }

    private fun findTwoWordSplit(lower: String): String? {
        if (lower.length < 6) return null
        var bestSplit: String? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (i in 2..(lower.length - 2)) {
            val left = lower.substring(0, i)
            val right = lower.substring(i)
            val leftIdx = wordToIndex[left] ?: continue
            val rightIdx = wordToIndex[right] ?: continue
            val leftLimit = if (left.length == 2) SPLIT_RANK_2CHAR else SPLIT_RANK_3PLUS
            val rightLimit = if (right.length == 2) SPLIT_RANK_2CHAR else SPLIT_RANK_3PLUS
            if (leftIdx >= leftLimit || rightIdx >= rightLimit) continue
            val score = ln(freqs[leftIdx].coerceAtLeast(1L).toDouble()) +
                ln(freqs[rightIdx].coerceAtLeast(1L).toDouble())
            if (score > bestScore) {
                bestScore = score
                bestSplit = "$left $right"
            }
        }
        return bestSplit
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

    /**
     * 3-slot iPhone-style pill layout:
     * - Left: quoted literal typed word ("rawWord") — tapping keeps verbatim and learns it
     * - Middle: highlighted pending correction (committed on Space/punctuation)
     * - Right: best alternative suggestion (when available)
     */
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

    private fun findCandidates(
        query: String,
        limit: Int,
        previousWord: String? = null,
        bigramPredictor: BigramPredictor? = null,
    ): List<String> =
        scoredCandidates(query, previousWord, bigramPredictor).take(limit).map { it.word }

    private fun scoredCandidates(
        query: String,
        previousWord: String? = null,
        bigramPredictor: BigramPredictor? = null,
        boostOmissions: Boolean = true,
        includeCombined: Boolean = false,
    ): List<Candidate> {
        // The longest dictionary word is well below this limit. Avoid quadratic work on
        // unusually long identifiers.
        if (query.length > 28) return emptyList()
        val candidateIndices = HashSet<Int>(64)

        deleteIndex.addTo(query, candidateIndices)

        val deletes1 = HashSet<String>(query.length)
        if (query.length >= 2) {
            for (i in query.indices) {
                val d1 = query.removeRange(i, i + 1)
                deletes1.add(d1)
                wordToIndex[d1]?.let { candidateIndices.add(it) }
                deleteIndex.addTo(d1, candidateIndices)
            }
        }

        if (query.length >= 4) {
            for (d1 in deletes1) {
                for (j in d1.indices) {
                    val d2 = d1.removeRange(j, j + 1)
                    wordToIndex[d2]?.let { candidateIndices.add(it) }
                    deleteIndex.addTo(d2, candidateIndices)
                }
            }
            // Fast O(1) check for doubled-letter adjacent-key slips (e.g. gppd/giid -> good, lppk -> look, nwwd -> need)
            for (i in 0 until query.length - 1) {
                if (query[i] == query[i + 1]) {
                    val ch = query[i]
                    for (neighbor in 'a'..'z') {
                        if (neighbor != ch && QwertyLayout.areAdjacentKeys(ch, neighbor)) {
                            val alt = query.substring(0, i) + neighbor + neighbor + query.substring(i + 2)
                            wordToIndex[alt]?.let { candidateIndices.add(it) }
                        }
                    }
                }
            }
        }

        // Two adjacent-key substitutions in one word (sloppy / drunk typing), length >= 5.
        if (query.length in 5..24) {
            for (i in query.indices) {
                for (j in i + 1 until query.length) {
                    for (ni in 'a'..'z') {
                        if (ni == query[i] || !QwertyLayout.areAdjacentKeys(query[i], ni)) continue
                        for (nj in 'a'..'z') {
                            if (nj == query[j] || !QwertyLayout.areAdjacentKeys(query[j], nj)) continue
                            val alt = query.substring(0, i) + ni + query.substring(i + 1, j) + nj + query.substring(j + 1)
                            wordToIndex[alt]?.let { candidateIndices.add(it) }
                        }
                    }
                }
            }
        }

        // Fast transposition + 1-edit lookup for 6+ letter words (e.g. euqilment -> equipment, qysetions -> questions)
        if (query.length >= 6) {
            for (i in 0 until query.length - 1) {
                if (query[i] == query[i + 1]) continue
                val swapped = query.substring(0, i) + query[i + 1] + query[i] + query.substring(i + 2)
                wordToIndex[swapped]?.let { candidateIndices.add(it) }
                deleteIndex.addTo(swapped, candidateIndices)
                for (k in swapped.indices) {
                    val sd1 = swapped.removeRange(k, k + 1)
                    wordToIndex[sd1]?.let { candidateIndices.add(it) }
                    deleteIndex.addTo(sd1, candidateIndices)
                }
            }
        }

        // One missed letter plus one neighbouring-key slip: fix the slip, then look up
        // dictionary words that contain one additional letter.
        if (includeCombined && boostOmissions && query.length in 4..12) {
            val chars = query.toCharArray()
            val generated = HashSet<Int>()
            for (i in query.indices) {
                val original = chars[i]
                for (neighbor in QwertyLayout.nearKeys(original)) {
                    chars[i] = neighbor
                    deleteIndex.addTo(String(chars), generated)
                }
                chars[i] = original
            }
            for (idx in generated) {
                if (idx < 6000) candidateIndices.add(idx)
            }
        }

        if (candidateIndices.isEmpty()) return emptyList()

        val maxEdits = if (query.length >= 4) 2 else 1
        val maxLenDiff = if (query.length >= 5) 2 else 1
        val maxWeighted = if (query.length >= 5) 2.25 else 1.35

        val scored = ArrayList<Candidate>(candidateIndices.size)
        for (idx in candidateIndices) {
            val cand = words[idx]
            if (cand == query) continue
            if (abs(cand.length - query.length) > maxLenDiff) continue
            val edits = damerauLevenshtein(query, cand)
            if (edits > maxEdits + 1) continue
            val dist = QwertyLayout.weightedDistance(query, cand)
            if (dist > maxWeighted && edits > maxEdits) continue

            val firstCharPenalty = when {
                query[0] == cand[0] -> 0.0
                QwertyLayout.areAdjacentKeys(query[0], cand[0]) -> 0.06
                else -> 0.22
            }
            val omissionBonus = when {
                !boostOmissions || edits != 1 || query[0] != cand[0] -> 0.0
                cand.length == query.length + 1 && query.length >= 4 -> 0.18
                // Short everyday words often lose a vowel: m-n-y -> many.
                cand.length == query.length + 1 && query.length == 3 && idx < 1200 &&
                    omittedLetter(query, cand) in "aeiouy" -> 0.06
                else -> 0.0
            }
            val extraKeyBonus = if (boostOmissions && edits == 1 && query.length == cand.length + 1 &&
                isExtraAdjacentKey(query, cand)) 0.20 else 0.0
            val doubledLetterBonus = if (boostOmissions && edits == 1 && cand.length == query.length + 1 &&
                dropsDoubledLetter(query, cand)) 0.22 else 0.0
            val freqBonus = ln(freqs[idx].coerceAtLeast(1L).toDouble()) * 0.125 + omissionBonus + extraKeyBonus + doubledLetterBonus
            val contextRank = bigramPredictor?.bigramRank(previousWord, cand) ?: -1
            val contextBonus = when {
                contextRank == 0 -> 0.55
                contextRank in 1..2 -> 0.40
                contextRank >= 3 -> 0.25
                else -> 0.0
            }
            val score = dist + firstCharPenalty + (edits - 1).coerceAtLeast(0) * 0.22 - freqBonus - contextBonus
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
        private const val COMMON_RANK_LIMIT = 22000
        private const val SPLIT_RANK_2CHAR = 500
        private const val SPLIT_RANK_3PLUS = 3000
        private const val WHITELIST_FREQ = 15_000_000L
        private const val MARGIN = 0.14
        private const val FREQUENCY_DOMINANCE = 3L
        private const val TRANSPOSITION_PREFERENCE = 0.45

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

        fun collapseRuns(s: String, maxRun: Int): String {
            val sb = StringBuilder(s.length)
            var run = 0
            for (i in s.indices) {
                run = if (i > 0 && s[i] == s[i - 1]) run + 1 else 1
                if (run <= maxRun) sb.append(s[i])
            }
            return sb.toString()
        }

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

        private val CAMEL_CASE_WORDS = setOf(
            "iphone", "ipad", "ipod", "imac", "ios", "macos", "youtube", "mcdonald", "mcdonalds",
            "mcdonald's", "ebay", "paypal", "tiktok", "linkedin", "javascript", "typescript",
            "github", "gmail", "gcam", "whatsapp", "playstation", "powerpoint", "wordpress",
            "teenager", "iphones", "ipads", "mcgee", "deandre",
        )

        private val NO_NEW_PROFANITY = setOf(
            "fuck", "shit", "cum", "cunt", "dick", "cock", "porn", "ass", "bitch", "tits", "fag", "rape",
        )

        private fun omittedLetter(typed: String, cand: String): Char {
            for (i in typed.indices) if (typed[i] != cand[i]) return cand[i]
            return cand.last()
        }

        private fun dropsDoubledLetter(typed: String, cand: String): Boolean {
            var i = 0
            while (i < typed.length && typed[i] == cand[i]) i++
            if (cand.removeRange(i, i + 1) != typed) return false
            return (i > 0 && cand[i - 1] == cand[i]) || (i + 1 < cand.length && cand[i + 1] == cand[i])
        }

        private fun isExtraAdjacentKey(typed: String, cand: String): Boolean {
            if (typed.length != cand.length + 1) return false
            for (i in typed.indices) {
                if (typed.removeRange(i, i + 1) == cand) {
                    val c = typed[i]
                    if (i > 0 && QwertyLayout.areAdjacentKeys(c, typed[i - 1])) return true
                    if (i + 1 < typed.length && QwertyLayout.areAdjacentKeys(c, typed[i + 1])) return true
                } else if (i < cand.length && typed[i] != cand[i]) {
                    return false
                }
            }
            return false
        }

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

        private val EXPRESSIVE_BASES: Set<String> = setOf(
            "so", "no", "yes", "oh", "hey", "hi", "yo", "ah", "um", "uh", "aw", "ow", "ew",
            "hm", "mm", "ok", "yay", "bye", "wow", "whoa", "woah", "lol", "margs", "haha", "bro",
            "bruh", "sis", "pls", "plz", "ya", "yea", "yeah", "nah", "ugh", "oof", "hmm",
            "aww", "ooh", "boo", "woo", "shh", "grr", "mwah", "hee", "heh", "meh", "why",
            "way", "rawr", "wah",
        )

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

        val EVERYDAY_WHITELIST: Set<String> = setOf(
            "dev", "devs", "zelle",
            // Walt Disney World attractions and lands, and familiar app and casual words.
            "soarin", "soarin'", "suno", "insta", "welp", "lowkey", "fantasmic", "tiana", "tiana's", "pandora", "kilimanjaro", "kali", "tron", "slinky", "aerosmith", "remy", "remy's", "toontown", "tomorrowland", "fantasyland", "adventureland", "frontierland", "zootopia", "muppetvision", "philharmagic", "figment", "illuminations", "magicband", "magicbands", "fastpass", "peoplemover", "lightcycle", "wookiee", "chewbacca", "chewie", "mandalorian", "grogu", "ahsoka", "ronto", "batuu", "ewok", "dumbo", "cinderella", "barnstormer", "tinkerbell", "ratatouille", "gusteau", "pixar", "caballeros", "maharaja", "satuli", "zurg", "na'vi", "boma", "ohana",
            "www", "net", "edu", "gov", "html", "htm", "css", "jsx", "tsx", "json", "xml", "yaml", "yml", "webp", "svg", "apk", "mp3", "mp4", "txt", "csv", "kts", "exe", "dmg", "gmail", "icloud", "outlook", "hotmail", "protonmail", "github", "youtube", "youtu", "http", "https",
            "gif", "gifs", "png", "jpg", "jpeg", "pdf", "meme", "memes", "selfie", "selfies",
            "irl", "fomo", "dm", "dms", "pov", "iykyk", "ootd", "smh", "ikr", "tldr",
            "wanna", "gonna", "gotta", "kinda", "sorta", "outta", "lemme", "gimme", "dunno",
            "goin", "nothin", "somethin", "doin", "bein", "gettin", "comin",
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
            "spotify", "orlando", "mom", "dad",
            // v1.1.0 + v1.2.0 casual/texting words
            "prolly", "tryna", "shoulda", "coulda", "woulda", "mighta", "musta", "yknow", "gnight",
            "hbu", "highkey", "nocap", "bcuz", "thnx", "imessage", "sus", "bestie", "omfg", "wtf",
            "razr", "cmon", "becuz", "fuck", "fucked", "fucking", "shit", "damn", "bruh",
            // other very common short texting / everyday words
            "ur", "u", "k", "kk", "aw", "ow", "ew", "hm", "mm", "mmm", "hehe", "ikr", "ily",
            "ttyl", "nvm", "jk", "ofc", "tv", "ad", "bf", "gf", "bff", "sup", "wassup", "gotcha",
            "aight", "yikes", "oops", "duh", "huh", "phew", "shh", "psst", "xoxo", "bye", "byee",
            "heh", "eww", "yum", "yuck", "bro", "sis", "wah", "woo", "yayy", "argh", "grr", "mwah",
            "lolol", "lolz", "boo", "ps", "xo", "mwahaha", "rawr", "blah", "bleh", "pfft", "tsk",
        )

        val COMMON_MISSPELLINGS: Map<String, String> = mapOf(
            "tpos" to "typos",
            "juts" to "just",
            "teh" to "the",
            "hte" to "the",
            "adn" to "and",
            "abd" to "and",
            "ans" to "and",
            "rhat" to "that",
            "taht" to "that",
            "waht" to "what",
            "jsut" to "just",
            "wnat" to "want",
            "wich" to "which",
            "whre" to "where",
            "thre" to "there",
            "fomr" to "from",
            "tiem" to "time",
            "sory" to "sorry",
            "plase" to "please",
            "prtty" to "pretty",
            "happend" to "happened",
            "foward" to "forward",
            "rember" to "remember",
            "remeber" to "remember",
            "probly" to "probably",
            "probaly" to "probably",
            "tommorw" to "tomorrow",
            "disapoint" to "disappoint",
            "keybord" to "keyboard",
            "minuts" to "minutes",
            "sometims" to "sometimes",
            "qwerrty" to "qwerty",
            "definately" to "definitely",
            "definetly" to "definitely",
            "defintely" to "definitely",
            "definitly" to "definitely",
            "recieve" to "receive",
            "seperate" to "separate",
            "seperete" to "separate",
            "becuase" to "because",
            "becasue" to "because",
            "beacuse" to "because",
            "thier" to "their",
            "tommorow" to "tomorrow",
            "tommorrow" to "tomorrow",
            "tomorow" to "tomorrow",
            "freind" to "friend",
            "firend" to "friend",
            "untill" to "until",
            "accomodate" to "accommodate",
            "occured" to "occurred",
            "wierd" to "weird",
            "beleive" to "believe",
            "belive" to "believe",
            "acheive" to "achieve",
            "goverment" to "government",
            "enviroment" to "environment",
            "neccessary" to "necessary",
            "necesary" to "necessary",
            "buisness" to "business",
            "calender" to "calendar",
            "calander" to "calendar",
            "collegue" to "colleague",
            "commitee" to "committee",
            "existance" to "existence",
            "febuary" to "February",
            "wensday" to "Wednesday",
            "wendsday" to "Wednesday",
            "wednesay" to "Wednesday",
            "restaraunt" to "restaurant",
            "resturant" to "restaurant",
            "priviledge" to "privilege",
            "maintenence" to "maintenance",
            "independant" to "independent",
            "knowlege" to "knowledge",
            "occassion" to "occasion",
            "persistant" to "persistent",
            "recomend" to "recommend",
            "reccomend" to "recommend",
            "rythm" to "rhythm",
            "suprise" to "surprise",
            "surprize" to "surprise",
            "truely" to "truly",
            "vaccuum" to "vacuum",
            "alot" to "a lot",
            "fourty" to "forty",
            "realy" to "really",
            "inspite" to "in spite",
            "embarass" to "embarrass",
            "nieghbor" to "neighbor",
            "withold" to "withhold",
            "publically" to "publicly",
            "supercede" to "supersede",
            "shouldof" to "should have",
            "couldof" to "could have",
            "wouldof" to "would have",
            "scedule" to "schedule",
            "schedual" to "schedule",
            "libary" to "library",
            "diffrent" to "different",
            "diferent" to "different",
            "immediatly" to "immediately",
            "unfortunatly" to "unfortunately",
            "completly" to "completely",
            "basicaly" to "basically",
            "actualy" to "actually",
            "actully" to "actually",
            "intresting" to "interesting",
            "writting" to "writing",
            "yesteday" to "yesterday",
            "yeasterday" to "yesterday",
            "yesturday" to "yesterday",
        )

        val PHRASE_SPLITS: Map<String, String> = mapOf(
            "letme" to "let me",
            "inthe" to "in the",
            "thankyou" to "thank you",
            "onmyway" to "on my way",
            "aswell" to "as well",
            "atleast" to "at least",
            "infact" to "in fact",
            "ofcourse" to "of course",
            "eachother" to "each other",
            "infront" to "in front",
            "everytime" to "every time",
            "goodmorning" to "good morning",
            "goodnight" to "good night",
            "alot" to "a lot",
            "dontknow" to "don't know",
            "letmeknow" to "let me know",
            "haveagood" to "have a good",
            "seeyou" to "see you",
            "wantto" to "want to",
            "goingto" to "going to",
            "haveto" to "have to",
            "needto" to "need to",
            "tryingto" to "trying to",
        )
    }
}

private class DeleteIndex(private val words: Array<String>) {
    private val table: IntArray
    private val encoded: IntArray
    private val offsets: IntArray
    private val values: IntArray

    init {
        var total = 0
        for (w in words) if (w.length in 2..255) total += w.length
        var cap = 16
        while (cap < total / 2 + 16) cap = cap shl 1
        var slots = IntArray(cap)
        var keys = IntArray(maxOf(16, total / 2))
        var counts = ByteArray(keys.size)
        var size = 0

        for (idx in words.indices) {
            val w = words[idx]
            if (w.length !in 2..255) continue
            for (pos in w.indices) {
                var h = 0
                for (k in w.indices) if (k != pos) h = 31 * h + w[k].code
                if ((size + 1) * 10 >= slots.size * 7) {
                    val bigger = IntArray(slots.size * 2)
                    for (entry in 0 until size) {
                        val e = keys[entry]
                        val ew = words[e ushr 8]
                        val ep = e and 255
                        var eh = 0
                        for (k in ew.indices) if (k != ep) eh = 31 * eh + ew[k].code
                        var s = mix(eh) and (bigger.size - 1)
                        while (bigger[s] != 0) s = (s + 1) and (bigger.size - 1)
                        bigger[s] = entry + 1
                    }
                    slots = bigger
                }
                var s = mix(h) and (slots.size - 1)
                var found = -1
                while (slots[s] != 0) {
                    val entry = slots[s] - 1
                    if (sameDeletion(keys[entry], w, pos)) { found = entry; break }
                    s = (s + 1) and (slots.size - 1)
                }
                if (found < 0) {
                    if (size == keys.size) {
                        keys = keys.copyOf(keys.size * 2)
                        counts = counts.copyOf(counts.size * 2)
                    }
                    found = size++
                    keys[found] = (idx shl 8) or pos
                    slots[s] = found + 1
                }
                if (counts[found] < 14) counts[found] = (counts[found] + 1).toByte()
            }
        }

        encoded = keys.copyOf(size)
        offsets = IntArray(size + 1)
        for (i in 0 until size) offsets[i + 1] = offsets[i] + counts[i]
        values = IntArray(offsets[size])
        val cursor = offsets.copyOf(size)
        for (idx in words.indices) {
            val w = words[idx]
            if (w.length !in 2..255) continue
            for (pos in w.indices) {
                var h = 0
                for (k in w.indices) if (k != pos) h = 31 * h + w[k].code
                var s = mix(h) and (slots.size - 1)
                while (slots[s] != 0) {
                    val entry = slots[s] - 1
                    if (sameDeletion(encoded[entry], w, pos)) {
                        if (cursor[entry] < offsets[entry + 1]) values[cursor[entry]++] = idx
                        break
                    }
                    s = (s + 1) and (slots.size - 1)
                }
            }
        }

        // Keep the final hash table only as large as needed.
        var finalCap = 16
        while (finalCap * 10 < size * 13) finalCap = finalCap shl 1
        if (finalCap < slots.size) {
            val smaller = IntArray(finalCap)
            for (entry in 0 until size) {
                val e = encoded[entry]
                val ew = words[e ushr 8]
                val ep = e and 255
                var eh = 0
                for (k in ew.indices) if (k != ep) eh = 31 * eh + ew[k].code
                var s = mix(eh) and (smaller.size - 1)
                while (smaller[s] != 0) s = (s + 1) and (smaller.size - 1)
                smaller[s] = entry + 1
            }
            table = smaller
        } else {
            table = slots
        }
    }

    fun addTo(key: String, out: MutableSet<Int>) {
        var s = mix(key.hashCode()) and (table.size - 1)
        while (table[s] != 0) {
            val entry = table[s] - 1
            val e = encoded[entry]
            val w = words[e ushr 8]
            val pos = e and 255
            if (w.length - 1 == key.length) {
                var j = 0
                var equal = true
                for (k in w.indices) {
                    if (k == pos) continue
                    if (w[k] != key[j++]) { equal = false; break }
                }
                if (equal) {
                    for (v in offsets[entry] until offsets[entry + 1]) out.add(values[v])
                    return
                }
            }
            s = (s + 1) and (table.size - 1)
        }
    }

    private fun sameDeletion(e: Int, other: String, otherPos: Int): Boolean {
        val w = words[e ushr 8]
        val pos = e and 255
        if (w.length != other.length) return false
        var i = 0
        var j = 0
        while (i < w.length) {
            if (i == pos) { i++; continue }
            if (j == otherPos) j++
            if (w[i] != other[j]) return false
            i++
            j++
        }
        return true
    }

    private fun mix(h: Int): Int {
        var x = h
        x = x xor (x ushr 16)
        x *= 0x7feb352d
        x = x xor (x ushr 15)
        return x
    }
}
