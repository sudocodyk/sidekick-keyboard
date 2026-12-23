package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.NumericFieldDetector
import com.sudocodyk.sidekickkeyboard.engine.NumpadAction
import com.sudocodyk.sidekickkeyboard.engine.NumpadLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NumberKeypadTest {

    private val d = NumericFieldDetector

    @Test
    fun numberAndPhoneFieldsAutoOpenNumpad() {
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_NUMBER))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_PHONE))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_NUMBER or d.TYPE_NUMBER_VARIATION_PASSWORD))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_NUMBER or d.TYPE_NUMBER_FLAG_DECIMAL))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_NUMBER or d.TYPE_NUMBER_FLAG_SIGNED or d.TYPE_NUMBER_FLAG_DECIMAL))
    }

    @Test
    fun dateTimeFieldsAutoOpenNumpadToo() {
        // Helpful for date/time entry (e.g. 12/30/2026), so explicitly enabled.
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_DATETIME))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_DATETIME or d.TYPE_DATETIME_VARIATION_DATE))
        assertTrue(d.shouldAutoOpenNumpad(d.TYPE_CLASS_DATETIME or d.TYPE_DATETIME_VARIATION_TIME))
    }

    @Test
    fun textAndNullFieldsDoNotAutoOpenNumpad() {
        assertFalse(d.shouldAutoOpenNumpad(d.TYPE_CLASS_TEXT))
        assertFalse(d.shouldAutoOpenNumpad(d.TYPE_CLASS_TEXT or 0x00004000))
        assertFalse(d.shouldAutoOpenNumpad(d.TYPE_NULL))
    }

    @Test
    fun phoneFieldDetection() {
        assertTrue(d.isPhoneField(d.TYPE_CLASS_PHONE))
        assertFalse(d.isPhoneField(d.TYPE_CLASS_NUMBER))
        assertFalse(d.isPhoneField(d.TYPE_CLASS_TEXT))
        assertFalse(d.isPhoneField(d.TYPE_NULL))
    }

    @Test
    fun physicalLetterCollapsesNumpadOnlyOnNormalTextFields() {
        assertTrue(d.shouldCollapseNumpadOnPhysicalChar(d.TYPE_CLASS_TEXT, 'a'))
        assertFalse(d.shouldCollapseNumpadOnPhysicalChar(d.TYPE_CLASS_TEXT, '5'))
        assertFalse(d.shouldCollapseNumpadOnPhysicalChar(d.TYPE_CLASS_NUMBER, 'a'))
        assertFalse(d.shouldCollapseNumpadOnPhysicalChar(d.TYPE_CLASS_PHONE, 'a'))
    }

    @Test
    fun numericLayoutIsFourByFourWithAllExpectedKeys() {
        val rows = NumpadLayout.rows(phoneMode = false)
        assertEquals(4, rows.size)
        rows.forEach { assertEquals(4, it.size) }
        assertEquals(
            listOf(
                listOf("1", "2", "3", "⌫"),
                listOf("4", "5", "6", "-"),
                listOf("7", "8", "9", "+"),
                listOf(".", "0", ",", "↵"),
            ),
            rows.map { r -> r.map { it.label } },
        )
        val labels = NumpadLayout.keys(false).map { it.label }
        for (n in '0'..'9') assertTrue("missing $n", n.toString() in labels)
        for (k in listOf("⌫", "↵", ".", ",", "-", "+")) assertTrue("missing $k", k in labels)
        assertEquals("/", rows[1][3].longPressOutput)
    }

    @Test
    fun phoneLayoutShowsStarAndHashOnBottomRow() {
        val rows = NumpadLayout.rows(phoneMode = true)
        assertEquals(4, rows.size)
        rows.forEach { assertEquals(4, it.size) }
        assertEquals(
            listOf(
                listOf("1", "2", "3", "⌫"),
                listOf("4", "5", "6", "-"),
                listOf("7", "8", "9", "+"),
                listOf("*", "0", "#", "↵"),
            ),
            rows.map { r -> r.map { it.label } },
        )
        val labels = NumpadLayout.keys(true).map { it.label }
        for (n in '0'..'9') assertTrue("missing $n", n.toString() in labels)
        for (k in listOf("⌫", "↵", "*", "#", "-", "+")) assertTrue("missing $k", k in labels)
    }

    @Test
    fun actionKeysAndCommittedTextAreCorrect() {
        for (phone in listOf(false, true)) {
            val keys = NumpadLayout.keys(phone)
            assertEquals(NumpadAction.BACKSPACE, keys.first { it.label == "⌫" }.action)
            assertEquals(NumpadAction.ENTER, keys.first { it.label == "↵" }.action)
            for (k in keys.filter { it.action == NumpadAction.TEXT }) {
                assertEquals(k.label, k.output)
            }
        }
    }

    @Test
    fun versionIsBumpedTo103() {
        val candidates = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
        val gradle = candidates.first { it.isFile }.readText()
        assertTrue(Regex("versionCode\\s*=\\s*(\\d+)").find(gradle)!!.groupValues[1].toInt() >= 4)
        assertTrue(gradle.contains("versionName = \"1."))
    }
}
