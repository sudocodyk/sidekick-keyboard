package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.ClipboardEditTarget
import com.sudocodyk.sidekickkeyboard.engine.ClipboardShortcut
import com.sudocodyk.sidekickkeyboard.engine.ClipboardShortcutHandler
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ClipboardShortcutTest {

    private class FakeEditor(var pasteHandledByEditor: Boolean = true, var clipboard: String? = null) : ClipboardEditTarget {
        val calls = mutableListOf<String>()
        val committed = StringBuilder()

        override fun finishComposingAndResetState() {
            calls.add("finish")
        }

        override fun performEditAction(shortcut: ClipboardShortcut): Boolean {
            calls.add("action:$shortcut")
            return if (shortcut == ClipboardShortcut.PASTE) pasteHandledByEditor else true
        }

        override fun readClipboardText(): CharSequence? {
            calls.add("readClipboard")
            return clipboard
        }

        override fun commitText(text: CharSequence) {
            calls.add("commit:$text")
            committed.append(text)
        }
    }

    private class FakeTextPort : TextPort {
        val committed = StringBuilder()
        var composing: String = ""
        val fullText: String get() = committed.toString() + composing
        override fun getTextBeforeCursor(n: Int): CharSequence {
            val all = fullText
            return if (all.length <= n) all else all.substring(all.length - n)
        }
        override fun setComposingText(text: CharSequence) { composing = text.toString() }
        override fun commitText(text: CharSequence) { composing = ""; committed.append(text) }
        override fun finishComposingText() { committed.append(composing); composing = "" }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            if (composing.isNotEmpty()) finishComposingText()
            val del = minOf(beforeLength, committed.length)
            committed.delete(committed.length - del, committed.length)
        }
    }

    private lateinit var engine: SpellEngine

    @Before
    fun setUp() {
        val assetFile = listOf(
            File("src/main/assets/en_words.tsv"),
            File("app/src/main/assets/en_words.tsv"),
        ).first { it.isFile }
        engine = assetFile.inputStream().use { SpellEngine.loadFromStream(it) }
    }

    private fun route(key: Int, shortcut: ClipboardShortcut) {
        assertEquals(shortcut, ClipboardShortcutHandler.match(key, ctrlPressed = true, altPressed = false))
        val editor = FakeEditor()
        assertTrue(ClipboardShortcutHandler.handle(shortcut, editor))
        assertEquals(listOf("finish", "action:$shortcut", "finish"), editor.calls)
    }

    @Test
    fun ctrlCRoutesToCopy() = route(ClipboardShortcutHandler.KEYCODE_C, ClipboardShortcut.COPY)

    @Test
    fun ctrlXRoutesToCut() = route(ClipboardShortcutHandler.KEYCODE_X, ClipboardShortcut.CUT)

    @Test
    fun ctrlARoutesToSelectAll() = route(ClipboardShortcutHandler.KEYCODE_A, ClipboardShortcut.SELECT_ALL)

    @Test
    fun ctrlZRoutesToUndo() = route(ClipboardShortcutHandler.KEYCODE_Z, ClipboardShortcut.UNDO)

    @Test
    fun ctrlVRoutesToPasteWhenEditorHandlesIt() {
        assertEquals(ClipboardShortcut.PASTE, ClipboardShortcutHandler.match(ClipboardShortcutHandler.KEYCODE_V, true, false))
        val editor = FakeEditor(pasteHandledByEditor = true, clipboard = "clip")
        assertTrue(ClipboardShortcutHandler.handle(ClipboardShortcut.PASTE, editor))
        assertEquals(listOf("finish", "action:PASTE", "finish"), editor.calls)
        assertEquals("", editor.committed.toString())
    }

    @Test
    fun ctrlVFallsBackToCommittingClipboardWhenEditorReturnsFalse() {
        val editor = FakeEditor(pasteHandledByEditor = false, clipboard = "hello from clipboard")
        assertTrue(ClipboardShortcutHandler.handle(ClipboardShortcut.PASTE, editor))
        assertEquals("hello from clipboard", editor.committed.toString())
        assertEquals(listOf("finish", "action:PASTE", "readClipboard", "commit:hello from clipboard", "finish"), editor.calls)
    }

    @Test
    fun ctrlVFallbackWithEmptyClipboardCommitsNothingButStillHandlesKey() {
        val editor = FakeEditor(pasteHandledByEditor = false, clipboard = null)
        assertTrue(ClipboardShortcutHandler.handle(ClipboardShortcut.PASTE, editor))
        assertEquals("", editor.committed.toString())
    }

    @Test
    fun nonClipboardCombosAreNotIntercepted() {
        assertNull(ClipboardShortcutHandler.match(ClipboardShortcutHandler.KEYCODE_C, ctrlPressed = false, altPressed = false))
        assertNull(ClipboardShortcutHandler.match(ClipboardShortcutHandler.KEYCODE_V, ctrlPressed = true, altPressed = true))
        assertNull(ClipboardShortcutHandler.match(ClipboardShortcutHandler.KEYCODE_C, ctrlPressed = true, altPressed = false, metaPressed = true))
        assertNull(ClipboardShortcutHandler.match(30, ctrlPressed = true, altPressed = false))
    }

    @Test
    fun keyCodesMatchAndroidKeyEventConstants() {
        assertEquals(android.view.KeyEvent.KEYCODE_A, ClipboardShortcutHandler.KEYCODE_A)
        assertEquals(android.view.KeyEvent.KEYCODE_C, ClipboardShortcutHandler.KEYCODE_C)
        assertEquals(android.view.KeyEvent.KEYCODE_V, ClipboardShortcutHandler.KEYCODE_V)
        assertEquals(android.view.KeyEvent.KEYCODE_X, ClipboardShortcutHandler.KEYCODE_X)
        assertEquals(android.view.KeyEvent.KEYCODE_Z, ClipboardShortcutHandler.KEYCODE_Z)
    }

    @Test
    fun barPasteWithExplicitHistoryItemCommitsThatItem() {
        val editor = FakeEditor(pasteHandledByEditor = true, clipboard = "current")
        ClipboardShortcutHandler.paste(editor, "older item")
        assertEquals("older item", editor.committed.toString())
        assertFalse(editor.calls.contains("action:PASTE"))
    }

    @Test
    fun barPasteWithoutExplicitItemUsesEditorPasteThenFallback() {
        val handled = FakeEditor(pasteHandledByEditor = true, clipboard = "current")
        ClipboardShortcutHandler.paste(handled, null)
        assertEquals("", handled.committed.toString())

        val fallback = FakeEditor(pasteHandledByEditor = false, clipboard = "current")
        ClipboardShortcutHandler.paste(fallback, null)
        assertEquals("current", fallback.committed.toString())
    }

    @Test
    fun clipboardActionCommitsComposingWordAsTypedAndClearsSuggestions() {
        var suggestions: Any? = "unset"
        val controller = TypingSessionController(engine, onSuggestionsChanged = { suggestions = it })
        controller.settings = KeyboardSettings()
        val port = FakeTextPort()
        "hell".forEach { controller.onWordChar(port, it, false) }
        assertEquals("Hell", controller.composingWord)

        controller.finishComposingForExternalAction(port)
        assertEquals("", controller.composingWord)
        assertEquals("Hell", port.committed.toString())
        assertNull(suggestions)
    }

    @Test
    fun typingAfterPasteDoesNotTriggerDoubleSpacePeriod() {
        val controller = TypingSessionController(engine, clock = { 1_000L })
        val port = FakeTextPort()
        "hi".forEach { controller.onWordChar(port, it, false) }
        controller.onSpace(port)
        assertEquals("Hi ", port.fullText)

        controller.finishComposingForExternalAction(port)
        port.commitText("pasted ")
        controller.finishComposingForExternalAction(port)

        controller.onSpace(port)
        assertEquals("Hi pasted  ", port.fullText)
    }

    @Test
    fun backspaceAfterClipboardActionDoesNotUndoEarlierAutocorrect() {
        val controller = TypingSessionController(engine)
        val port = FakeTextPort()
        "teh".forEach { controller.onWordChar(port, it, false) }
        controller.onSpace(port)
        val afterAutocorrect = port.fullText
        assertEquals("The ", afterAutocorrect)

        controller.finishComposingForExternalAction(port)
        assertFalse(controller.onBackspace(port))
        assertEquals(afterAutocorrect, port.fullText)
    }
}
