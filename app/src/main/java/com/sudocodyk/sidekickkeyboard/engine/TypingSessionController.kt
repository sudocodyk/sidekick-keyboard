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
) {
    var settings: KeyboardSettings = KeyboardSettings()
    var inputPolicy: InputTypeGuard.Policy = InputTypeGuard.Policy(
        allowAutocorrect = true,
        allowAutoCap = true,
        allowDoubleSpacePeriod = true,
        allowSuggestions = true,
    )

    private val composing = StringBuilder()
    private var lastSpaceAtMs: Long = 0L
    private var lastSpaceEligibleForDoubleSpace: Boolean = false
    private var undoState: UndoState? = null
    private var currentSuggestions: SuggestionResult? = null

    val composingWord: String get() = composing.toString()

    fun resetSession(policy: InputTypeGuard.Policy) {
        inputPolicy = policy
        composing.clear()
        lastSpaceAtMs = 0L
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onCursorMovedExternally() {
        composing.clear()
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    /**
     * Called before clipboard/edit actions (copy, cut, paste, select all, undo) and after pasting:
     * commits any in-progress composing word exactly as typed and clears double-space and
     * autocorrect-undo state so the next keystroke behaves normally.
     */
    fun finishComposingForExternalAction(port: TextPort) {
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            composing.clear()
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

        val ch = if (
            composing.isEmpty() &&
            rawChar.isLetter() &&
            !shiftHeld &&
            settings.autoCapitalize &&
            inputPolicy.allowAutoCap &&
            shouldAutoCapitalize(port)
        ) {
            rawChar.uppercaseChar()
        } else {
            rawChar
        }

        if (!inputPolicy.allowSuggestions) {
            port.commitText(ch.toString())
            return
        }

        composing.append(ch)
        port.setComposingText(composing.toString())
        refreshSuggestions()
    }

    fun onSpace(port: TextPort) {
        val now = clock()

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed)
            val useAutocorrect = settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
            port.commitText("$finalWord ")
            currentSuggestions = null
            onSuggestionsChanged(null)

            undoState = if (useAutocorrect && finalWord != typed) {
                UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = " ",
                )
            } else {
                null
            }

            lastSpaceAtMs = now
            lastSpaceEligibleForDoubleSpace = finalWord.isNotEmpty() && isDoubleSpacePrecedingChar(finalWord.last())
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
                return
            }
        }

        val before = port.getTextBeforeCursor(1).toString()
        port.commitText(" ")
        undoState = null
        lastSpaceAtMs = now
        lastSpaceEligibleForDoubleSpace = before.length == 1 && isDoubleSpacePrecedingChar(before[0])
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
            is UndoState.Autocorrect -> {
                undoState = null
                val expected = undo.committedWord + undo.trailing
                val before = port.getTextBeforeCursor(expected.length).toString()
                if (before == expected) {
                    port.deleteSurroundingText(expected.length, 0)
                    port.commitText(undo.originalTyped + undo.trailing)
                    spellEngine.addPersonalWord(undo.originalTyped)
                    onLearnPersonalWord(undo.originalTyped)
                    return true
                }
            }
            null -> Unit
        }

        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            if (composing.isEmpty()) {
                port.commitText("")
                currentSuggestions = null
                onSuggestionsChanged(null)
            } else {
                port.setComposingText(composing.toString())
                refreshSuggestions()
            }
            return true
        }

        return false
    }

    fun onPunctuationOrSymbol(port: TextPort, ch: Char) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed)
            val isAutoCommitPunct = ch in AUTO_COMMIT_PUNCTUATION
            val useAutocorrect = isAutoCommitPunct &&
                settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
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

        port.commitText(ch.toString())
    }

    fun onEnterBeforeDefault(port: TextPort) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed)
            val useAutocorrect = settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect
            val finalWord = if (useAutocorrect) suggestion.primary else typed
            composing.clear()
            port.commitText(finalWord)
            currentSuggestions = null
            onSuggestionsChanged(null)
        }
    }

    fun onPickSuggestion(port: TextPort, pill: SuggestionPill) {
        val typed = composing.toString()
        composing.clear()
        port.commitText("${pill.commitText} ")
        currentSuggestions = null
        onSuggestionsChanged(null)

        if (pill.isLiteral && typed.isNotEmpty() && !spellEngine.isKnownWord(typed)) {
            spellEngine.addPersonalWord(typed)
            onLearnPersonalWord(typed)
        }

        undoState = null
        lastSpaceAtMs = clock()
        lastSpaceEligibleForDoubleSpace = pill.commitText.isNotEmpty() &&
            isDoubleSpacePrecedingChar(pill.commitText.last())
    }

    fun onInsertBarText(port: TextPort, text: String) {
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            composing.clear()
            port.commitText(typed)
            currentSuggestions = null
            onSuggestionsChanged(null)
        }
        port.commitText(text)
    }

    fun shouldAutoCapitalize(port: TextPort): Boolean {
        val before = port.getTextBeforeCursor(64).toString()
        if (before.isEmpty()) return true
        if (before.endsWith("\n")) return true
        val trimmedEnd = before.trimEnd(' ', '\t')
        if (trimmedEnd.isEmpty()) return true
        if (trimmedEnd.length < before.length) {
            val last = trimmedEnd.last()
            if (last == '.' || last == '!' || last == '?') return true
        }
        return false
    }

    private fun refreshSuggestions() {
        val word = composing.toString()
        currentSuggestions = if (word.isEmpty()) null else evaluateSuggestions(word)
        onSuggestionsChanged(currentSuggestions)
    }

    private fun evaluateSuggestions(word: String): SuggestionResult =
        spellEngine.suggest(
            rawWord = word,
            autocorrectEnabled = settings.autocorrectOnSpace && inputPolicy.allowAutocorrect,
            smartContractionsEnabled = settings.smartContractions && inputPolicy.allowAutocorrect,
        )

    companion object {
        const val DOUBLE_SPACE_WINDOW_MS = 650L
        private val AUTO_COMMIT_PUNCTUATION = setOf('.', ',', '!', '?', ';', ':')

        fun isDoubleSpacePrecedingChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == ')' || c == '"' || c == '\'' || c == '”' || c == '’' || c == ']'
    }
}
