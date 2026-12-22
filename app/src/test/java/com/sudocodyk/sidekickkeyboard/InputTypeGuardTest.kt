package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputTypeGuardTest {

    private class SimplePort : TextPort {
        val sb = StringBuilder()
        override fun getTextBeforeCursor(n: Int): CharSequence =
            if (sb.length <= n) sb.toString() else sb.substring(sb.length - n)
        override fun setComposingText(text: CharSequence) { sb.append(text) }
        override fun commitText(text: CharSequence) { sb.append(text) }
        override fun finishComposingText() {}
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            val d = minOf(beforeLength, sb.length)
            sb.delete(sb.length - d, sb.length)
        }
    }

    @Test
    fun normalTextFieldsEnableAllAssistance() {
        val normal = InputTypeGuard.evaluate(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_SENTENCES
        )
        assertTrue(normal.allowAutocorrect)
        assertTrue(normal.allowAutoCap)
        assertTrue(normal.allowDoubleSpacePeriod)
        assertTrue(normal.allowSuggestions)
    }

    @Test
    fun passwordFieldsSuppressAllAssistance() {
        val types = listOf(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputTypeGuard.TYPE_CLASS_NUMBER or InputTypeGuard.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (t in types) {
            val policy = InputTypeGuard.evaluate(t)
            assertFalse(policy.allowAutocorrect)
            assertFalse(policy.allowAutoCap)
            assertFalse(policy.allowDoubleSpacePeriod)
            assertFalse(policy.allowSuggestions)
        }
    }

    @Test
    fun uriEmailAndNoSuggestionsSuppressAllAssistance() {
        val types = listOf(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_URI,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputTypeGuard.TYPE_CLASS_NUMBER,
            InputTypeGuard.TYPE_CLASS_PHONE,
            InputTypeGuard.TYPE_CLASS_DATETIME,
            InputTypeGuard.TYPE_NULL,
        )
        for (t in types) {
            val policy = InputTypeGuard.evaluate(t)
            assertFalse(policy.allowAutocorrect)
            assertFalse(policy.allowAutoCap)
            assertFalse(policy.allowDoubleSpacePeriod)
            assertFalse(policy.allowSuggestions)
        }
    }

    @Test
    fun controllerRespectsPasswordAndUriPolicyEndToEnd() {
        val engine = SpellEngine(listOf("the" to 100000L, "and" to 90000L))
        var now = 1000L
        val controller = TypingSessionController(engine, clock = { now })
        val port = SimplePort()

        controller.resetSession(
            InputTypeGuard.evaluate(
                InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_URI
            )
        )

        for (ch in "im") controller.onWordChar(port, ch, false)
        controller.onSpace(port)
        now += 150L
        controller.onSpace(port)
        for (ch in "teh") controller.onWordChar(port, ch, false)
        controller.onSpace(port)

        assertEquals("im  teh ", port.sb.toString())
    }
}
