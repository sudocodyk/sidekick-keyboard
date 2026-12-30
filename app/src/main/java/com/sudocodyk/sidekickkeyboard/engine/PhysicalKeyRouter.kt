package com.sudocodyk.sidekickkeyboard.engine

/**
 * Pure-Kotlin physical-keyboard key router used by [com.sudocodyk.sidekickkeyboard.ime.SidekickImeService]
 * so the real key-event, selection-update, and restart-input paths are 100% unit-testable on the JVM.
 */
class PhysicalKeyRouter(
    private val controller: TypingSessionController,
) {
    data class KeyInput(
        val keyCode: Int,
        val unicodeChar: Int,
        val shiftPressed: Boolean = false,
        val capsLockOn: Boolean = false,
        val altPressed: Boolean = false,
        val ctrlPressed: Boolean = false,
        val metaPressed: Boolean = false,
    )

    private val consumedKeyCodes = HashSet<Int>()
    var currentInputType: Int = InputTypeGuard.TYPE_NULL
        private set

    fun onStartInput(inputType: Int, restarting: Boolean, port: TextPort?) {
        val policy = InputTypeGuard.evaluate(inputType)
        if (restarting && inputType == currentInputType && controller.composingWord.isNotEmpty() && port != null) {
            val current = controller.composingWord
            val before = port.getTextBeforeCursor(current.length + 1).toString()
            if (before.endsWith(current)) {
                controller.inputPolicy = policy
                return
            }
        }
        if (restarting && inputType == currentInputType && port != null &&
            controller.canPreserveDoubleSpaceOnRestart(port, policy)
        ) {
            controller.inputPolicy = policy
            return
        }
        currentInputType = inputType
        consumedKeyCodes.clear()
        controller.resetSession(policy)
    }

    fun onUpdateSelection(
        port: TextPort?,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ): Boolean {
        val p = port ?: return false
        return controller.onSelectionChanged(
            port = p,
            oldSelStart = oldSelStart,
            oldSelEnd = oldSelEnd,
            newSelStart = newSelStart,
            newSelEnd = newSelEnd,
            candidatesStart = candidatesStart,
            candidatesEnd = candidatesEnd,
        )
    }

    /**
     * Routes a physical ACTION_DOWN event to [TypingSessionController].
     * @return true if the IME consumed the key event.
     */
    fun onKeyDown(port: TextPort, key: KeyInput): Boolean {
        if (key.ctrlPressed || key.metaPressed) return false

        when (key.keyCode) {
            KEYCODE_SPACE -> {
                controller.onSpace(port)
                consumedKeyCodes.add(key.keyCode)
                return true
            }
            KEYCODE_DEL -> {
                if (controller.onBackspace(port)) {
                    consumedKeyCodes.add(key.keyCode)
                    return true
                }
                consumedKeyCodes.remove(key.keyCode)
                return false
            }
            KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER -> {
                controller.onEnterBeforeDefault(port)
                return false
            }
        }

        if (key.unicodeChar <= 0 || Character.isISOControl(key.unicodeChar)) {
            return false
        }

        val ch = key.unicodeChar.toChar()
        // On Unihertz Titan 2 Elite, apostrophe (') is often typed with Alt+key.
        // Keep apostrophe inside an active word as a word char even when Alt is held.
        val isWordApostrophe = ch == '\'' && controller.composingWord.isNotEmpty()
        val isWordChar = (!key.altPressed && (ch.isLetter() || ch == '\'')) || isWordApostrophe

        if (isWordChar) {
            val shiftHeld = key.shiftPressed || key.capsLockOn
            controller.onWordChar(port, ch, shiftHeld)
        } else if (key.altPressed && key.keyCode in 29..54) {
            // Android KEYCODE_A (29) through KEYCODE_Z (54).
            controller.onAltSymbol(port, ch, ('a'.code + key.keyCode - 29).toChar())
        } else {
            controller.onPunctuationOrSymbol(port, ch)
        }
        consumedKeyCodes.add(key.keyCode)
        return true
    }

    fun onKeyUp(keyCode: Int): Boolean = consumedKeyCodes.remove(keyCode)

    companion object {
        // Standard Android KeyEvent keycodes (kept as ints so JVM tests run without Android framework).
        const val KEYCODE_SPACE = 62
        const val KEYCODE_ENTER = 66
        const val KEYCODE_DEL = 67
        const val KEYCODE_NUMPAD_ENTER = 160
    }
}
