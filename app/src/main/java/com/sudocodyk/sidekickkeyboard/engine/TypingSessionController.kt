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
    private var dictionaryReady: Boolean = true

    fun setDictionaryLoading() {
        dictionaryReady = false
    }

    fun onDictionaryLoaded(port: TextPort?) {
        dictionaryReady = true
        if (composing.isNotEmpty() && port != null) refreshSuggestions(port)
    }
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

    /** A period or colon may end a sentence or continue a domain, path, email or filename. */
    private data class PendingBoundary(
        val typed: String,
        val autoCapped: Boolean,
        val delimiter: String,
        val replacement: String?,
        val isShortcut: Boolean,
        val prevWord: String?,
        val correction: UndoState? = null,
    ) {
        val originalText: String get() = when (val c = correction) {
            is UndoState.Autocorrect -> c.originalTyped + delimiter
            is UndoState.TextShortcut -> c.originalTyped + delimiter
            else -> typed + delimiter
        }
        val text: String get() = when (val c = correction) {
            is UndoState.Autocorrect -> c.committedWord + delimiter
            is UndoState.TextShortcut -> c.expansion + delimiter
            else -> typed + delimiter
        }
    }

    private data class PendingSnap(val punct: Char, val expected: String)

    private var pendingBoundary: PendingBoundary? = null
    private var pendingSnap: PendingSnap? = null
    private var trackedStructured = false

    private data class AltSlip(val actual: String, val intended: String)
    private var altSlip: AltSlip? = null
    private var previousFragmentOriginal: String? = null
    private var previousFragmentCommitted: String? = null

    /** Alt symbols use the physical letter key reported by the router. */
    fun onAltSymbol(port: TextPort, ch: Char, letter: Char) {
        val prefix = composing.toString()
        val canTrack = !isRawInput && dictionaryReady && inputPolicy.allowAutocorrect &&
            settings.autocorrectOnSpace && prefix.length >= 2 &&
            prefix.all { it.isLetter() } && altSlip == null &&
            (ch.isDigit() || ch in ALT_SLIP_SYMBOLS) && !isStructuredToken(port, prefix)
        onPunctuationOrSymbol(port, ch)
        if (canTrack) {
            altSlip = AltSlip(prefix + ch, prefix + letter.lowercaseChar())
        }
    }

    private fun applyAltSlip(port: TextPort): UndoState.Autocorrect? {
        val slip = altSlip
        altSlip = null
        if (slip == null || !dictionaryReady || !inputPolicy.allowAutocorrect || !settings.autocorrectOnSpace) return null
        val wanted = slip.intended
        val separator = slip.actual.indexOfFirst { !it.isLetter() }
        if (separator < 2 || slip.actual.length - separator - 1 < 2) return null
        if (slip.actual.drop(1).any { it.isUpperCase() }) return null
        if (spellEngine.isPersonalWord(wanted.lowercase()) || !spellEngine.isKnownPhysicalWord(wanted)) return null
        // Any preceding part of the same whitespace-delimited token means this may be a
        // link, email, path, handle or identifier.
        val before = port.getTextBeforeCursor(slip.actual.length + 1).toString()
        if (before.length > slip.actual.length) {
            val preceding = before[0]
            if (!preceding.isWhitespace() && preceding !in "([{\"'") return null
        }
        if (!replaceVerified(port, slip.actual, wanted)) return null
        return UndoState.Autocorrect(slip.actual, wanted, "")
    }
    private val localText = StringBuilder()

    private val isRawInput: Boolean
        get() = !inputPolicy.allowAutocorrect && !inputPolicy.allowAutoCap &&
            !inputPolicy.allowDoubleSpacePeriod && !inputPolicy.allowSuggestions

    private fun clearPending() {
        pendingBoundary = null
        pendingSnap = null
    }

    private fun trackLocal(text: String) {
        localText.append(text)
        if (localText.length > 128) localText.delete(0, localText.length - 128)
    }

    private fun clearRawState() {
        clearPending()
        composing.clear()
        composingWasAutoCapped = false
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        trackedStructured = false
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    val composingWord: String get() = composing.toString()
    val isEditorComposingActive: Boolean get() = editorComposingActive

    fun resetSession(policy: InputTypeGuard.Policy) {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        inputPolicy = policy
        clearPending()
        trackedStructured = false
        localText.clear()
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
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        clearPending()
        trackedStructured = false
        composing.clear()
        editorComposingActive = false
        composingWasAutoCapped = false
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    /**
     * Handles Android's InputMethodService.onUpdateSelection.
     *
     * v1.2.0 hardening: words are typed as plain committed text (no composing span), so a
     * selection update can never cause duplicated or dropped characters by itself. The tracked
     * word is only forgotten when the cursor clearly left it:
     *  - a range selection, or
     *  - the readable text before the cursor does not end with the tracked word (or a prefix of
     *    it, which covers updates that arrive 1-3 keystrokes late), or
     *  - the field was cleared (cursor at 0 and nothing before it).
     * If the editor returns nothing from getTextBeforeCursor and the cursor is not at 0, the
     * update is treated as unreadable and the tracked word is kept; commit-time verification
     * still prevents any destructive edit.
     *
     * @return true if the tracked word was dropped because the cursor left it.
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
        if (isRawInput) return false
        if (newSelStart == 0 && newSelEnd == 0) {
            // The app may have cleared the field after sending a message.
            if (port.getTextBeforeCursor(1).isEmpty()) localText.clear()
        }
        val pendingText = pendingBoundary?.text ?: pendingSnap?.expected
        if (pendingText != null) {
            if (newSelStart != newSelEnd) {
                onCursorMovedExternally()
                return true
            }
            val before = port.getTextBeforeCursor(pendingText.length).toString()
            if (before.isNotEmpty() && before != pendingText) {
                // A delayed callback can still describe an earlier typing position only if
                // the editor also returned older text. Dropping the deferred edit is safe.
                clearPending()
            } else if (before.isEmpty() && newSelStart == 0 && oldSelStart > 0) {
                clearPending()
            }
            return false
        }
        if (composing.isEmpty()) return false
        if (newSelStart != newSelEnd) {
            onCursorMovedExternally()
            return true
        }
        val current = composing.toString()
        val before = port.getTextBeforeCursor(current.length).toString()
        if (before.isEmpty()) {
            if (newSelStart == 0 && oldSelStart > 0) {
                onCursorMovedExternally()
                return true
            }
            return false
        }
        if (endsWithTrackedOrLatePrefix(before, current)) return false
        onCursorMovedExternally()
        return true
    }

    private fun endsWithTrackedOrLatePrefix(before: String, current: String): Boolean {
        if (before.endsWith(current)) return true
        // Late selection update: the editor snapshot may predate the last few keystrokes.
        for (drop in 1..minOf(MAX_SELECTION_LAG, current.length - 1)) {
            if (before.endsWith(current.dropLast(drop))) return true
        }
        return false
    }

    fun canPreserveDoubleSpaceOnRestart(port: TextPort, policy: InputTypeGuard.Policy): Boolean {
        if (!lastSpaceEligibleForDoubleSpace || !policy.allowDoubleSpacePeriod ||
            !inputPolicy.allowDoubleSpacePeriod
        ) return false
        if ((clock() - lastSpaceAtMs) !in 0..DOUBLE_SPACE_WINDOW_MS) return false
        return canEndSentenceWithDoubleSpace(port.getTextBeforeCursor(32).toString())
    }

    fun finishComposingForExternalAction(port: TextPort) {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        // Words are already committed plain text; nothing to rewrite.
        clearPending()
        trackedStructured = false
        localText.clear()
        composing.clear()
        composingWasAutoCapped = false
        port.finishComposingText()
        lastSpaceAtMs = 0L
        lastSpaceEligibleForDoubleSpace = false
        undoState = null
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onWordChar(port: TextPort, rawChar: Char, shiftHeld: Boolean) {
        if (isRawInput) {
            clearRawState()
            port.commitText(rawChar.toString())
            return
        }
        pendingSnap = null
        pendingBoundary?.let { p ->
            pendingBoundary = null
            if (rawChar == '\'' || rawChar == '\u2019' || (p.delimiter.length > 1)) {
                // Closing quotation or an ellipsis ends normal prose; keep the correction.
            } else {
                restoreLiteralCase(port, p)
                trackedStructured = true
            }
        }
        undoState = null
        lastSpaceEligibleForDoubleSpace = false

        val autoCap = shouldAutoCapChar(port, rawChar, shiftHeld)
        val ch = if (autoCap) rawChar.uppercaseChar() else rawChar
        if (composing.isEmpty()) {
            composingWasAutoCapped = autoCap
        }

        // Plain committed text: never a composing span, so editors that drop or delay spans
        // cannot cause duplicated or lost characters.
        altSlip = altSlip?.let {
            if (ch.isLetter()) AltSlip(it.actual + ch, it.intended + ch.lowercaseChar()) else null
        }
        // Track the character BEFORE committing: the editor may report the selection change
        // synchronously from inside commitText.
        if (inputPolicy.allowSuggestions) composing.append(ch)
        trackLocal(ch.toString())
        port.commitText(ch.toString())
        if (!inputPolicy.allowSuggestions) {
            return
        }
        refreshSuggestions(port)
    }

    private fun shouldAutoCapChar(port: TextPort, rawChar: Char, shiftHeld: Boolean): Boolean {
        if (!rawChar.isLetter() || shiftHeld) return false
        if (!settings.autoCapitalize || !inputPolicy.allowAutoCap) return false
        if (inputPolicy.autoCapMode != InputTypeGuard.AutoCapMode.CHARACTERS &&
            inputPolicy.autoCapMode != InputTypeGuard.AutoCapMode.NONE &&
            composing.isEmpty() && isStructuredToken(port)
        ) return false
        return when (inputPolicy.autoCapMode) {
            InputTypeGuard.AutoCapMode.NONE -> false
            InputTypeGuard.AutoCapMode.CHARACTERS -> true
            InputTypeGuard.AutoCapMode.WORDS -> composing.isEmpty()
            InputTypeGuard.AutoCapMode.SENTENCES -> composing.isEmpty() && shouldAutoCapitalize(port)
        }
    }

    private fun isStructuredToken(port: TextPort, word: String = composing.toString()): Boolean {
        if (!inputPolicy.allowAutocorrect && !inputPolicy.allowAutoCap) return false
        val before = port.getTextBeforeCursor(word.length + 256).toString()
        if (before.isEmpty()) return trackedStructured
        if (!before.endsWith(word)) return trackedStructured
        val prefix = before.substring(0, before.length - word.length)
        var start = prefix.length
        while (start > 0 && !prefix[start - 1].isWhitespace()) start--
        val token = prefix.substring(start).trimStart('(', '[', '{', '"', '\u201C', '\u2018', '<', '\u00AB')
        if (token.isEmpty()) return false
        if (token.length >= 2 && token.all { it == '.' }) return false
        if (token.last().isDigit()) return true
        return token.any { it in TOKEN_SEPARATORS }
    }

    private fun replaceVerified(port: TextPort, expected: String, replacement: String): Boolean {
        if (expected == replacement) return true
        val before = port.getTextBeforeCursor(expected.length).toString()
        if (before != expected) return false
        port.deleteSurroundingText(expected.length, 0)
        port.commitText(replacement)
        if (localText.toString().endsWith(expected)) {
            localText.delete(localText.length - expected.length, localText.length)
            localText.append(replacement)
        }
        return true
    }

    private fun restoreLiteralCase(port: TextPort, typed: String, autoCapped: Boolean, trailing: String) {
        if (!autoCapped || typed.isEmpty() || !inputPolicy.allowAutoCap) return
        if (inputPolicy.autoCapMode == InputTypeGuard.AutoCapMode.CHARACTERS) return
        val restored = typed[0].lowercaseChar() + typed.substring(1)
        replaceVerified(port, typed + trailing, restored + trailing)
    }

    private fun restoreLiteralCase(port: TextPort, p: PendingBoundary) {
        val canRestoreCase = p.autoCapped && p.typed.isNotEmpty() && inputPolicy.allowAutoCap &&
            inputPolicy.autoCapMode != InputTypeGuard.AutoCapMode.CHARACTERS
        if (p.correction == null) {
            restoreLiteralCase(port, p.typed, p.autoCapped, p.delimiter)
            return
        }
        if (!inputPolicy.allowAutocorrect) return
        var restored = p.originalText
        if (canRestoreCase) {
            // The automatically capitalized word is the current word. For a context fix,
            // the preceding word comes first and keeps its own capitalization.
            val start = restored.length - p.delimiter.length - p.typed.length
            if (start >= 0 && restored.substring(start, start + p.typed.length) == p.typed) {
                restored = restored.substring(0, start) + p.typed[0].lowercaseChar() + restored.substring(start + 1)
            }
        }
        replaceVerified(port, p.text, restored)
    }

    /** The correction was already applied when the punctuation was typed. */
    private fun confirmedBoundaryUndo(port: TextPort, p: PendingBoundary, after: String): UndoState? {
        val c = p.correction ?: return null
        if (!inputPolicy.allowAutocorrect || !settings.autocorrectOnSpace) return null
        if (port.getTextBeforeCursor(p.text.length).toString() != p.text) return null
        return when (c) {
            is UndoState.Autocorrect -> c.copy(trailing = p.delimiter + after)
            is UndoState.TextShortcut -> c.copy(trailing = p.delimiter + after)
            else -> null
        }
    }

    private fun applyPendingCorrection(port: TextPort, p: PendingBoundary, after: String): UndoState? {
        if (!inputPolicy.allowAutocorrect || !settings.autocorrectOnSpace) return null
        val replacement = p.replacement
        if (replacement != null && replacement != p.typed) {
            if (!replaceVerified(port, p.text, replacement + p.delimiter)) return null
            return if (p.isShortcut) {
                UndoState.TextShortcut(p.typed, replacement, p.delimiter + after)
            } else {
                UndoState.Autocorrect(p.typed, replacement, p.delimiter + after)
            }
        }
        return maybeApplyContextPhraseFix(port, p.prevWord, p.typed, p.delimiter)?.let {
            it.copy(trailing = p.delimiter + after)
        }
    }

    private fun applyPendingSnap(port: TextPort, snap: PendingSnap?) {
        if (snap == null) return
        if (!inputPolicy.allowAutocorrect || !inputPolicy.allowDoubleSpacePeriod) return
        val withoutSpace = snap.expected[0].toString() + snap.punct.toString()
        replaceVerified(port, snap.expected, withoutSpace)
    }

    /**
     * Replaces the just-typed [typed] word (plain committed text) with [replacement].
     * Destructive only when the text before the cursor is verified to end with [typed].
     * If it cannot be verified, nothing is deleted or inserted.
     */
    private fun commitReplacement(
        port: TextPort,
        typed: String,
        replacement: String,
        explicitSuggestion: Boolean = false,
    ): Boolean {
        if (typed != replacement) {
            if (explicitSuggestion) {
                if (!inputPolicy.allowSuggestions || isRawInput) return false
            } else if (!inputPolicy.allowAutocorrect) {
                return false
            }
        }
        if (typed.isEmpty()) {
            port.commitText(replacement)
            return true
        }
        val before = port.getTextBeforeCursor(typed.length).toString()
        if (before == typed) {
            if (replacement != typed) {
                port.deleteSurroundingText(typed.length, 0)
                port.commitText(replacement)
            }
            return true
        }
        // Text before the cursor could not be verified (unreadable, stale, or moved).
        // Do nothing destructive and do not insert anything: correctness over correction.
        return replacement == typed
    }

    private fun commitTrailing(port: TextPort, trailing: String) {
        if (trailing.isNotEmpty()) port.commitText(trailing)
    }

    private fun tryJoinStraySpace(
        port: TextPort,
        prevWord: String?,
        current: String,
        trailing: String,
    ): UndoState.Autocorrect? {
        if (!dictionaryReady || prevWord.isNullOrEmpty() || !settings.autocorrectOnSpace ||
            !inputPolicy.allowAutocorrect
        ) return null
        var joined = spellEngine.physicalJoinedWord(prevWord, current)
        val originalPrevious = previousFragmentOriginal
        if (joined == null && originalPrevious != null && previousFragmentCommitted == prevWord) {
            joined = spellEngine.physicalJoinedWord(originalPrevious, current)
        }
        if (joined == null) return null
        if (textShortcutStore?.lookup(current) != null) return null
        val old = "$prevWord $current"
        val before = port.getTextBeforeCursor(old.length + 1).toString()
        if (!before.endsWith(old)) return null
        if (before.length > old.length && !before[0].isWhitespace() && before[0] != '(' && before[0] != '"') return null
        if (!replaceVerified(port, old, joined)) return null
        return UndoState.Autocorrect(originalTyped = old, committedWord = joined, trailing = trailing)
    }

    private fun maybeApplyContextPhraseFix(
        port: TextPort,
        prevWord: String?,
        finalWord: String,
        trailing: String,
    ): UndoState.Autocorrect? {
        if (!dictionaryReady || prevWord.isNullOrEmpty() || !settings.autocorrectOnSpace || !inputPolicy.allowAutocorrect) return null
        if (isStructuredToken(port, "$finalWord$trailing")) return null
        run {
            val phrase = "$prevWord $finalWord$trailing"
            if (isStructuredToken(port, phrase)) return null
        }
        val key = prevWord.lowercase() to finalWord.lowercase()
        val replacementPrev = CONTEXT_PHRASE_FIXES[key]
        val replacementCur = CONTEXT_CURRENT_FIXES[key]
        if (replacementPrev == null && replacementCur == null) return null
        if (replacementCur != null) {
            val fixedCur = SpellEngine.applyCasing(finalWord, replacementCur)
            if (fixedCur == finalWord) return null
            val oldPhrase = "$prevWord $finalWord$trailing"
            val before = port.getTextBeforeCursor(oldPhrase.length).toString()
            if (before != oldPhrase) return null
            val newPhrase = "$prevWord $fixedCur$trailing"
            port.deleteSurroundingText(oldPhrase.length, 0)
            port.commitText(newPhrase)
            return UndoState.Autocorrect(
                originalTyped = "$prevWord $finalWord",
                committedWord = "$prevWord $fixedCur",
                trailing = trailing,
            )
        }
        val fixedPrev = SpellEngine.applyCasing(prevWord, replacementPrev!!)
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
        if (isRawInput) {
            clearRawState()
            port.commitText(" ")
            return
        }
        val now = clock()
        val boundary = pendingBoundary
        val snap = pendingSnap
        clearPending()
        val wasStructured = composing.isNotEmpty() && isStructuredToken(port)
        trackedStructured = false
        trackLocal(" ")

        if (boundary != null || snap != null) {
            val restoredUndo = boundary?.let { confirmedBoundaryUndo(port, it, " ") }
            applyPendingSnap(port, snap)
            port.commitText(" ")
            undoState = restoredUndo
            lastSpaceAtMs = now
            lastSpaceEligibleForDoubleSpace = false
            currentSuggestions = null
            onSuggestionsChanged(null)
            return
        }

        if (altSlip != null) {
            val altUndo = applyAltSlip(port)
            if (altUndo != null) {
                composing.clear()
                composingWasAutoCapped = false
                trackedStructured = false
                port.commitText(" ")
                undoState = altUndo.copy(trailing = " ")
                lastSpaceAtMs = now
                lastSpaceEligibleForDoubleSpace = inputPolicy.allowDoubleSpacePeriod
                emitNextWordPredictions(port, altUndo.committedWord)
                return
            }
        }

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val prevWord = extractPreviousWord(port, composingLength = typed.length)
            composing.clear()
            composingWasAutoCapped = false

            // 0. A stray space inside a word: join only when at least one fragment is unknown.
            val joinedUndo = if (!wasStructured) tryJoinStraySpace(port, prevWord, typed, " ") else null
            previousFragmentOriginal = null
            previousFragmentCommitted = null
            if (joinedUndo != null) {
                port.commitText(" ")
                undoState = joinedUndo
                lastSpaceAtMs = now
                lastSpaceEligibleForDoubleSpace = inputPolicy.allowDoubleSpacePeriod
                emitNextWordPredictions(port, joinedUndo.committedWord)
                return
            }

            // 1. Custom text shortcuts (e.g. "omw" -> "On my way!") take priority on Space.
            val shortcutExpansion = if (inputPolicy.allowAutocorrect && !wasStructured) {
                textShortcutStore?.lookup(typed)
            } else null
            if (shortcutExpansion != null) {
                val applied = commitReplacement(port, typed, shortcutExpansion)
                commitTrailing(port, " ")
                undoState = if (!applied) null else UndoState.TextShortcut(
                    originalTyped = typed,
                    expansion = shortcutExpansion,
                    trailing = " ",
                )
                lastSpaceAtMs = now
                lastSpaceEligibleForDoubleSpace = inputPolicy.allowDoubleSpacePeriod
                emitNextWordPredictions(port, lastTokenOf(shortcutExpansion))
                return
            }

            // 2. Standard autocorrect / verbatim commit.
            val suggestion = currentSuggestions ?: evaluateSuggestions(typed, port)
            val useAutocorrect = !wasStructured && settings.autocorrectOnSpace &&
                inputPolicy.allowAutocorrect &&
                suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion.primary else typed
            val applied = commitReplacement(port, typed, finalWord)
            commitTrailing(port, " ")
            if (applied && !wasStructured) {
                previousFragmentOriginal = typed
                previousFragmentCommitted = finalWord
            }

            if (applied && useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = " ",
                )
            } else {
                // Check retroactive 2-word context phrase fixes (e.g. "lighting lanes" -> "lightning lanes").
                undoState = if (wasStructured) null else maybeApplyContextPhraseFix(port, prevWord, finalWord, " ")
            }

            lastSpaceAtMs = now
            lastSpaceEligibleForDoubleSpace = inputPolicy.allowDoubleSpacePeriod
            emitNextWordPredictions(port, lastTokenOf(finalWord))
            return
        }

        val enabled = settings.doubleSpacePeriod && inputPolicy.allowDoubleSpacePeriod
        val elapsed = now - lastSpaceAtMs
        if (enabled && lastSpaceEligibleForDoubleSpace && (elapsed in 0..DOUBLE_SPACE_WINDOW_MS)) {
            val before = port.getTextBeforeCursor(32).toString()
            if (canEndSentenceWithDoubleSpace(before)) {
                lastSpaceEligibleForDoubleSpace = false
                lastSpaceAtMs = 0L
                port.deleteSurroundingText(1, 0)
                port.commitText(". ")
                if (localText.length >= 2 && localText[localText.length - 2] == ' ') {
                    localText.setCharAt(localText.length - 2, '.')
                }
                undoState = UndoState.DoubleSpacePeriod
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
            // This was the second space. Do not turn a third consecutive space into a period.
            lastSpaceEligibleForDoubleSpace = false
            port.commitText(" ")
            undoState = null
            lastSpaceAtMs = now
            currentSuggestions = null
            onSuggestionsChanged(null)
            return
        }

        // Decide on the second press, using the editor's actual text. This also works when
        // the cursor was placed by tapping or the first read would have been stale.
        val existing = if (enabled) port.getTextBeforeCursor(32).toString() else ""
        val eligible = enabled && canEndSentenceWithDoubleSpace(existing + " ")
        lastSpaceEligibleForDoubleSpace = eligible
        port.commitText(" ")
        undoState = null
        lastSpaceAtMs = now
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onBackspace(port: TextPort): Boolean {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        if (isRawInput) {
            clearRawState()
            return false
        }
        lastSpaceEligibleForDoubleSpace = false
        if (localText.isNotEmpty()) localText.deleteCharAt(localText.length - 1)

        val boundary = pendingBoundary
        clearPending()
        if (boundary != null && composing.isEmpty()) {
            // Undo an immediate correction, or remove the delimiter and resume tracking
            // the original word if the editor still contains it.
            val before = port.getTextBeforeCursor(boundary.text.length).toString()
            if (before != boundary.text) {
                trackedStructured = false
                return false
            }
            if (boundary.delimiter.length == 1 && boundary.correction != null && inputPolicy.allowAutocorrect) {
                // Undo the immediate correction, keeping the punctuation, as with other
                // corrected punctuation. Keep the delimiter in the local tracking buffer too.
                localText.append(boundary.delimiter.last())
                if (replaceVerified(port, boundary.text, boundary.originalText)) {
                    undoState = null
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    val original = when (val c = boundary.correction) {
                        is UndoState.Autocorrect -> c.originalTyped
                        else -> ""
                    }
                    if (original.isNotEmpty() && ' ' !in original) {
                        noteRejection(original, deliberateTap = false)
                    }
                    return true
                }
                return false
            }
            if (boundary.delimiter.length == 1) {
                composing.append(boundary.typed)
                composingWasAutoCapped = boundary.autoCapped
            } else {
                pendingBoundary = boundary.copy(delimiter = boundary.delimiter.dropLast(1))
            }
            port.deleteSurroundingText(1, 0)
            undoState = null
            currentSuggestions = null
            onSuggestionsChanged(null)
            if (composing.isNotEmpty()) refreshSuggestions(port)
            return true
        }

        if (!inputPolicy.allowAutocorrect) undoState = null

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
                    // One Backspace only restores this time. It never learns by itself.
                    if (' ' !in undo.originalTyped) {
                        noteRejection(undo.originalTyped, deliberateTap = false)
                    }
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return true
                }
            }
            null -> Unit
        }

        if (composing.isNotEmpty()) {
            val beforeDelete = composing.toString()
            composing.deleteCharAt(composing.length - 1)
            val before = port.getTextBeforeCursor(beforeDelete.length).toString()
            if (before.isNotEmpty() && before != beforeDelete) {
                // Cursor is not where the tracked word is; don't delete anything here.
                composing.clear()
                composingWasAutoCapped = false
                currentSuggestions = null
                onSuggestionsChanged(null)
                return false
            }
            port.deleteSurroundingText(1, 0)
            if (composing.isEmpty()) {
                composingWasAutoCapped = false
                currentSuggestions = null
                onSuggestionsChanged(null)
            } else {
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


    private val rejectionCounts = HashMap<String, Int>()

    /**
     * Records a rejection of an autocorrection.
     * - Backspace undo restores the typed word but does not learn on the first undo.
     * - A quoted-literal tap learns an ordinary unknown word immediately.
     * - Obvious common typos need repeated deliberate rejections (3) before they are learned,
     *   so one accidental Backspace cannot permanently keep "rhat" or "ans".
     */
    private fun noteRejection(word: String, deliberateTap: Boolean) {
        if (!dictionaryReady || !inputPolicy.allowAutocorrect) return
        val lower = word.lowercase()
        if (lower.isEmpty() || spellEngine.isKnownWord(lower)) return
        val obvious = LearnedTypoFilter.isObviousTypo(spellEngine, lower)
        val next = (rejectionCounts[lower] ?: 0) + 1
        rejectionCounts[lower] = next
        val needed = when {
            obvious -> 3
            deliberateTap -> 1
            else -> 2
        }
        if (next >= needed) {
            spellEngine.addPersonalWord(word)
            personalDictionary?.clearCandidate(word)
            onLearnPersonalWord(word)
            rejectionCounts.remove(lower)
        }
    }

    fun onPunctuationOrSymbol(port: TextPort, ch: Char) {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        if (isRawInput) {
            clearRawState()
            port.commitText(ch.toString())
            return
        }
        val boundary = pendingBoundary
        clearPending()
        val prevUndo = undoState
        undoState = null
        lastSpaceEligibleForDoubleSpace = false

        if (boundary != null) {
            if (ch == '.' && boundary.delimiter.all { it == '.' }) {
                pendingBoundary = boundary.copy(delimiter = boundary.delimiter + ".")
                trackLocal(".")
                port.commitText(".")
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
            if (ch in CLOSING_OR_SENTENCE_PUNCTUATION || ch == '?' || ch.isWhitespace()) {
                // Keep the correction already applied at the period or colon.
            } else if (ch in TOKEN_SEPARATORS || ch.isLetterOrDigit() || ch == '-' || ch == '?' || ch == '=' || ch == '&' || ch == '%') {
                restoreLiteralCase(port, boundary)
                trackedStructured = true
            }
            if (ch.isWhitespace()) trackedStructured = false
            trackLocal(ch.toString())
            port.commitText(ch.toString())
            currentSuggestions = null
            onSuggestionsChanged(null)
            return
        }

        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val autoCapped = composingWasAutoCapped
            val protectedToken = isStructuredToken(port, typed)
            if (inputPolicy.allowAutocorrect || inputPolicy.allowAutoCap) {
                if (!protectedToken && (ch == '.' || ch == ':')) {
                    val prevWord = if (inputPolicy.allowAutocorrect) extractPreviousWord(port, composingLength = typed.length) else null
                    val suggestion = if (inputPolicy.allowAutocorrect && settings.autocorrectOnSpace) {
                        currentSuggestions ?: evaluateSuggestions(typed, port)
                    } else null
                    val replacement = if (suggestion != null && suggestion.willAutocorrect && suggestion.primary != typed) {
                        suggestion.primary
                    } else null
                    val isShortcut = replacement != null && textShortcutStore?.lookup(typed) == replacement
                    val initial = PendingBoundary(
                        typed = typed,
                        autoCapped = autoCapped,
                        delimiter = ch.toString(),
                        replacement = replacement,
                        isShortcut = isShortcut,
                        prevWord = prevWord,
                    )
                    composing.clear()
                    composingWasAutoCapped = false
                    trackLocal(ch.toString())
                    port.commitText(ch.toString())
                    // Correct immediately so an app can send the text without another key.
                    // If the next character continues a link or other token, restore this word.
                    pendingBoundary = initial.copy(correction = applyPendingCorrection(port, initial, ""))
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return
                }
                if (!protectedToken && (ch == '@' || ch == '/' || ch == '\\' || ch == '_')) {
                    restoreLiteralCase(port, typed, autoCapped, "")
                    composing.clear()
                    composingWasAutoCapped = false
                    trackedStructured = true
                    trackLocal(ch.toString())
                    port.commitText(ch.toString())
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return
                }
            }

            val prevWord = if (!protectedToken && inputPolicy.allowAutocorrect) {
                extractPreviousWord(port, composingLength = typed.length)
            } else null
            val isAutoCommitPunct = ch in AUTO_COMMIT_PUNCTUATION
            val useCandidate = !protectedToken && isAutoCommitPunct &&
                settings.autocorrectOnSpace && inputPolicy.allowAutocorrect
            val suggestion = if (useCandidate) currentSuggestions ?: evaluateSuggestions(typed, port) else null
            val useAutocorrect = suggestion != null && suggestion.willAutocorrect

            val finalWord = if (useAutocorrect) suggestion!!.primary else typed
            composing.clear()
            composingWasAutoCapped = false
            val applied = commitReplacement(port, typed, finalWord)
            if (ch.isWhitespace()) trackedStructured = false
            else if (protectedToken || ch in TOKEN_SEPARATORS) trackedStructured = true
            trackLocal(ch.toString())
            commitTrailing(port, ch.toString())
            currentSuggestions = null
            onSuggestionsChanged(null)

            if (applied && useAutocorrect && finalWord != typed) {
                undoState = UndoState.Autocorrect(
                    originalTyped = typed,
                    committedWord = finalWord,
                    trailing = ch.toString(),
                )
            } else if (isAutoCommitPunct && !protectedToken) {
                undoState = maybeApplyContextPhraseFix(port, prevWord, finalWord, ch.toString())
            }
            return
        }

        // Smart punctuation spacing: typing , . ? ! ; : right after "word " snaps it to "word,".
        if (
            inputPolicy.allowAutocorrect &&
            inputPolicy.allowDoubleSpacePeriod &&
            ch in AUTO_COMMIT_PUNCTUATION &&
            prevUndo != UndoState.DoubleSpacePeriod
        ) {
            val before = port.getTextBeforeCursor(2).toString()
            if (before.length == 2 && before[1] == ' ' && isSmartPunctPrecedingChar(before[0])) {
                if (ch == '.' || ch == ':' || ch == ';') {
                    // Could begin an emoticon (:), ;), :D) or a dot-file (.gitignore).
                    // Wait for the following space before moving the punctuation.
                    val numericColon = (ch == ':' || ch == ';') && before[0].isDigit()
                    trackLocal(ch.toString())
                    port.commitText(ch.toString())
                    if (!numericColon) pendingSnap = PendingSnap(ch, before + ch)
                    currentSuggestions = null
                    onSuggestionsChanged(null)
                    return
                }
                port.deleteSurroundingText(1, 0)
                port.commitText(ch.toString())
                undoState = UndoState.SmartPunctuation(ch)
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
        }

        if (ch.isWhitespace()) trackedStructured = false
        else if (ch in TOKEN_SEPARATORS) trackedStructured = true
        trackLocal(ch.toString())
        port.commitText(ch.toString())
        currentSuggestions = null
        onSuggestionsChanged(null)
    }

    fun onEnterBeforeDefault(port: TextPort) {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        if (isRawInput) {
            clearRawState()
            return
        }
        val snap = pendingSnap
        clearPending()
        applyPendingSnap(port, snap)
        trackedStructured = false
        trackLocal("\n")
        undoState = null
        lastSpaceEligibleForDoubleSpace = false
        if (altSlip != null) {
            val altUndo = applyAltSlip(port)
            if (altUndo != null) {
                composing.clear()
                composingWasAutoCapped = false
                currentSuggestions = null
                onSuggestionsChanged(null)
                return
            }
        }
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val protectedToken = isStructuredToken(port, typed)
            val suggestion = if (protectedToken) SuggestionResult(typed, typed, false, emptyList()) else (currentSuggestions ?: evaluateSuggestions(typed, port))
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
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        if (isRawInput || !inputPolicy.allowSuggestions) return
        clearPending()
        if ((inputPolicy.allowAutocorrect || inputPolicy.allowAutoCap) &&
            composing.isNotEmpty() && isStructuredToken(port)
        ) return
        val typed = composing.toString()
        composing.clear()
        composingWasAutoCapped = false
        commitReplacement(port, typed, pill.commitText, explicitSuggestion = true)
        trackedStructured = false
        commitTrailing(port, " ")

        // Tapping the quoted literal word is a deliberate rejection.
        // Ordinary unknown words are learned on that tap. Common obvious typos (rhat, ans)
        // are learned only after repeated deliberate rejections.
        if (pill.isLiteral && typed.isNotEmpty() && !spellEngine.isKnownWord(typed)) {
            noteRejection(typed, deliberateTap = true)
        }

        undoState = null
        lastSpaceAtMs = clock()
        lastSpaceEligibleForDoubleSpace = inputPolicy.allowDoubleSpacePeriod
        emitNextWordPredictions(port, lastTokenOf(pill.commitText))
    }

    fun onInsertBarText(port: TextPort, text: String) {
        previousFragmentOriginal = null
        previousFragmentCommitted = null
        altSlip = null
        if (isRawInput) {
            // The user explicitly chose to insert this clipboard item or emoji.
            clearRawState()
            port.commitText(text)
            return
        }
        clearPending()
        trackedStructured = false
        trackLocal(text)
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
        if (!settings.autoCapitalize || !inputPolicy.allowAutoCap) return false
        val actual = port.getTextBeforeCursor(64).toString()
        // Some editors return no text at all. Use what this session typed so that
        // every following word is not mistaken for the beginning of the field.
        val before = if (actual.isEmpty()) localText.toString() else actual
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
        if (!dictionaryReady || isRawInput) return SuggestionResult(word, word, false, emptyList())
        if (isStructuredToken(port, word)) return SuggestionResult(word, word, false, emptyList())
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
        if (!inputPolicy.allowSuggestions && !inputPolicy.allowAutocorrect) {
            return SuggestionResult(word, word, false, emptyList())
        }
        return spellEngine.suggest(
            rawWord = word,
            autocorrectEnabled = settings.autocorrectOnSpace && inputPolicy.allowAutocorrect,
            smartContractionsEnabled = settings.smartContractions && inputPolicy.allowAutocorrect,
            previousWord = prevWord,
            bigramPredictor = bigramPredictor,
        )
    }

    private fun extractPreviousWord(port: TextPort, composingLength: Int): String? {
        if (!inputPolicy.allowAutocorrect && !inputPolicy.allowSuggestions) return null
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
        const val DOUBLE_SPACE_WINDOW_MS = 2000L
        const val MAX_SELECTION_LAG = 3
        private val ALT_SLIP_SYMBOLS = setOf('$', '%', '^', '&', '*', '+', '=', ';', '(', ')', '[', ']', '{', '}', '<', '>')
        private val AUTO_COMMIT_PUNCTUATION = setOf('.', ',', '!', '?', ';', ':')
        private val TOKEN_SEPARATORS = setOf('.', '@', '/', '\\', ':', '_', '#')
        private val CLOSING_OR_SENTENCE_PUNCTUATION = setOf(
            ')', ']', '}', '"', '\'', '\u201D', '\u2019', '\u00BB', '>', '!', ',', ';',
        )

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

        /** Fixes the word just typed when the previous word makes the intent clear. "ip" alone is left alone. */
        private val CONTEXT_CURRENT_FIXES: Map<Pair<String, String>, String> = mapOf(
            ("pop" to "ip") to "up",
        )

        fun isDoubleSpacePrecedingChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == ')' || c == '"' || c == '\'' || c == '\u201D' || c == '\u2019' || c == ']'

        private fun isClosingDelimiter(c: Char): Boolean =
            c == ')' || c == ']' || c == '}' || c == '"' || c == '\'' ||
                c == '\u201D' || c == '\u2019' || c == '\u00BB' || c == '\u203A' ||
                c == '\u300D' || c == '\u300F' || c == '\u3011' || c == '\u300B'

        private fun isEmojiCodePoint(cp: Int): Boolean =
            cp in 0x1F000..0x1FAFF ||
                cp in 0x2600..0x27BF ||
                cp in 0x2300..0x23FF ||
                cp in 0x2B00..0x2BFF ||
                cp == 0x00A9 || cp == 0x00AE || cp == 0x203C || cp == 0x2049 ||
                cp == 0x2122 || cp == 0x2139 || cp == 0x3030 || cp == 0x303D ||
                cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 ||
                cp in 0xE0020..0xE007F || cp == 0x200D

        fun canEndSentenceWithDoubleSpace(before: String): Boolean {
            if (!before.endsWith(" ")) return false
            var end = before.length - 1
            // Look through closing quotes and brackets: ("hello!") must not gain another period.
            val hadClosing = end > 0 && isClosingDelimiter(before[end - 1])
            if (hadClosing) {
                while (end > 0 && isClosingDelimiter(before[end - 1])) end--
            }
            if (end == 0) return false
            val cp = before.codePointBefore(end)
            if (Character.isLetterOrDigit(cp) || isEmojiCodePoint(cp)) return true
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) {
                return true
            }
            return !hadClosing && (cp == '%'.code)
        }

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
