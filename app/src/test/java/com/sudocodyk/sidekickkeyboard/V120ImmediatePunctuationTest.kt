package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class V120ImmediatePunctuationTest {
    companion object {
        private val engine by lazy {
            File("src/main/assets/en_words.tsv").inputStream().use { SpellEngine.loadFromStream(it) }
        }
        private val bigrams by lazy {
            File("src/main/assets/en_bigrams.tsv").inputStream().use { BigramPredictor.loadFromStream(it) }
        }
        private const val NORMAL = InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    private class Editor(
        inputType: Int = NORMAL,
        autoCap: Boolean = false,
        initial: String = "",
        val unreadable: Boolean = false,
    ) : TextPort {
        val sb = StringBuilder(initial)
        var cursor = initial.length
        var reads = 0
        var deletes = 0
        var now = 1000L
        var suggestions: SuggestionResult? = null
        val learned = mutableListOf<String>()
        val c = TypingSessionController(
            engine,
            clock = { now },
            onLearnPersonalWord = { learned.add(it) },
            onSuggestionsChanged = { suggestions = it },
            bigramPredictor = bigrams,
            textShortcutStore = TextShortcutStore(),
        )
        val router = PhysicalKeyRouter(c)

        init {
            c.settings = KeyboardSettings(autoCapitalize = autoCap)
            router.onStartInput(inputType, false, this)
        }

        val delayed = mutableListOf<List<Int>>()
        var delaySelections = false
        private fun notify(old: Int) {
            if (delaySelections) {
                delayed.add(listOf(old, cursor))
                return
            }
            router.onUpdateSelection(this, old, old, cursor, cursor, -1, -1)
        }

        override fun getTextBeforeCursor(n: Int): CharSequence {
            reads++
            if (unreadable) return ""
            return sb.substring(maxOf(0, cursor - n), cursor)
        }
        override fun setComposingText(text: CharSequence) = commitText(text)
        override fun commitText(text: CharSequence) {
            val old = cursor
            sb.insert(cursor, text)
            cursor += text.length
            notify(old)
        }
        override fun finishComposingText() {}
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            deletes++
            val old = cursor
            sb.delete(cursor, minOf(sb.length, cursor + afterLength))
            val start = maxOf(0, cursor - beforeLength)
            sb.delete(start, cursor)
            cursor = start
            notify(old)
        }

        fun key(code: Int, ch: Char? = null): Boolean {
            now += 100L
            val handled = router.onKeyDown(
                this,
                PhysicalKeyRouter.KeyInput(code, ch?.code ?: 0, shiftPressed = ch?.isUpperCase() == true),
            )
            if (!handled) {
                val old = cursor
                if (code == PhysicalKeyRouter.KEYCODE_DEL && cursor > 0) {
                    sb.deleteCharAt(cursor - 1)
                    cursor--
                } else if (code == PhysicalKeyRouter.KEYCODE_ENTER) {
                    sb.insert(cursor, '\n')
                    cursor++
                }
                notify(old)
            }
            router.onKeyUp(code)
            return handled
        }

        fun type(text: String): Editor {
            for (ch in text) when (ch) {
                ' ' -> key(PhysicalKeyRouter.KEYCODE_SPACE, ' ')
                '\b' -> key(PhysicalKeyRouter.KEYCODE_DEL)
                '\n' -> key(PhysicalKeyRouter.KEYCODE_ENTER)
                else -> key(29, ch)
            }
            return this
        }

        fun move(position: Int) {
            val old = cursor
            cursor = position
            notify(old)
        }

        fun flush() {
            for (d in delayed) router.onUpdateSelection(this, d[0], d[0], d[1], d[1], -1, -1)
            delayed.clear()
        }

        val text: String get() = sb.toString()
    }

    @Test
    fun finalPeriodAndColonCorrectImmediatelyBeforeAppSend() {
        val cases = linkedMapOf(
            "see you rhat." to "see you that.",
            "see rhat:" to "see that:",
            "see rhat..." to "see that...",
            "see dont." to "see don't.",
            "see omw." to "see On my way!.",
            "see lighting lanes." to "see lightning lanes.",
            "see the pop ip." to "see the pop up.",
        )
        val failures = mutableListOf<String>()
        for ((typed, want) in cases) {
            val got = Editor().type(typed).text
            if (got != want) failures.add(typed + " -> " + got + " (expected " + want + ")")
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertEquals("See you that.", Editor(autoCap = true).type("see you rhat.").text)
    }

    @Test
    fun nextLinkCharacterRestoresOriginalWordAndCapitalization() {
        for (input in listOf(
            "rhat.com", "rhat.2", "rhat:", "https://example.com", "youtu.be",
            "rhat.@example", "rhat:/path", "rhat._file", "rhat.-file",
            "lighting lanes.com", "omw.example",
        )) {
            // A trailing colon alone is sentence punctuation.
            if (input.endsWith(":")) continue
            assertEquals(input, input, Editor().type(input).text)
            // The sentence start remains on the preceding word; only the current token is restored.
            val expected = if (input == "lighting lanes.com") "Lighting lanes.com" else input
            assertEquals("auto-cap " + input, expected, Editor(autoCap = true).type(input).text)
        }
        assertEquals("Rhat.com", Editor(autoCap = true).type("Rhat.com").text)
        assertEquals("That...next", Editor(autoCap = true).type("rhat...next").text)
    }

    @Test
    fun restorationRequiresMatchingEditorText() {
        val e = Editor(autoCap = true).type("rhat.")
        assertEquals("That.", e.text)
        // Simulate the editor changing the text without reporting a selection change.
        e.sb.replace(0, e.sb.length, "Other.")
        e.cursor = e.sb.length
        val deletes = e.deletes
        e.type("c")
        assertEquals("Other.c", e.text)
        assertEquals(deletes, e.deletes)

        val unreadable = Editor(unreadable = true).type("rhat.")
        assertEquals("rhat.", unreadable.text)
        unreadable.type("com ")
        assertEquals("rhat.com ", unreadable.text)
    }

    @Test
    fun backspaceUndoEllipsesDoubleSpaceAndEmoticons() {
        assertEquals("see rhat.", Editor().type("see rhat.\b").text)
        assertEquals("see rhat.com", Editor().type("see rhat.\bcom").text)
        assertEquals("see rhat. ", Editor().type("see rhat. \b").text)
        assertEquals("see rhat:", Editor().type("see rhat:\b").text)
        assertEquals("see lighting lanes.", Editor().type("see lighting lanes.\b").text)

        val ellipsis = Editor().type("see rhat...")
        assertEquals("see that...", ellipsis.text)
        ellipsis.type("\b")
        assertEquals("see that..", ellipsis.text)
        ellipsis.type(". ")
        assertEquals("see that... ", ellipsis.text)

        assertEquals("see that.  ", Editor().type("see rhat.  ").text)
        assertEquals("see that. ", Editor().type("see rhat  ").text)
        assertEquals("That!", Editor(autoCap = true).type("rhat!").text)
        assertEquals("hi :) ", Editor().type("hi :) ").text)
        assertEquals("see that :) ", Editor().type("see rhat :) ").text)
        assertEquals("see that. :) ", Editor().type("see rhat. :) ").text)
        assertEquals("edit .gitignore ", Editor().type("edit .gitignore ").text)
    }

    @Test
    fun blockedFieldsKeepFinalPunctuationVerbatim() {
        val t = InputTypeGuard.TYPE_CLASS_TEXT
        for (variation in listOf(
            InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            InputTypeGuard.TYPE_TEXT_VARIATION_URI,
            InputTypeGuard.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        )) {
            val e = Editor(inputType = t or variation, autoCap = true).type("rhat. rhat: rhat.com")
            assertEquals("rhat. rhat: rhat.com", e.text)
            assertEquals(0, e.reads)
            assertEquals(0, e.deletes)
        }
    }
    @Test
    fun cursorChangesSendingAndDelayedSelectionUpdates() {
        val sent = Editor(autoCap = true).type("see you rhat.")
        val message = sent.text
        sent.c.finishComposingForExternalAction(sent)
        assertEquals("See you that.", message)
        assertEquals(message, sent.text)

        for (input in listOf("rhat.com ", "rhat@example.com ", "notes.txt ", "rhat:8080/path ", "youtu.be ")) {
            val e = Editor(autoCap = true)
            e.delaySelections = true
            for (ch in input) {
                e.type(ch.toString())
            }
            e.flush()
            assertEquals(input, input, e.text)
        }

        val lagged = Editor(autoCap = true)
        lagged.delaySelections = true
        for (ch in "rhat.com ") {
            lagged.type(ch.toString())
            if (lagged.delayed.size >= 3) lagged.flush()
        }
        lagged.flush()
        assertEquals("rhat.com ", lagged.text)

        val moved = Editor().type("see rhat.")
        moved.move(0)
        moved.type("x")
        assertEquals("xsee that.", moved.text)

        assertEquals("see that.\n", Editor().type("see rhat.\n").text)
    }
}
