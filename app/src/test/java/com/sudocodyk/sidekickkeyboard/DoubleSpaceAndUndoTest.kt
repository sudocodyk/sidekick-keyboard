package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class DoubleSpaceAndUndoTest {

    private class FakeTextPort : TextPort {
        private val committed = StringBuilder()
        private var composing: String = ""

        val fullText: String get() = committed.toString() + composing

        override fun getTextBeforeCursor(n: Int): CharSequence {
            val all = fullText
            return if (all.length <= n) all else all.substring(all.length - n)
        }

        override fun setComposingText(text: CharSequence) {
            composing = text.toString()
        }

        override fun commitText(text: CharSequence) {
            composing = ""
            committed.append(text)
        }

        override fun finishComposingText() {
            committed.append(composing)
            composing = ""
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            if (composing.isNotEmpty()) {
                finishComposingText()
            }
            val del = minOf(beforeLength, committed.length)
            committed.delete(committed.length - del, committed.length)
        }
    }

    private lateinit var engine: SpellEngine
    private lateinit var port: FakeTextPort
    private lateinit var controller: TypingSessionController
    private var nowMs: Long = 1_000L
    private val learned = mutableListOf<String>()

    @Before
    fun setUp() {
        val assetFile = listOf(
            File("src/main/assets/en_words.tsv"),
            File("app/src/main/assets/en_words.tsv"),
        ).first { it.isFile }
        engine = assetFile.inputStream().use { SpellEngine.loadFromStream(it) }
        port = FakeTextPort()
        nowMs = 1_000L
        learned.clear()
        controller = TypingSessionController(
            spellEngine = engine,
            clock = { nowMs },
            onLearnPersonalWord = { learned.add(it) },
        )
    }

    private fun typeWord(word: String, shiftHeld: Boolean = false) {
        for (ch in word) {
            controller.onWordChar(port, ch, shiftHeld)
            nowMs += 40L
        }
    }

    @Test
    fun doubleSpaceInsertsPeriodAndArmsAutoCap() {
        typeWord("hello")
        controller.onSpace(port)
        nowMs += 200L
        controller.onSpace(port)
        assertEquals("Hello. ", port.fullText)

        typeWord("world")
        assertEquals("Hello. World", port.fullText)
    }

    @Test
    fun doubleSpaceOutsideWindowDoesNotInsertPeriod() {
        typeWord("hello")
        controller.onSpace(port)
        nowMs += 5000L // outside the two-second window
        controller.onSpace(port)
        assertEquals("Hello  ", port.fullText)
    }

    @Test
    fun doubleSpaceDoesNotTriggerAfterPunctuationOrWhitespace() {
        typeWord("hello")
        controller.onPunctuationOrSymbol(port, '!')
        controller.onSpace(port)
        nowMs += 150L
        controller.onSpace(port)
        assertEquals("Hello!  ", port.fullText)
    }

    @Test
    fun doubleSpaceTriggersAfterDigitsAndClosingParen() {
        port.commitText("Epcot 2026")
        controller.onSpace(port)
        nowMs += 150L
        controller.onSpace(port)
        assertEquals("Epcot 2026. ", port.fullText)

        val port2 = FakeTextPort()
        port2.commitText("(fun)")
        controller.onSpace(port2)
        nowMs += 150L
        controller.onSpace(port2)
        assertEquals("(fun). ", port2.fullText)
    }

    @Test
    fun backspaceRevertsDoubleSpacePeriodInOneTap() {
        typeWord("hello")
        controller.onSpace(port)
        nowMs += 150L
        controller.onSpace(port)
        assertEquals("Hello. ", port.fullText)

        assertTrue(controller.onBackspace(port))
        assertEquals("Hello ", port.fullText)
    }

    @Test
    fun backspaceRevertsAutocorrectAndLearnsPersonalWord() {
        // Start with a word so next word isn't auto-capped
        typeWord("see")
        controller.onSpace(port)
        nowMs += 800L

        typeWord("qwerrty")
        controller.onSpace(port)
        assertEquals("See qwerty ", port.fullText)

        // One Backspace reverts to "qwerrty " but does not learn it yet
        assertTrue(controller.onBackspace(port))
        assertEquals("See qwerrty ", port.fullText)
        assertTrue("one undo must not learn", learned.none { it.equals("qwerrty", true) })

        // Typing it again is corrected again, because one undo did not learn it.
        nowMs += 800L
        typeWord("qwerrty")
        controller.onSpace(port)
        assertEquals("See qwerrty qwerty ", port.fullText)
    }

    @Test
    fun autocorrectOnPunctuationAndBackspaceUndo() {
        typeWord("im")
        controller.onSpace(port)
        typeWord("dont")
        controller.onPunctuationOrSymbol(port, '!')
        assertEquals("I'm don't!", port.fullText)

        assertTrue(controller.onBackspace(port))
        assertEquals("I'm dont!", port.fullText)
    }

    @Test
    fun standaloneIAndSentenceAutoCapitalization() {
        typeWord("i")
        controller.onSpace(port)
        typeWord("think")
        controller.onSpace(port)
        typeWord("i")
        controller.onSpace(port)
        typeWord("like")
        controller.onSpace(port)
        typeWord("epcot")
        controller.onPunctuationOrSymbol(port, '?')
        controller.onSpace(port)
        typeWord("yes")
        assertEquals("I think I like epcot? Yes", port.fullText)
    }

    @Test
    fun disablingSettingsTurnsOffFeaturesCleanly() {
        controller.settings = KeyboardSettings(
            doubleSpacePeriod = false,
            autocorrectOnSpace = false,
            autoCapitalize = false,
            smartContractions = false,
        )
        typeWord("im")
        controller.onSpace(port)
        nowMs += 150L
        controller.onSpace(port)
        typeWord("teh")
        controller.onSpace(port)
        assertEquals("im  teh ", port.fullText)
    }
}
