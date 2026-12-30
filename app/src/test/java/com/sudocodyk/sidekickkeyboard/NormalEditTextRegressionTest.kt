package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NormalEditTextRegressionTest {
    companion object {
        private val engine by lazy {
            File("src/main/assets/en_words.tsv").inputStream().use { SpellEngine.loadFromStream(it) }
        }
    }

    private class Editor(val versionEngine: SpellEngine, autoCap: Boolean = false) : TextPort {
        val sb = StringBuilder()
        var cursor = 0
        var compStart = -1
        var compEnd = -1
        var lastCursor = 0
        var now = 1000L
        val c = TypingSessionController(versionEngine, clock = { now })
        val router = PhysicalKeyRouter(c)
        init {
            c.settings = KeyboardSettings(autoCapitalize = autoCap)
            c.resetSession(InputTypeGuard.evaluate(InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_SENTENCES))
        }

        override fun getTextBeforeCursor(n: Int): CharSequence = sb.substring(maxOf(0, cursor - n), cursor)

        private fun replace(a: Int, b: Int, text: CharSequence): Int {
            sb.replace(a, b, text.toString())
            cursor = a + text.length
            return cursor
        }
        override fun setComposingText(text: CharSequence) {
            val a = if (compStart >= 0) compStart else cursor
            val b = if (compStart >= 0) compEnd else cursor
            replace(a, b, text)
            if (text.isEmpty()) { compStart = -1; compEnd = -1 }
            else { compStart = a; compEnd = cursor }
        }
        override fun commitText(text: CharSequence) {
            val a = if (compStart >= 0) compStart else cursor
            val b = if (compStart >= 0) compEnd else cursor
            replace(a, b, text)
            compStart = -1; compEnd = -1
        }
        override fun finishComposingText() { compStart = -1; compEnd = -1 }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            val a = maxOf(0, cursor - beforeLength)
            val b = minOf(sb.length, cursor + afterLength)
            sb.delete(a, b)
            cursor = a
            if (compStart >= 0) {
                if (compStart >= b) { compStart -= b - a; compEnd -= b - a }
            }
        }

        fun notifyEditor() {
            val old = lastCursor
            lastCursor = cursor
            router.onUpdateSelection(this, old, old, cursor, cursor, compStart, compEnd)
        }

        fun key(code: Int, ch: Char? = null, shift: Boolean = false, alt: Boolean = false, enterSends: Boolean = false): Boolean {
            now += 1000L
            val unicode = ch?.code ?: 0
            
            var handled = router.onKeyDown(this, PhysicalKeyRouter.KeyInput(code, unicode, shiftPressed = shift, altPressed = alt))
            if (!handled) {
                if (code == 67 && cursor > 0) { sb.deleteCharAt(cursor - 1); cursor-- }
                if (code == 66) {
                    if (enterSends) { sb.setLength(0); cursor = 0 }
                    else { sb.insert(cursor, '\n'); cursor++ }
                }
            } else router.onKeyUp(code)

            notifyEditor()
            return handled
        }

        fun type(text: String) {
            for (ch in text) when (ch) {
                ' ' -> key(62, ' ')
                '\b' -> key(67)
                else -> key(29 + (ch.lowercaseChar() - 'a').coerceIn(0, 25), ch, shift = ch.isUpperCase())
            }
        }
        val text: String get() = sb.toString()
    }

    @Test
    fun normalSynchronousEditTextCorrectsAndKeysMatchPreviousBehavior() {
        val results = linkedMapOf<String, String>()
        fun scenario(name: String, autoCap: Boolean = false, block: (Editor) -> Unit) {
            val e = Editor(engine, autoCap)
            block(e)
            results[name] = e.text.replace("\n", "\\n")
        }
        scenario("space") { it.type("i want rhat ans those cards. ") }
        scenario("punctuation") { it.type("see teh, ans csrds. ") }
        scenario("middle of field") {
            it.sb.append(" before after"); it.cursor = 7; it.lastCursor = 7
            it.type("teh ")
        }
        scenario("shift") {
            it.type("see ")
            it.key(29, 'A', shift = true)
            it.type("nd see ")
            it.key(59) // shift itself
            it.type("ted")
            it.key(67)
            it.type("am ")
        }
        scenario("shift disables autocap") {
            it.type("hello ")
            it.key(29, 'a', shift = true)
            it.type("b ")
            it.key(30, 'b', shift = false)
        }
        scenario("alt symbols") {
            it.type("see ")
            it.key(44, '@', alt = true)
            it.key(8, '1', alt = true)
            it.key(16, '#', alt = true)
            it.type(" world ")
        }
        scenario("alt punctuation corrects") {
            it.type("see teh")
            it.key(16, '.', alt = true)
            // A period followed by a space is a sentence ending.
            it.type(" ")
        }
        scenario("backspace inside word") {
            it.type("see abc")
            it.key(67); it.key(67)
            it.type("nd ")
        }
        scenario("backspace undo") {
            it.type("see teh ")
            it.key(67)
        }
        scenario("backspace after space") {
            it.type("see good ")
            it.key(67); it.key(67)
        }
        scenario("held backspace") {
            it.type("see keyboard")
            repeat(6) { _ -> it.key(67) }
        }
        scenario("held letter") {
            it.type("see ")
            repeat(4) { _ -> it.key(43, 'o') }
            it.type(" ")
        }
        scenario("held space") {
            it.type("see teh")
            it.key(62, ' ')
            it.now -= 800
            // second space within the double-space window
            it.now -= 1000
            it.key(62, ' ')
        }
        scenario("enter newline") {
            it.type("see teh")
            val handled = it.key(66)
            assertFalse(handled)
            it.type("next ")
        }
        scenario("enter send") {
            it.type("see teh")
            val handled = it.key(66, enterSends = true)
            assertFalse(handled)
            it.type("next ans ")
        }
        scenario("cursor move") {
            it.type("hello ")
            it.type("rhat")
            it.cursor = 0
            it.notifyEditor()
            it.type("new ")
        }
        for ((k, v) in results) println("REGRESSION\t" + k + "\t[" + v + "]")

        val expected = linkedMapOf(
            "space" to "I want that and those cards. ",
            "punctuation" to "see the, and cards. ",
            "middle of field" to " beforethe  after",
            "shift" to "see And see team ",
            "shift disables autocap" to "hello ab b",
            "alt symbols" to "see @1# world ",
            "alt punctuation corrects" to "see the. ",
            "backspace inside word" to "see and ",
            "backspace undo" to "see teh ",
            "backspace after space" to "see goo",
            "held backspace" to "see ke",
            "held letter" to "see oooo ",
            "held space" to "see the  ",
            "enter newline" to "see the\\nnext ",
            "enter send" to "next and ",
            "cursor move" to "new hello rhat",
        )
        assertEquals(expected, results)
    }

    @Test
    fun typingWhileDictionaryLoadsKeepsTextAndCorrectionStartsAfterLoad() {
        val deferred = SpellEngine(emptyList())
        val e = Editor(deferred)
        e.c.setDictionaryLoading()
        e.type("see teh ")
        assertEquals("see teh ", e.text)
        e.type("ans")
        deferred.installDictionary(engine)
        e.c.onDictionaryLoaded(e)
        e.type(" rhat ")
        assertEquals("see teh and that ", e.text)
    }
}
