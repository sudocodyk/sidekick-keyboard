package com.sudocodyk.sidekickkeyboard.ime

import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import com.sudocodyk.sidekickkeyboard.prefs.PreferencesStore

/**
 * Sidekick QWERTY InputMethodService tuned for the Unihertz Titan 2 Elite physical keyboard.
 */
class SidekickImeService : InputMethodService() {

    private lateinit var prefsStore: PreferencesStore
    private lateinit var spellEngine: SpellEngine
    private lateinit var controller: TypingSessionController
    private var barView: SidekickBarView? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        reloadPreferences()
    }

    override fun onCreate() {
        super.onCreate()
        prefsStore = PreferencesStore(this)
        val personalWords = prefsStore.loadPersonalWords()
        spellEngine = assets.open("en_words.tsv").use { stream ->
            SpellEngine.loadFromStream(stream, personalWords)
        }
        controller = TypingSessionController(
            spellEngine = spellEngine,
            onLearnPersonalWord = { learned ->
                prefsStore.addPersonalWord(learned)
            },
            onSuggestionsChanged = { result ->
                barView?.setSuggestions(result)
            },
        )
        controller.settings = prefsStore.loadSettings()
        prefsStore.registerListener(prefListener)
    }

    override fun onDestroy() {
        prefsStore.unregisterListener(prefListener)
        super.onDestroy()
    }

    override fun onEvaluateInputViewShown(): Boolean = true

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        val view = SidekickBarView(
            context = this,
            onPickSuggestion = { pill ->
                currentTextPort()?.let { controller.onPickSuggestion(it, pill) }
            },
            onInsertText = { text ->
                currentTextPort()?.let { controller.onInsertBarText(it, text) }
            },
        )
        view.applyTheme(controller.settings.theme)
        barView = view
        return view
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        reloadPreferences()
        val policy = InputTypeGuard.evaluate(attribute?.inputType ?: InputTypeGuard.TYPE_NULL)
        controller.resetSession(policy)
        barView?.collapseDrawer()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        barView?.applyTheme(controller.settings.theme)
    }

    override fun onFinishInput() {
        super.onFinishInput()
        controller.onCursorMovedExternally()
        barView?.collapseDrawer()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (controller.composingWord.isNotEmpty() && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            currentInputConnection?.finishComposingText()
            controller.onCursorMovedExternally()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ic = currentInputConnection ?: return super.onKeyDown(keyCode, event)
        updateModifierBadge(event)

        // Never intercept Ctrl or Meta shortcuts (copy/paste/select-all/launcher shortcuts)
        if (event.isCtrlPressed || event.isMetaPressed) {
            return super.onKeyDown(keyCode, event)
        }

        // Pass through modifier keys, navigation, and hardware system keys untouched
        if (isPassThroughKey(keyCode)) {
            return super.onKeyDown(keyCode, event)
        }

        val port = InputConnectionTextPort(ic)

        when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> {
                barView?.collapseDrawer()
                controller.onSpace(port)
                return true
            }
            KeyEvent.KEYCODE_DEL -> {
                if (controller.onBackspace(port)) {
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                barView?.collapseDrawer()
                controller.onEnterBeforeDefault(port)
                return super.onKeyDown(keyCode, event)
            }
        }

        val unicode = event.getUnicodeChar(event.metaState)
        if (unicode <= 0 || Character.isISOControl(unicode)) {
            return super.onKeyDown(keyCode, event)
        }

        val ch = unicode.toChar()
        barView?.collapseDrawer()

        return if (!event.isAltPressed && (ch.isLetter() || ch == '\'')) {
            val shiftHeld = event.isShiftPressed || event.isCapsLockOn
            controller.onWordChar(port, ch, shiftHeld)
            true
        } else {
            controller.onPunctuationOrSymbol(port, ch)
            true
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        updateModifierBadge(event)
        return super.onKeyUp(keyCode, event)
    }

    private fun updateModifierBadge(event: KeyEvent) {
        val shift = event.isShiftPressed
        val caps = event.isCapsLockOn
        barView?.updateModifierState(shift = shift, caps = caps)
    }

    private fun reloadPreferences() {
        val settings = prefsStore.loadSettings()
        controller.settings = settings
        spellEngine.setPersonalWords(prefsStore.loadPersonalWords())
        barView?.applyTheme(settings.theme)
    }

    private fun currentTextPort(): TextPort? =
        currentInputConnection?.let { InputConnectionTextPort(it) }

    private fun isPassThroughKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_SHIFT_LEFT,
        KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT,
        KeyEvent.KEYCODE_ALT_RIGHT,
        KeyEvent.KEYCODE_CTRL_LEFT,
        KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_META_LEFT,
        KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_CAPS_LOCK,
        KeyEvent.KEYCODE_SYM,
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_SEARCH,
        KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_ESCAPE,
        KeyEvent.KEYCODE_MOVE_HOME,
        KeyEvent.KEYCODE_MOVE_END,
        KeyEvent.KEYCODE_PAGE_UP,
        KeyEvent.KEYCODE_PAGE_DOWN,
        KeyEvent.KEYCODE_FORWARD_DEL -> true
        else -> false
    }

    private class InputConnectionTextPort(
        private val ic: InputConnection,
    ) : TextPort {
        override fun getTextBeforeCursor(n: Int): CharSequence =
            ic.getTextBeforeCursor(n, 0) ?: ""

        override fun setComposingText(text: CharSequence) {
            ic.setComposingText(text, 1)
        }

        override fun commitText(text: CharSequence) {
            ic.commitText(text, 1)
        }

        override fun finishComposingText() {
            ic.finishComposingText()
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            ic.deleteSurroundingText(beforeLength, afterLength)
        }
    }
}
