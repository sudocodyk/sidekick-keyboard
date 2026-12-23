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
    private var composingWasAutoCapped: Boolean = false
    private var lastSpaceAtMs: Long = 0L
    private var lastSpaceEligibleForDoubleSpace: Boolean = false
    private var undoState: UndoState? = null
    private var currentSuggestions: SuggestionResult? = null

    val composingWord: String get() = composing.toString()

    fun resetSession(policy: InputTypeGuard.Policy) {
        inputPolicy = policy
        composing.clear()
        composingWasAutoCapped = false
        lastSpaceAtMs = 0L
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onCursorMovedExternally() {
        composing.clear()
        composingWasAutoCapped = false
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun finishComposingForExternalAction(port: TextPort) {
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            composing.clear()
            composingWasAutoCapped = false
            port.commitText(typed)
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
        if (composing.isEmpty()) {
            composingWasAutoCapped = autoCap
        }

        if (!inputPolicy.allowSuggestions) {
            port.commitText(ch.toString())
            return
        }

        composing.append(ch)
        port.setComposingText(composing.toString())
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

    fun onSpace(port: TextPort) {
        val now = clock()

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val wasAutoCapped = composingWasAutoCapped
            composing.clear()
            composingWasAutoCapped = false

            // 1. Custom text shortcuts (e.g. "omw" -> "On my way!") take priority on Space.
            val shortcutExpansion = if (inputPolicy.allowAutocorrect) {
                textShortcutStore?.lookup(typed)
            } else null
            if (shortcutExpansion != null) {
                port.commitText("$shortcutExpansion ")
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
            port.commitText("$finalWord ")

            if (useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = " ",
                )
            } else {
                undoState = null
                // Auto-learn unknown words typed as-is 3 times.
                if (inputPolicy.allowSuggestions && !spellEngine.isKnownWord(typed)) {
                    val promoted = personalDictionary?.recordTypedUnknown(typed, wasAutoCapitalized = wasAutoCapped)
                    if (personalDictionary != null) onAutoLearnStateChanged()
                    if (promoted != null) {
                        spellEngine.addPersonalWord(promoted)
                        onLearnPersonalWord(promoted)
                    }
                }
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
                    spellEngine.addPersonalWord(undo.originalTyped)
                    personalDictionary?.clearCandidate(undo.originalTyped)
                    onLearnPersonalWord(undo.originalTyped)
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
                composingWasAutoCapped = false
                port.commitText("")
                currentSuggestions = null
                onSuggestionsChanged(null)
            } else {
                port.setComposingText(composing.toString())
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
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed, port)
            val isAutoCommitPunct = ch in AUTO_COMMIT_PUNCTUATION
            val useAutocorrect = isAutoCommitPunct &&
                settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
            composingWasAutoCapped = false
            port.commitText("$finalWord$ch")
            currentSuggestions = null
            onSuggestionsChanged(null)

            if (useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = ch.toString(),
                )
            }
            return
        }

        // Smart punctuation spacing: typing , . ? ! ; : right after "word " snaps it to "word,".
        // Never strip after double-space-period or when punctuation already precedes the space.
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
            port.commitText(finalWord)
        }
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onPickSuggestion(port: TextPort, pill: SuggestionPill) {
        val typed = composing.toString()
        composing.clear()
        composingWasAutoCapped = false
        port.commitText("${pill.commitText} ")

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
            port.commitText(typed)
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
            // Strip trailing closing quotes/brackets: `"hi." Then`, `(ok!) Then`, `"really?" Yes`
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
        // If there is sentence-ending punctuation right before the space, there is no prior word in this clause.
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
