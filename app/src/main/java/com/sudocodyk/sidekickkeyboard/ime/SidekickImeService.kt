package com.sudocodyk.sidekickkeyboard.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.ClipboardEditTarget
import com.sudocodyk.sidekickkeyboard.engine.ClipboardHistoryStore
import com.sudocodyk.sidekickkeyboard.engine.ClipboardShortcut
import com.sudocodyk.sidekickkeyboard.engine.ClipboardShortcutHandler
import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.NumericFieldDetector
import com.sudocodyk.sidekickkeyboard.engine.PersonalDictionary
import com.sudocodyk.sidekickkeyboard.engine.PhysicalKeyRouter
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TextShortcutStore
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import com.sudocodyk.sidekickkeyboard.prefs.PreferencesStore

/**
 * Sidekick QWERTY InputMethodService tuned for the Unihertz Titan 2 Elite physical keyboard.
 */
class SidekickImeService : InputMethodService() {

    private lateinit var prefsStore: PreferencesStore
    private lateinit var spellEngine: SpellEngine
    private lateinit var bigramPredictor: BigramPredictor
    private lateinit var personalDictionary: PersonalDictionary
    private lateinit var textShortcutStore: TextShortcutStore
    private lateinit var controller: TypingSessionController
    private lateinit var keyRouter: PhysicalKeyRouter
    private var barView: SidekickBarView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var dictionaryLoading = true
    private val clipboardHistory = ClipboardHistoryStore()
    private var clipboardManager: ClipboardManager? = null
    private var lastSeenClip: String? = null
    private var lastSeenClipSensitive: Boolean = false
    private var currentInputType: Int = InputTypeGuard.TYPE_NULL

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        capturePrimaryClip()
        barView?.refreshClipboard()
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        reloadPreferences()
    }

    override fun onCreate() {
        super.onCreate()
        prefsStore = PreferencesStore(this)
        // Start immediately with a usable controller; load the dictionary off the main thread.
        spellEngine = SpellEngine(emptyList(), prefsStore.loadPersonalWordsDeferred())
        bigramPredictor = BigramPredictor.empty()
        val (autoCounts, autoCasing) = prefsStore.loadAutoLearnState()
        personalDictionary = PersonalDictionary(autoCounts, autoCasing)
        textShortcutStore = TextShortcutStore(prefsStore.loadTextShortcuts())
        controller = TypingSessionController(
            spellEngine = spellEngine,
            onLearnPersonalWord = { learned ->
                prefsStore.addPersonalWord(learned)
            },
            onSuggestionsChanged = { result ->
                barView?.setSuggestions(result)
            },
            bigramPredictor = bigramPredictor,
            personalDictionary = personalDictionary,
            textShortcutStore = textShortcutStore,
            onAutoLearnStateChanged = {
                prefsStore.saveAutoLearnState(
                    personalDictionary.snapshotCounts(),
                    personalDictionary.snapshotCasing(),
                )
            },
        )
        keyRouter = PhysicalKeyRouter(controller)
        controller.settings = prefsStore.loadSettings()
        controller.setDictionaryLoading()
        startDictionaryLoad()
        prefsStore.registerListener(prefListener)
        clipboardManager = getSystemService(ClipboardManager::class.java)?.also {
            it.addPrimaryClipChangedListener(clipListener)
        }
    }

    private fun startDictionaryLoad() {
        Thread({
            try {
                val loaded = assets.open("en_words.tsv").use { SpellEngine.loadFromStream(it) }
                val bigrams = try {
                    assets.open("en_bigrams.tsv").use { BigramPredictor.loadFromStream(it) }
                } catch (_: Exception) {
                    BigramPredictor.empty()
                }
                prefsStore.migrateLearnedTypos(loaded)
                mainHandler.post {
                    if (destroyed) return@post
                    spellEngine.installDictionary(loaded)
                    bigramPredictor.install(bigrams)
                    dictionaryLoading = false
                    val (counts, casing) = prefsStore.loadAutoLearnState()
                    // Keep the persisted migration result; no new auto-learning is recorded here.
                    for (word in personalDictionary.snapshotCounts().keys) {
                        if (word !in counts) personalDictionary.clearCandidate(word)
                    }
                    spellEngine.setPersonalWords(prefsStore.loadPersonalWordsDeferred())
                    controller.onDictionaryLoaded(currentTextPort())
                }
            } catch (e: Exception) {
                android.util.Log.e("SidekickIme", "Dictionary load failed; typing continues without autocorrect", e)
            } catch (e: OutOfMemoryError) {
                android.util.Log.e("SidekickIme", "Not enough memory to load dictionary", e)
            }
        }, "SidekickDictionaryLoader").start()
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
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
            onInsertEmoji = { emoji ->
                currentTextPort()?.let { controller.onInsertBarText(it, emoji) }
                prefsStore.addRecentEmoji(emoji)
            },
            onEditAction = { action -> performEditAction(action) },
            onPasteClip = { text -> pasteFromBar(text) },
            clipboardItems = {
                capturePrimaryClip()
                clipboardHistory.items()
            },
            freshPasteClip = {
                capturePrimaryClip()
                clipboardHistory.freshPasteCandidate()
            },
            onDismissPasteClip = { clipboardHistory.dismissFresh() },
            onClearClipboard = { clipboardHistory.clear() },
            recentEmojis = { prefsStore.loadRecentEmojis() },
            onNumpadBackspace = { numpadBackspace() },
            onNumpadEnter = { numpadEnter() },
        )
        view.applyTheme(controller.settings.theme)
        barView = view
        return view
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        reloadPreferences()
        val newInputType = attribute?.inputType ?: InputTypeGuard.TYPE_NULL
        keyRouter.onStartInput(newInputType, restarting, currentTextPort())
        currentInputType = newInputType
        if (!restarting) {
            barView?.collapseDrawer()
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        barView?.applyTheme(controller.settings.theme)
        capturePrimaryClip()
        barView?.refreshClipboard()
        applyNumpadForField(info?.inputType ?: currentInputType)
    }

    /** Auto-opens the 123 keypad for number/phone/date fields; collapses it for normal text fields. */
    private fun applyNumpadForField(inputType: Int) {
        currentInputType = inputType
        val bar = barView ?: return
        bar.setNumpadPhoneMode(NumericFieldDetector.isPhoneField(inputType))
        if (NumericFieldDetector.shouldAutoOpenNumpad(inputType)) {
            bar.openNumpad(NumericFieldDetector.isPhoneField(inputType))
        } else if (bar.isNumpadOpen && (inputType and InputTypeGuard.TYPE_MASK_CLASS) == InputTypeGuard.TYPE_CLASS_TEXT) {
            bar.collapseDrawer()
        }
    }

    /** 123 keypad backspace: same path as the physical Backspace key (keeps autocorrect-undo working). */
    private fun numpadBackspace() {
        val ic = currentInputConnection ?: return
        val port = InputConnectionTextPort(ic)
        if (controller.onBackspace(port)) {
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(2, 0) ?: ""
        val count = if (before.length == 2 && Character.isSurrogatePair(before[0], before[1])) 2 else 1
        ic.deleteSurroundingText(count, 0)
    }

    /** 123 keypad Enter/Done: performs the field's IME action, falling back to a newline. */
    private fun numpadEnter() {
        val ic = currentInputConnection ?: return
        controller.onEnterBeforeDefault(InputConnectionTextPort(ic))
        if (!sendDefaultEditorAction(true)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        capturePrimaryClip()
        barView?.refreshClipboard()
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
        val movedExternally = keyRouter.onUpdateSelection(
            port = currentTextPort(),
            oldSelStart = oldSelStart,
            oldSelEnd = oldSelEnd,
            newSelStart = newSelStart,
            newSelEnd = newSelEnd,
            candidatesStart = candidatesStart,
            candidatesEnd = candidatesEnd,
        )
        if (movedExternally) {
            currentInputConnection?.finishComposingText()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ic = currentInputConnection ?: return super.onKeyDown(keyCode, event)
        updateModifierBadge(event)

        // Physical clipboard shortcuts: Ctrl+C / Ctrl+X / Ctrl+A / Ctrl+V / Ctrl+Z
        val shortcut = ClipboardShortcutHandler.match(
            keyCode = keyCode,
            ctrlPressed = event.isCtrlPressed,
            altPressed = event.isAltPressed,
            metaPressed = event.isMetaPressed,
        )
        if (shortcut != null) {
            barView?.collapseDrawer()
            return ClipboardShortcutHandler.handle(shortcut, InputConnectionEditTarget(ic))
        }

        // Never intercept other Ctrl or Meta shortcuts (launcher shortcuts etc.)
        if (event.isCtrlPressed || event.isMetaPressed) {
            return super.onKeyDown(keyCode, event)
        }

        // Pass through modifier keys, navigation, and hardware system keys untouched
        if (isPassThroughKey(keyCode)) {
            return super.onKeyDown(keyCode, event)
        }

        // Manage drawer visibility before routing the key
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> {
                if (!(barView?.isNumpadOpen == true && NumericFieldDetector.shouldAutoOpenNumpad(currentInputType))) {
                    barView?.collapseDrawer()
                }
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                barView?.collapseDrawer()
            }
            KeyEvent.KEYCODE_DEL -> Unit
            else -> {
                val unicode = event.getUnicodeChar(event.metaState)
                if (unicode > 0 && !Character.isISOControl(unicode)) {
                    val ch = unicode.toChar()
                    if (barView?.isNumpadOpen == true) {
                        if (NumericFieldDetector.shouldCollapseNumpadOnPhysicalChar(currentInputType, ch)) {
                            barView?.collapseDrawer()
                        }
                    } else {
                        barView?.collapseDrawer()
                    }
                }
            }
        }

        val handled = keyRouter.onKeyDown(
            port = InputConnectionTextPort(ic),
            key = PhysicalKeyRouter.KeyInput(
                keyCode = keyCode,
                unicodeChar = event.getUnicodeChar(event.metaState),
                shiftPressed = event.isShiftPressed,
                capsLockOn = event.isCapsLockOn,
                altPressed = event.isAltPressed,
                ctrlPressed = event.isCtrlPressed,
                metaPressed = event.isMetaPressed,
            ),
        )
        return if (handled) true else super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        updateModifierBadge(event)
        if (ClipboardShortcutHandler.match(keyCode, event.isCtrlPressed, event.isAltPressed, event.isMetaPressed) != null) {
            return true
        }
        if (keyRouter.onKeyUp(keyCode)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** Top-row Select All / Copy / Cut / Paste pills. Returns whether the editor handled it. */
    private fun performEditAction(action: ClipboardShortcut): Boolean {
        val ic = currentInputConnection ?: return false
        val target = InputConnectionEditTarget(ic)
        target.finishComposingAndResetState()
        var handled = target.performEditAction(action)
        if (action == ClipboardShortcut.PASTE && !handled) {
            val clip = target.readClipboardText()
            if (!clip.isNullOrEmpty()) {
                target.commitText(clip)
                handled = true
            }
        }
        target.finishComposingAndResetState()
        if (action == ClipboardShortcut.COPY || action == ClipboardShortcut.CUT) {
            barView?.postDelayed({
                capturePrimaryClip()
                barView?.refreshClipboard()
            }, 150L)
        }
        return handled
    }

    /** Paste pill / clipboard-history item. explicit text pastes that history entry directly. */
    private fun pasteFromBar(text: String?) {
        val ic = currentInputConnection ?: return
        ClipboardShortcutHandler.paste(InputConnectionEditTarget(ic), text)
        barView?.collapseDrawer()
    }

    private fun capturePrimaryClip() {
        val cm = clipboardManager ?: return
        try {
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val desc = clip.description
            val sensitive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            if (sensitive) {
                if (!lastSeenClipSensitive) {
                    lastSeenClipSensitive = true
                    lastSeenClip = null
                    clipboardHistory.record(null, sensitive = true)
                }
                return
            }
            val text = clip.getItemAt(0)?.coerceToText(this)?.toString()
            if (!text.isNullOrBlank() && (lastSeenClipSensitive || text != lastSeenClip)) {
                lastSeenClip = text
                lastSeenClipSensitive = false
                clipboardHistory.record(text, sensitive = false)
            }
        } catch (_: SecurityException) {
            // Clipboard not readable right now; keep existing history.
        }
    }

    private inner class InputConnectionEditTarget(
        private val ic: InputConnection,
    ) : ClipboardEditTarget {
        override fun finishComposingAndResetState() {
            controller.finishComposingForExternalAction(InputConnectionTextPort(ic))
        }

        override fun performEditAction(shortcut: ClipboardShortcut): Boolean {
            val id = when (shortcut) {
                ClipboardShortcut.COPY -> android.R.id.copy
                ClipboardShortcut.CUT -> android.R.id.cut
                ClipboardShortcut.PASTE -> android.R.id.paste
                ClipboardShortcut.SELECT_ALL -> android.R.id.selectAll
                ClipboardShortcut.UNDO -> android.R.id.undo
            }
            return ic.performContextMenuAction(id)
        }

        override fun readClipboardText(): CharSequence? {
            val cm = clipboardManager ?: return null
            return try {
                val clip = cm.primaryClip ?: return null
                if (clip.itemCount <= 0) null else clip.getItemAt(0)?.coerceToText(this@SidekickImeService)
            } catch (_: SecurityException) {
                null
            }
        }

        override fun commitText(text: CharSequence) {
            ic.commitText(text, 1)
        }
    }

    private fun updateModifierBadge(event: KeyEvent) {
        val shift = event.isShiftPressed
        val caps = event.isCapsLockOn
        barView?.updateModifierState(shift = shift, caps = caps)
    }

    private fun reloadPreferences() {
        val settings = prefsStore.loadSettings()
        controller.settings = settings
        spellEngine.setPersonalWords(
            if (dictionaryLoading) prefsStore.loadPersonalWordsDeferred() else prefsStore.loadPersonalWords()
        )
        textShortcutStore.replaceAll(prefsStore.loadTextShortcuts())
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
