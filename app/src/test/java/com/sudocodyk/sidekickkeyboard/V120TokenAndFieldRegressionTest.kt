package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class V120TokenAndFieldRegressionTest {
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
    fun linksEmailsDomainsPathsFilesAndHandlesRemainLiteral() {
        val tokens = listOf(
            "https://www.disney.com",
            "http://example.com",
            "www.disney.com",
            "disney.com",
            "guest@icloud.com",
            "guest@gmail.com",
            "rhat.teh@example.com",
            "photo.jpg",
            "notes.txt",
            "archive.tar.gz",
            "image.webp",
            "youtu.be",
            "bit.ly",
            "rhat.com",
            "teh.jpg",
            "teh@example.com",
            "teh/rhat",
            "teh\\rhat\\ans",
            "teh:rhat",
            "https://example.com/rhat/teh?query=ans",
            "https://example.com:8080/teh#rhat",
            "/home/teh/rhat",
            "~/.config",
            ".gitignore",
            "@rhat",
            "@parkfan",
            "#teh",
            "#epcot",
            "teh_rhat",
            "mailto:teh@example.com",
            "teh.omw",
            "60fps",
        )
        val failures = mutableListOf<String>()
        for (token in tokens) {
            for (autoCap in listOf(false, true)) {
                for (ending in listOf(" ", "\n", ", ", "! ")) {
                    val input = token + ending
                    val actual = Editor(autoCap = autoCap).type(input).text
                    if (actual != input) failures.add("start autoCap=" + autoCap + " [" + input + "] -> [" + actual + "]")
                }
                val middle = Editor(autoCap = autoCap).type("see " + token + " rhat ").text
                val wantMiddle = (if (autoCap) "See " else "see ") + token + " that "
                if (middle != wantMiddle) failures.add("middle autoCap=" + autoCap + " [" + middle + "] != [" + wantMiddle + "]")
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun structuredTokensInsideBracketsAndExistingTextRemainLiteral() {
        assertEquals("(rhat.com) ", Editor().type("(rhat.com) ").text)
        assertEquals("\"teh@example.com\" ", Editor().type("\"teh@example.com\" ").text)
        assertEquals("www.rhat ", Editor(initial = "www.").type("rhat ").text)
        assertEquals("photo.jpg. ", Editor(autoCap = true).type("photo.jpg. ").text)
        assertEquals("Youtu.be ", Editor(autoCap = true).type("Youtu.be ").text)
        assertEquals("hello world ", Editor().type("hello world ").text)

        val words = InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_WORDS
        assertEquals("www.disney.com ", Editor(inputType = words, autoCap = true).type("www.disney.com ").text)
    }

    @Test
    fun normalSentencePunctuationStillCorrects() {
        assertEquals("see that. the end", Editor().type("see rhat. the end").text)
        assertEquals("See that. The end ", Editor(autoCap = true).type("see rhat. the end ").text)
        assertEquals("see that. ", Editor().type("see rhat. ").text)
        assertEquals("see that: ", Editor().type("see rhat: ").text)
        assertEquals("see that,\n", Editor().type("see rhat,\n").text)
        assertEquals("see that.\n", Editor().type("see rhat.\n").text)
        assertEquals("see that... ", Editor().type("see rhat... ").text)
        assertEquals("(see that.) ", Editor().type("(see rhat.) ").text)
        assertEquals("see that? ", Editor().type("see rhat? ").text)
        assertEquals("see don't. ", Editor().type("see dont. ").text)
        assertEquals("see lightning lanes. ", Editor().type("see lighting lanes. ").text)
        assertEquals("see the pop up. ", Editor().type("see the pop ip. ").text)
        assertEquals("The ", Editor(autoCap = true).type("teh ").text)
        assertEquals("Hello. ", Editor(autoCap = true).type("hello. ").text)
    }

    @Test
    fun deferredPunctuationCanBeUndoneOrDeleted() {
        assertEquals("see rhat. ", Editor().type("see rhat. \b").text)
        // Backspace immediately after the correction undoes it and keeps the period.
        assertEquals("see rhat.", Editor().type("see rhat.\b").text)
        assertEquals("see rhat", Editor().type("see rhat.\b\b").text)
        assertEquals("see that", Editor().type("see that.\b").text)

        val e = Editor().type("see rhat.")
        e.move(0)
        // The cursor is elsewhere; do not rewrite the earlier word.
        e.c.onSpace(e)
        assertEquals(" see that.", e.text)
    }

    @Test
    fun passwordEmailUrlAndNumericFieldsStayVerbatimWithoutReading() {
        val t = InputTypeGuard.TYPE_CLASS_TEXT
        val fields = listOf(
            InputTypeGuard.TYPE_NULL,
            InputTypeGuard.TYPE_CLASS_NUMBER,
            InputTypeGuard.TYPE_CLASS_PHONE,
            InputTypeGuard.TYPE_CLASS_DATETIME,
            InputTypeGuard.TYPE_CLASS_NUMBER or InputTypeGuard.TYPE_NUMBER_VARIATION_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_URI,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            t or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
        val sample = "rhat ans im omw ! pass : 123  lighting lanes. photo.jpg hi :) x ? y ; z ,\n"
        for (field in fields) {
            val e = Editor(inputType = field, autoCap = true).type(sample)
            val label = "field 0x" + field.toString(16)
            assertEquals(label, sample, e.text)
            e.c.onWordChar(e, 'a', false)
            e.c.onPickSuggestion(e, SuggestionPill("that", "that", false))
            e.c.onInsertBarText(e, "paste")
            assertFalse(label, e.c.onBackspace(e))
            assertEquals(label, sample + "apaste", e.text)
            assertEquals(label, 0, e.reads)
            assertEquals(label, 0, e.deletes)
            assertTrue(label, e.learned.isEmpty())
            assertNull(label, e.suggestions)
        }
    }

    @Test
    fun filterFieldsAreNotAutomaticallyChanged() {
        val filter = InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_FILTER
        val sample = "rhat ans im ! pass : 123  hello . end\n"
        val e = Editor(inputType = filter, autoCap = true).type(sample)
        assertEquals(sample, e.text)
        assertEquals(0, e.deletes)

        val pick = Editor(inputType = filter).type("rhat")
        pick.c.onPickSuggestion(pick, SuggestionPill("that", "that", false))
        assertEquals("that ", pick.text)
    }

    @Test
    fun switchingFromNormalToPasswordFieldDropsPendingEdits() {
        val e = Editor(autoCap = true).type("rhat.")
        val before = e.text
        e.reads = 0
        e.deletes = 0
        e.router.onStartInput(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            false,
            e,
        )
        e.type(" x ! ")
        assertEquals(before + " x ! ", e.text)
        assertEquals(0, e.reads)
        assertEquals(0, e.deletes)
    }

    @Test
    fun attractionNamesSunoAndCasualWordsArePreserved() {
        val words = listOf(
            "soarin", "Soarin", "soarin'", "suno", "Suno",
            "epcot", "fantasmic", "tiana", "tiana's", "pandora", "kilimanjaro",
            "tron", "slinky", "aerosmith", "remy", "toontown", "tomorrowland",
            "fantasyland", "adventureland", "frontierland", "zootopia",
            "muppetvision", "philharmagic", "figment", "magicband", "peoplemover",
            "lightcycle", "chewbacca", "batuu", "grogu", "barnstormer", "ratatouille",
            "fomo", "insta", "welp", "lowkey",
        )
        val failures = mutableListOf<String>()
        for (w in words) {
            val actual = Editor().type("see " + w + " ").text
            if (actual != "see " + w + " ") failures.add(w + " -> " + actual)
            val initial = Editor(autoCap = true).type(w + " ").text
            val expected = w[0].uppercaseChar() + w.substring(1) + " "
            if (initial != expected) failures.add("initial " + w + " -> " + initial)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        val (kept, dropped) = LearnedTypoFilter.migrate(setOf("soarin", "suno", "rhat"), engine)
        assertTrue(kept.containsAll(setOf("soarin", "suno")))
        assertTrue(dropped.contains("rhat"))
    }

    @Test
    fun emoticonsAndDotFilesKeepTheirSpace() {
        for (emoticon in listOf(":)", ":(", ":D", ":P", ":'(", ":-)", ";)", ";D", ";(", ":/")) {
            assertEquals(emoticon, "hi " + emoticon + " ", Editor().type("hi " + emoticon + " ").text)
        }
        assertEquals("Hi :) ", Editor(autoCap = true).type("hi :) ").text)
        assertEquals("edit .gitignore ", Editor().type("edit .gitignore ").text)
        assertEquals("ratio 2 : 1 ", Editor().type("ratio 2 : 1 ").text)
        assertEquals("hello. next ", Editor().type("hello . next ").text)
        assertEquals("hello: next ", Editor().type("hello : next ").text)
        assertEquals("hello, next ", Editor().type("hello , next ").text)
        assertEquals("hello! next ", Editor().type("hello ! next ").text)
    }

    @Test
    fun unreadableEditorDoesNotCapitalizeEveryWord() {
        val e = Editor(autoCap = true, unreadable = true).type("hello there rhat ans. next one")
        assertEquals("Hello there rhat ans. Next one", e.text)
        assertEquals(0, e.deletes)
    }

    @Test
    fun veryLongUnknownWordsAreLeftAlone() {
        val longWord = "qzx".repeat(40)
        val result = engine.suggest(longWord)
        assertFalse(result.willAutocorrect)
        assertEquals(longWord, result.primary)
        assertEquals(longWord + " ", Editor().type(longWord + " ").text)
    }

    @Test
    fun repeatedBackspaceReleasesKeyUpWhenLastRepeatWasNotConsumed() {
        val e = Editor().type("a")
        val del = PhysicalKeyRouter.KeyInput(PhysicalKeyRouter.KEYCODE_DEL, 0)
        assertTrue(e.router.onKeyDown(e, del))
        assertFalse(e.router.onKeyDown(e, del))
        assertFalse(e.router.onKeyUp(PhysicalKeyRouter.KEYCODE_DEL))
    }
}
