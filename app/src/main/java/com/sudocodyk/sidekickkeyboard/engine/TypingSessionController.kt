package com.sudocodyk.sidekickkeyboard.engine

interface TextPort {
    fun getTextBeforeCursor(n: Int): CharSequence
    fun setComposingText(text: CharSequence)
    fun commitText(text: CharSequence)
    fun finishComposingText()
    fun deleteSurroundingText(beforeLength: Int, afterLength: Int)
}

sealed interface UndoState {
    data object DoubleSpacePeriod : UndoState
    data class SmartPunctuation(val punct: Char) : UndoState
    data class TextShortcut(
        val originalTyped: String,
        val expansion: String,
        val trailing: String,
    ) : UndoState
    data class Autocorrect(
        val originalTyped: String,
        val committedWord: String,
        val trailing: String,
    ) : UndoState
}

class TypingSessionController(
    private val spellEngine: SpellEngine,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onLearnPersonalWord: (String) -> Unit = {},
    private val onSuggestionsChanged: (SuggestionResult?) -> Unit = {},
    private val bigramPredictor: BigramPredictor? = null,
    private val personalDictionary: PersonalDictionary? = null,
    private val textShortcutStore: TextShortcutStore? = null,
    private val onAutoLearnStateChanged: () -> Unit = {},
) {
    var settings: KeyboardSettings = KeyboardSettings()
    var inputPolicy: InputTypeGuard.Policy = InputTypeGuard.Policy(
        allowAutocorrect = true,
        allowAutoCap = true,
        allowDoubleSpacePeriod = true,
        allowSuggestions = true,
        autoCapMode = InputTypeGuard.AutoCapMode.SENTENCES,
    )

    private val composing = StringBuilder()
    private var editorComposingActive: Boolean = false
    private var composingWasAutoCapped: Boolean = false
    private var lastSpaceAtMs: Long = 0L
    private var lastSpaceEligibleForDoubleSpace: Boolean = false
    private var undoState: UndoState? = null
    private var currentSuggestions: SuggestionResult? = null

    val composingWord: String get() = composing.toString()
    val isEditorComposingActive: Boolean get() = editorComposingActive

    fun resetSession(policy: InputTypeGuard.Policy) {
        inputPolicy = policy
        composing.clear()
        editorComposingActive = false
        composingWasAutoCapped = false
        lastSpaceAtMs = 0L
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onCursorMovedExternally() {
        composing.clear()
        editorComposingActive = false
        composingWasAutoCapped = false
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    /**
     * Handles Android's InputMethodService.onUpdateSelection safely across EditText, Flutter
     * (BlueBubbles), Jetpack Compose, React Native, and WebView editors.
     *
     * Many modern editors emit candidatesStart=-1, candidatesEnd=-1 (dropping the composing span)
     * or lag by one character during fast physical QWERTY typing. Instead of blindly wiping
     * [composing], we verify whether the text before cursor still ends with [composing] and
     * seamlessly fall back to non-composing replacement if the editor dropped the span.
     *
     * @return true if an actual external cursor move occurred and composing was cleared.
     */
    fun onSelectionChanged(
        port: TextPort,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ): Boolean {
        if (composing.isEmpty()) return false

        // User selected a range of text -> external action.
        if (newSelStart != newSelEnd) {
            onCursorMovedExternally()
            return true
        }

        val current = composing.toString()

        // Editor reports an active composing span.
        if (candidatesStart >= 0 && candidatesEnd >= 0) {
            if (newSelStart == candidatesEnd) {
                editorComposingActive = true
                return false
            }
            val before = port.getTextBeforeCursor(current.length + 1).toString()
            if (before.endsWith(current) || (current.length > 1 && before.endsWith(current.dropLast(1)))) {
                return false
            }
            onCursorMovedExternally()
            return true
        }

        // Editor reported candidatesStart=-1, candidatesEnd=-1 (dropped composing span or doesn't report it).
        val before = port.getTextBeforeCursor(current.length + 1).toString()
        if (before.endsWith(current)) {
            editorComposingActive = false
            return false
        }
        if (current.length > 1 && before.endsWith(current.dropLast(1))) {
            editorComposingActive = false
            return false
        }
        // Broken/null getTextBeforeCursor while cursor simply advanced by 0 or 1 char during typing.
        if (before.isEmpty() && newSelStart > 0 && (newSelStart == oldSelStart || newSelStart == oldSelStart + 1)) {
            editorComposingActive = false
            return false
        }

        onCursorMovedExternally()
        return true
    }

    fun finishComposingForExternalAction(port: TextPort) {
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val hadSpan = editorComposingActive
            composing.clear()
            editorComposingActive = false
            composingWasAutoCapped = false
            if (hadSpan) {
                port.commitText(typed)
            } else {
                port.finishComposingText()
            }
        } else {
            port.finishComposingText()
        }
        lastSpaceAtMs = 0L
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onWordChar(port: TextPort, rawChar: Char, shiftHeld: Boolean) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false

        val autoCap = shouldAutoCapChar(port, rawChar, shiftHeld)
        val ch = if (autoCap) rawChar.uppercaseChar() else rawChar
        val startingWord = composing.isEmpty()
        if (startingWord) {
            composingWasAutoCapped = autoCap
        }

        if (!inputPolicy.allowSuggestions) {
            port.commitText(ch.toString())
            return
        }

        composing.append(ch)
        if (startingWord || editorComposingActive) {
            editorComposingActive = true
            port.setComposingText(composing.toString())
        } else {
            // Editor dropped composing span (e.g. Flutter/Compose); append without duplicating.
            port.commitText(ch.toString())
        }
        refreshSuggestions(port)
    }

    private fun shouldAutoCapChar(port: TextPort, rawChar: Char, shiftHeld: Boolean): Boolean {
        if (!rawChar.isLetter() || shiftHeld) return false
        if (!settings.autoCapitalize || !inputPolicy.allowAutoCap) return false
        return when (inputPolicy.autoCapMode) {
            InputTypeGuard.AutoCapMode.NONE -> false
            InputTypeGuard.AutoCapMode.CHARACTERS -> true
            InputTypeGuard.AutoCapMode.WORDS -> composing.isEmpty()
            InputTypeGuard.AutoCapMode.SENTENCES -> composing.isEmpty() && shouldAutoCapitalize(port)
        }
    }

    private fun commitReplacement(port: TextPort, typed: String, replacement: String) {
        val hadSpan = editorComposingActive
        editorComposingActive = false
        if (hadSpan) {
            port.commitText(replacement)
        } else if (replacement.startsWith(typed)) {
            val suffix = replacement.substring(typed.length)
            if (suffix.isNotEmpty()) port.commitText(suffix)
        } else {
            if (typed.isNotEmpty()) port.deleteSurroundingText(typed.length, 0)
            port.commitText(replacement)
        }
    }

    private fun maybeApplyContextPhraseFix(
        port: TextPort,
        prevWord: String?,
        finalWord: String,
        trailing: String,
    ): UndoState.Autocorrect? {
        if (prevWord.isNullOrEmpty() || !settings.autocorrectOnSpace || !inputPolicy.allowAutocorrect) return null
        val replacementPrev = CONTEXT_PHRASE_FIXES[prevWord.lowercase() to finalWord.lowercase()] ?: return null
        val fixedPrev = SpellEngine.applyCasing(prevWord, replacementPrev)
        if (fixedPrev == prevWord) return null
        val oldPhrase = "$prevWord $finalWord$trailing"
        val before = port.getTextBeforeCursor(oldPhrase.length).toString()
        if (before != oldPhrase) return null
        val newPhrase = "$fixedPrev $finalWord$trailing"
        port.deleteSurroundingText(oldPhrase.length, 0)
        port.commitText(newPhrase)
        return UndoState.Autocorrect(
            originalTyped = "$prevWord $finalWord",
            committedWord = "$fixedPrev $finalWord",
            trailing = trailing,
        )
    }

    fun onSpace(port: TextPort) {
        val now = clock()

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val prevWord = extractPreviousWord(port, composingLength = typed.length)
            composing.clear()
            composingWasAutoCapped = false

            // 1. Custom text shortcuts (e.g. "omw" -> "On my way!") take priority on Space.
            val shortcutExpansion = if (inputPolicy.allowAutocorrect) {
                textShortcutStore?.lookup(typed)
            } else null
            if (shortcutExpansion != null) {
                commitReplacement(port, typed, "$shortcutExpansion ")
                undoState = UndoState.TextShortcut(
                    originalTyped = typed,
                    expansion = shortcutExpansion,
                    trailing = " ",
                )
                lastSpaceAtMs = now
                lastSpaceEligibleForDoubleSpace = shortcutExpansion.isNotEmpty() &&
                    isDoubleSpacePrecedingChar(shortcutExpansion.last())
                emitNextWordPredictions(port, lastTokenOf(shortcutExpansion))
                return
            }

            // 2. Standard autocorrect / verbatim commit.
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed, port)
            val useAutocorrect = settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            commitReplacement(port, typed, "$finalWord ")

            if (useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = " ",
                )
            } else {
                // Check retroactive 2-word context phrase fixes (e.g. "lighting lanes" -> "lightning lanes").
                undoState = maybeApplyContextPhraseFix(port, prevWord, finalWord, " ")
            }

            lastSpaceAtMs = now
            lastSpaceEligibleForDoubleSpace = finalWord.isNotEmpty() && isDoubleSpacePrecedingChar(finalWord.last())
            emitNextWordPredictions(port, lastTokenOf(finalWord))
            return
        }

        if (
            settings.doubleSpacePeriod &&
            inputPolicy.allowDoubleSpacePeriod &&
            lastSpaceEligibleForDoubleSpace &&
            (now - lastSpaceAtMs) in 0..DOUBLE_SPACE_WINDOW_MS
        ) {
            val before = port.getTextBeforeCursor(2).toString()
            if (before.length == 2 && before[1] == ' ' && isDoubleSpacePrecedingChar(before[0])) {
                port.deleteSurroundingText(1, 0)
                port.commitText(". ")
                lastSpaceEligibleForDoubleSpace = false
                lastSpaceAtMs = 0L
                undoState = UndoState.DoubleSpacePeriod
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
        }

        val before = port.getTextBeforeCursor(1).toString()
        port.commitText(" ")
        undoState = null
        lastSpaceAtMs = now
        lastSpaceEligibleForDoubleSpace = before.length == 1 && isDoubleSpacePrecedingChar(before[0])
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onBackspace(port: TextPort): Boolean {
        lastSpaceEligibleForDoubleSpace = false

        when (val undo = undoState) {
            UndoState.DoubleSpacePeriod -> {
                undoState = null
                val before = port.getTextBeforeCursor(2).toString()
                if (before == ". ") {
                    port.deleteSurroundingText(2, 0)
                    port.commitText(" ")
                    return true
                }
            }
            is UndoState.SmartPunctuation -> {
                undoState = null
                val before = port.getTextBeforeCursor(1).toString()
                if (before == undo.punct.toString()) {
                    port.deleteSurroundingText(1, 0)
                    port.commitText(" ")
                    return true
                }
            }
            is UndoState.TextShortcut -> {
                undoState = null
                val expected = undo.expansion + undo.trailing
                val before = port.getTextBeforeCursor(expected.length).toString()
                if (before == expected) {
                    port.deleteSurroundingText(expected.length, 0)
                    port.commitText(undo.originalTyped + undo.trailing)
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return true
                }
            }
            is UndoState.Autocorrect -> {
                undoState = null
                val expected = undo.committedWord + undo.trailing
                val before = port.getTextBeforeCursor(expected.length).toString()
                if (before == expected) {
                    port.deleteSurroundingText(expected.length, 0)
                    port.commitText(undo.originalTyped + undo.trailing)
                    // Learn ONLY single-word deliberate rejections.
                    if (' ' !in undo.originalTyped) {
                        spellEngine.addPersonalWord(undo.originalTyped)
                        personalDictionary?.clearCandidate(undo.originalTyped)
                        onLearnPersonalWord(undo.originalTyped)
                    }
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return true
                }
            }
            null -> Unit
        }

        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            if (composing.isEmpty()) {
                val hadSpan = editorComposingActive
                editorComposingActive = false
                composingWasAutoCapped = false
                if (hadSpan) {
                    port.commitText("")
                } else {
                    port.deleteSurroundingText(1, 0)
                }
                currentSuggestions = null
                onSuggestionsChanged(null)
            } else {
                if (editorComposingActive) {
                    port.setComposingText(composing.toString())
                } else {
                    port.deleteSurroundingText(1, 0)
                }
                refreshSuggestions(port)
            }
            return true
        }

        if (currentSuggestions?.isNextWordPrediction == true) {
            currentSuggestions = null
            onSuggestionsChanged(null)
        }
        return false
    }

    fun onPunctuationOrSymbol(port: TextPort, ch: Char) {
        val prevUndo = undoState
        undoState = null
        lastSpaceEligibleForDoubleSpace = false

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val prevWord = extractPreviousWord(port, composingLength = typed.length)
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed, port)
            val isAutoCommitPunct = ch in AUTO_COMMIT_PUNCTUATION
            val useAutocorrect = isAutoCommitPunct &&
                settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
            composingWasAutoCapped = false
            commitReplacement(port, typed, "$finalWord$ch")
            currentSuggestions = null
            onSuggestionsChanged(null)

            if (useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = ch.toString(),
                )
            } else if (isAutoCommitPunct) {
                undoState = maybeApplyContextPhraseFix(port, prevWord, finalWord, ch.toString())
            }
            return
        }

        // Smart punctuation spacing: typing , . ? ! ; : right after "word " snaps it to "word,".
        if (
            ch in AUTO_COMMIT_PUNCTUATION &&
            prevUndo != UndoState.DoubleSpacePeriod
        ) {
            val before = port.getTextBeforeCursor(2).toString()
            if (before.length == 2 && before[1] == ' ' && isSmartPunctPrecedingChar(before[0])) {
                port.deleteSurroundingText(1, 0)
                port.commitText(ch.toString())
                undoState = UndoState.SmartPunctuation(ch)
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
        }

        port.commitText(ch.toString())
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onEnterBeforeDefault(port: TextPort) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed, port)
            val useAutocorrect = settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect
            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
            composingWasAutoCapped = false
            commitReplacement(port, typed, finalWord)
        }
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onPickSuggestion(port: TextPort, pill: SuggestionPill) {
        val typed = composing.toString()
        composing.clear()
        composingWasAutoCapped = false
        commitReplacement(port, typed, "${pill.commitText} ")

        // Deliberate rejection of autocorrect by tapping the quoted literal word -> learn it.
        if (pill.isLiteral && typed.isNotEmpty() && !spellEngine.isKnownWord(typed)) {
            spellEngine.addPersonalWord(typed)
            personalDictionary?.clearCandidate(typed)
            onLearnPersonalWord(typed)
        }

        undoState = null
        lastSpaceAtMs = clock()
        lastSpaceEligibleForDoubleSpace = pill.commitText.isNotEmpty() &&
            isDoubleSpacePrecedingChar(pill.commitText.last())
        emitNextWordPredictions(port, lastTokenOf(pill.commitText))
    }

    fun onInsertBarText(port: TextPort, text: String) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            composing.clear()
            composingWasAutoCapped = false
            commitReplacement(port, typed, typed)
        }
        currentSuggestions = null
        onSuggestionsChanged(null)
        port.commitText(text)
    }

    fun shouldAutoCapitalize(port: TextPort): Boolean {
        val before = port.getTextBeforeCursor(64).toString()
        if (before.isEmpty()) return true
        if (before.endsWith("\n")) return true
        val trimmedEnd = before.trimEnd(' ', '\t')
        if (trimmedEnd.isEmpty()) return true
        if (trimmedEnd.length < before.length) {
            val core = trimmedEnd.trimEnd('"', '\'', '\u201D', '\u2019', ')', ']', '\u00BB')
            if (core.isEmpty()) return false
            val last = core.last()
            if (last == '!' || last == '?') return true
            if (last == '.') {
                val wordBeforeDot = extractWordBeforeIndex(core, core.length - 1)
                if (wordBeforeDot.lowercase() in ABBREVIATIONS) return false
                return true
            }
        }
        return false
    }

    private fun emitNextWordPredictions(port: TextPort, lastWord: String) {
        val predictor = bigramPredictor
        if (!inputPolicy.allowSuggestions || predictor == null || lastWord.isEmpty()) {
            currentSuggestions = null
            onSuggestionsChanged(null)
            return
        }
        val capFirst = settings.autoCapitalize && inputPolicy.allowAutoCap && when (inputPolicy.autoCapMode) {
            InputTypeGuard.AutoCapMode.CHARACTERS -> true
            InputTypeGuard.AutoCapMode.WORDS -> true
            InputTypeGuard.AutoCapMode.SENTENCES -> shouldAutoCapitalize(port)
            InputTypeGuard.AutoCapMode.NONE -> false
        }
        val preds = predictor.predictNext(lastWord, limit = 3, capitalizeFirst = capFirst)
        if (preds.isEmpty()) {
            currentSuggestions = null
            onSuggestionsChanged(null)
            return
        }
        val pills = preds.map { word ->
            SuggestionPill(label = word, commitText = word, isHighlighted = false)
        }
        currentSuggestions = SuggestionResult(
            asTyped = "",
            primary = "",
            willAutocorrect = false,
            pills = pills,
            isNextWordPrediction = true,
        )
        onSuggestionsChanged(currentSuggestions)
    }

    private fun refreshSuggestions(port: TextPort) {
        val word = composing.toString()
        currentSuggestions = if (word.isEmpty()) null else evaluateSuggestions(word, port)
        onSuggestionsChanged(currentSuggestions)
    }

    private fun evaluateSuggestions(word: String, port: TextPort): SuggestionResult {
        if (inputPolicy.allowAutocorrect) {
            val shortcut = textShortcutStore?.lookup(word)
            if (shortcut != null) {
                return SuggestionResult(
                    asTyped = word,
                    primary = shortcut,
                    willAutocorrect = true,
                    pills = listOf(
                        SuggestionPill(label = "\"$word\"", commitText = word, isHighlighted = false, isLiteral = true),
                        SuggestionPill(label = shortcut, commitText = shortcut, isHighlighted = true),
                    ),
                )
            }
        }
        val prevWord = extractPreviousWord(port, composingLength = word.length)
        return spellEngine.suggest(
            rawWord = word,
            autocorrectEnabled = settings.autocorrectOnSpace && inputPolicy.allowAutocorrect,
            smartContractionsEnabled = settings.smartContractions && inputPolicy.allowAutocorrect,
            previousWord = prevWord,
            bigramPredictor = bigramPredictor,
        )
    }

    private fun extractPreviousWord(port: TextPort, composingLength: Int): String? {
        val before = port.getTextBeforeCursor(composingLength + 48).toString()
        val prefix = if (before.length >= composingLength) {
            before.substring(0, before.length - composingLength)
        } else ""
        val trimmed = prefix.trimEnd(' ', '\t')
        if (trimmed.isEmpty()) return null
        val last = trimmed.last()
        if (last == '.' || last == '!' || last == '?' || last == '\n') return null
        val token = extractWordBeforeIndex(trimmed, trimmed.length)
        return token.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DOUBLE_SPACE_WINDOW_MS = 650L
        private val AUTO_COMMIT_PUNCTUATION = setOf('.', ',', '!', '?', ';', ':')

        private val ABBREVIATIONS = setOf(
            "mr", "mrs", "ms", "dr", "jr", "sr", "etc", "vs", "st", "ave", "approx",
            "prof", "inc", "ltd", "co", "no", "fig", "dept", "est", "min", "max", "misc",
        )

        /**
         * High-confidence retroactive 2-word context fixes where the first word is a valid
         * dictionary word on its own, but unmistakable once the second word is typed.
         */
        private val CONTEXT_PHRASE_FIXES: Map<Pair<String, String>, String> = mapOf(
            ("lighting" to "lanes") to "lightning",
            ("lighting" to "lane") to "lightning",
            ("lighting" to "bolt") to "lightning",
            ("lighting" to "bolts") to "lightning",
            ("lighting" to "strike") to "lightning",
            ("lighting" to "strikes") to "lightning",
        )

        fun isDoubleSpacePrecedingChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == ')' || c == '"' || c == '\'' || c == '\u201D' || c == '\u2019' || c == ']'

        fun isSmartPunctPrecedingChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == ')' || c == '"' || c == '\'' || c == '\u201D' || c == '\u2019' || c == ']'

        private fun lastTokenOf(phrase: String): String {
            val cleaned = phrase.trim().trimEnd('.', ',', '!', '?', ';', ':')
            val space = cleaned.lastIndexOf(' ')
            return if (space >= 0) cleaned.substring(space + 1) else cleaned
        }

        private fun extractWordBeforeIndex(text: String, endExclusive: Int): String {
            var start = endExclusive
            while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '\'')) {
                start--
            }
            return text.substring(start, endExclusive)
        }
    }
}
