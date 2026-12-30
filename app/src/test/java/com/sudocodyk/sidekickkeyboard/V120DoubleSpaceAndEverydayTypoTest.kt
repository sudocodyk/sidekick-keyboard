package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class V120DoubleSpaceAndEverydayTypoTest {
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

        private fun notify(old: Int) {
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

        val text: String get() = sb.toString()
    }

    @Test
    fun doubleSpaceWorksAfterAutocorrectedWordsAndShortcuts() {
        val cases = linkedMapOf(
            "rhat" to "That",
            "wjhen" to "When",
            "doible" to "Double",
            "rhe" to "The",
            "spave" to "Space",
            "tpos" to "Typos",
            "dont" to "Don't",
        )
        for ((typed, corrected) in cases) {
            assertEquals(typed, corrected + ". ", Editor(autoCap = true).type(typed + "  ").text)
        }
        assertEquals("lightning lanes. ", Editor().type("lighting lanes  ").text)
        assertEquals("On my way!  ", Editor().type("omw  ").text)
    }

    @Test
    fun doubleSpaceWorksAfterClosingCharactersEmojiAndNumbers() {
        val endings = listOf(
            "(fun)", "\"hello\"", "\u201Chello\u201D", "\u2018hello\u2019", "dogs'",
            "[done]", "{done}", "\u00ABhello\u00BB", "2026", "60fps", "50%",
            "\uD83D\uDE00", "\uD83D\uDC4D\uD83C\uDFFD", "\u2764\uFE0F",
            "\uD83C\uDDFA\uD83C\uDDF8", "\uD83D\uDC69\u200D\uD83D\uDCBB", "1\uFE0F\u20E3",
        )
        for (ending in endings) {
            val e = Editor(initial = "see " + ending).type("  ")
            assertEquals(ending, "see " + ending + ". ", e.text)

            val inserted = Editor()
            inserted.c.onInsertBarText(inserted, ending)
            inserted.type("  ")
            assertEquals("inserted " + ending, ending + ". ", inserted.text)
        }
        assertEquals("(fun). ", Editor().type("(fun)  ").text)
        assertEquals("\"hello\". ", Editor().type("\"hello\"  ").text)
        assertEquals("room 2026. ", Editor().type("room 2026  ").text)
        assertEquals("see disney.com. ", Editor().type("see disney.com  ").text)
    }

    @Test
    fun doubleSpaceWorksAfterPickingSuggestions() {
        val pick = Editor().type("rhat")
        pick.c.onPickSuggestion(pick, SuggestionPill("that", "that", false))
        pick.type(" ")
        assertEquals("that. ", pick.text)

        val prediction = Editor(initial = "hello ")
        prediction.c.onPickSuggestion(prediction, SuggestionPill("world", "world", false))
        prediction.type(" ")
        assertEquals("hello world. ", prediction.text)

        val emoji = Editor()
        emoji.c.onPickSuggestion(emoji, SuggestionPill("\uD83D\uDE00", "\uD83D\uDE00", false))
        emoji.type(" ")
        assertEquals("\uD83D\uDE00. ", emoji.text)
    }

    @Test
    fun doubleSpaceWorksWithDelayedSelectionUpdatesAndRestarts() {
        for (lag in 0..5) {
            var now = 1000L
            val c = TypingSessionController(engine, clock = { now })
            val router = PhysicalKeyRouter(c)
            val text = StringBuilder()
            val pending = ArrayList<Pair<Int, Int>>()
            val port = object : TextPort {
                override fun getTextBeforeCursor(n: Int): CharSequence =
                    text.substring(maxOf(0, text.length - n))
                override fun setComposingText(s: CharSequence) = commitText(s)
                override fun commitText(s: CharSequence) {
                    val old = text.length
                    text.append(s)
                    pending.add(old to text.length)
                }
                override fun finishComposingText() {}
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                    val old = text.length
                    text.delete(maxOf(0, text.length - beforeLength), text.length)
                    pending.add(old to text.length)
                }
            }
            c.settings = KeyboardSettings(autoCapitalize = false)
            router.onStartInput(NORMAL, false, port)
            for (ch in "see rhat  ") {
                now += 150
                val code = if (ch == ' ') PhysicalKeyRouter.KEYCODE_SPACE else 29
                router.onKeyDown(port, PhysicalKeyRouter.KeyInput(code, ch.code))
                router.onKeyUp(code)
                while (pending.size > lag) {
                    val (old, next) = pending.removeAt(0)
                    router.onUpdateSelection(port, old, old, next, next, -1, -1)
                }
            }
            assertEquals("lag " + lag, "see that. ", text.toString())
        }

        val restart = Editor().type("hello ")
        restart.router.onStartInput(NORMAL, true, restart)
        restart.type(" ")
        assertEquals("hello. ", restart.text)
    }

    @Test
    fun doubleSpaceWorksAfterTappingCursorIntoExistingText() {
        val e = Editor(initial = "hello there, see world").type("")
        e.move(5)
        e.type("  ")
        assertEquals("hello.  there, see world", e.text)

        val typedThenMoved = Editor().type("first second")
        typedThenMoved.move(5)
        typedThenMoved.type("  ")
        assertEquals("first.  second", typedThenMoved.text)

        val afterSpace = Editor(initial = "hello there")
        afterSpace.move(5)
        afterSpace.router.onStartInput(NORMAL, false, afterSpace)
        afterSpace.type("  ")
        assertEquals("hello.  there", afterSpace.text)
    }

    @Test
    fun doubleSpaceUsesGenerousTimingWindow() {
        for (delay in listOf(100L, 700L, 1000L, 1500L, 2000L)) {
            val e = Editor().type("hello ")
            e.now += delay - 100L
            e.type(" ")
            assertEquals("delay " + delay, "hello. ", e.text)
        }
        val late = Editor().type("hello ")
        late.now += 5000L
        late.type(" ")
        assertEquals("hello  ", late.text)
    }

    @Test
    fun doubleSpaceDoesNotDuplicateExistingPunctuationOrIndentation() {
        val endings = listOf(
            ".", "!", "?", "...", "\u2026", ",", ";", ":",
            ".\"", "!)", "?\u201D", "(", 
        )
        for (ending in endings) {
            val initial = "hello" + ending
            val e = Editor(initial = initial).type("  ")
            assertEquals(initial, initial + "  ", e.text)
        }
        assertEquals("hello.  ", Editor().type("hello.  ").text)
        assertEquals("hello!  ", Editor().type("hello!  ").text)
        assertEquals("hello?  ", Editor().type("hello?  ").text)
        assertEquals("  ", Editor().type("  ").text)
        assertEquals("hello\n  ", Editor(initial = "hello\n").type("  ").text)
        assertEquals("hello.   ", Editor().type("hello    ").text)
        val undo = Editor().type("hello  \b")
        assertEquals("hello ", undo.text)
    }

    @Test
    fun doubleSpaceRemainsDisabledInBlockedFieldsAndWhenSettingIsOff() {
        val t = InputTypeGuard.TYPE_CLASS_TEXT
        val fields = listOf(
            InputTypeGuard.TYPE_NULL,
            InputTypeGuard.TYPE_CLASS_NUMBER,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_URI,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_FILTER,
        )
        for (field in fields) {
            for (initial in listOf("hello", "(fun)", "2026", "\uD83D\uDE00")) {
                val e = Editor(inputType = field, initial = initial).type("  ")
                assertEquals(initial + "  ", e.text)
                assertEquals(0, e.deletes)
                if (field != (t or InputTypeGuard.TYPE_TEXT_VARIATION_FILTER)) assertEquals(0, e.reads)
            }
        }
        val off = Editor()
        off.c.settings = KeyboardSettings(doubleSpacePeriod = false, autoCapitalize = false)
        off.type("hello  (fun)  ")
        assertEquals("hello  (fun)  ", off.text)
    }

    @Test
    fun requiredAndSimilarEverydayTyposCorrectThroughKeyPath() {
        val cases = linkedMapOf(
            "wjhen" to "when",
            "doible" to "double",
            "rhe" to "the",
            "spave" to "space",
            "tpos" to "typos",
            "tjank" to "thank",
            "whwre" to "where",
            "becuase" to "because",
            "mny" to "many",
            "shp" to "shop",
            "tite" to "title",
            "moch" to "much",
            "thav" to "that",
            "swrong" to "wrong",
            "thankm" to "thank",
            "primqy" to "primary",
        )
        val failures = mutableListOf<String>()
        for ((typed, want) in cases) {
            val actual = Editor().type("see " + typed + " ").text
            if (actual != "see " + want + " ") failures.add(typed + " -> " + actual + " (expected " + want + ")")
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())

        val sentence = Editor(autoCap = true).type("Sometimes it doesn't put a period wjhen I doible press rhe spave bar. Also those are some every day tpos  ")
        assertTrue(sentence.text, sentence.text.contains("when I double press the space bar."))
        assertTrue(sentence.text, sentence.text.endsWith("typos. "))
    }

    @Test
    fun standaloneDevAndExistingProtectedWordsRemain() {
        for (w in listOf("dev", "devs", "Dev", "zelle", "soarin", "suno", "margs", "tho", "lol")) {
            assertEquals(w, "see " + w + " ", Editor().type("see " + w + " ").text)
        }
        assertEquals("Dev ", Editor(autoCap = true).type("dev ").text)
    }
    @Test
    fun physicalKeyboardSlipsAreCorrectedThroughKeyPath() {
        val cases = linkedMapOf(
            "hlme" to "home",
            "leter" to "letter",
            "wjhen" to "when",
            "lettter" to "letter",
            "tommorrow" to "tomorrow",
            "THe" to "The",
            "heLlo" to "hello",
            "hellO" to "hello",
        )
        val failures = mutableListOf<String>()
        for ((typed, want) in cases) {
            val got = Editor().type("see " + typed + " ").text
            if (got != "see " + want + " ") failures.add(typed + " -> " + got + " (expected " + want + ")")
        }
        for (word in listOf("iPhone", "myApp", "camelCase", "YouTube", "macOS", "McDonald", "NASA")) {
            val got = Editor().type("see " + word + " ").text
            if (got != "see " + word + " ") failures.add("protected " + word + " -> " + got)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun accidentalAltInsideWordUsesPhysicalKeyButProtectsLinks() {
        fun altP(e: Editor, symbol: Char) {
            e.router.onKeyDown(e, PhysicalKeyRouter.KeyInput(29 + ('p' - 'a'), symbol.code, altPressed = true))
        }
        val e = Editor().type("hel")
        altP(e, '8')
        e.type("ful ")
        assertEquals("helpful ", e.text)

        val literal = "hel" + '$' + "ful "
        val undo = Editor().type("hel")
        altP(undo, '$')
        undo.type("ful \b")
        assertEquals(literal, undo.text)

        val password = Editor(
            inputType = InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD
        ).type("hel")
        altP(password, '$')
        password.type("ful ")
        assertEquals(literal, password.text)
        assertEquals(0, password.reads)

        val link = Editor().type("www.hel")
        altP(link, '$')
        link.type("ful ")
        assertEquals("www." + literal, link.text)

        assertEquals("hel8ful ", Editor().type("hel8ful ").text)
    }

    @Test
    fun missedAndStraySpacesAreCorrectedConservatively() {
        assertEquals("see the car ", Editor().type("see thecar ").text)
        assertEquals("see together ", Editor().type("see toget her ").text)
        assertEquals("see tomorrow ", Editor().type("see tomor row ").text)
        assertEquals("see every day ", Editor().type("see every day ").text)
        assertEquals("see egg nog ", Editor().type("see egg nog ").text)
    }
}
