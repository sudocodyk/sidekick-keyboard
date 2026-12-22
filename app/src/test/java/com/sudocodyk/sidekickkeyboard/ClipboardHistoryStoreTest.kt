package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.ClipboardHistoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryStoreTest {

    @Test
    fun newestClipComesFirst() {
        val store = ClipboardHistoryStore()
        store.record("one", false)
        store.record("two", false)
        store.record("three", false)
        assertEquals(listOf("three", "two", "one"), store.items())
        assertEquals("three", store.latest())
    }

    @Test
    fun duplicatesMoveToFrontInsteadOfRepeating() {
        val store = ClipboardHistoryStore()
        store.record("a", false)
        store.record("b", false)
        store.record("a", false)
        assertEquals(listOf("a", "b"), store.items())
        assertEquals(2, store.size)
    }

    @Test
    fun historyIsCappedAtTen() {
        val store = ClipboardHistoryStore()
        for (i in 1..14) store.record("clip $i", false)
        assertEquals(10, store.size)
        assertEquals("clip 14", store.items().first())
        assertEquals("clip 5", store.items().last())
        assertFalse(store.items().contains("clip 4"))
    }

    @Test
    fun sensitiveClipsAreNeverStoredAndHidePastePill() {
        val store = ClipboardHistoryStore()
        store.record("normal", false)
        assertFalse(store.record("hunter2-password", sensitive = true))
        assertEquals(listOf("normal"), store.items())
        assertNull(store.freshPasteCandidate())
    }

    @Test
    fun blankAndNullClipsAreIgnored() {
        val store = ClipboardHistoryStore()
        assertFalse(store.record("", false))
        assertFalse(store.record("   \n", false))
        assertFalse(store.record(null, false))
        assertEquals(0, store.size)
    }

    @Test
    fun freshPasteCandidateCanBeDismissedWithoutLosingHistory() {
        val store = ClipboardHistoryStore()
        store.record("hello world", false)
        assertEquals("hello world", store.freshPasteCandidate())
        store.dismissFresh()
        assertNull(store.freshPasteCandidate())
        assertEquals(listOf("hello world"), store.items())
        store.record("next", false)
        assertEquals("next", store.freshPasteCandidate())
    }

    @Test
    fun clearEmptiesHistory() {
        val store = ClipboardHistoryStore()
        store.record("x", false)
        store.clear()
        assertTrue(store.items().isEmpty())
        assertNull(store.freshPasteCandidate())
    }

    @Test
    fun pastePillLabelTruncatesToAboutFourteenChars() {
        assertEquals("Paste: \"hello\"", ClipboardHistoryStore.pastePreviewLabel("hello"))
        assertEquals("Paste: \"12345678901234\"", ClipboardHistoryStore.pastePreviewLabel("12345678901234"))
        assertEquals("Paste: \"12345678901234…\"", ClipboardHistoryStore.pastePreviewLabel("123456789012345"))
        assertEquals("Paste: \"line one line…\"", ClipboardHistoryStore.pastePreviewLabel("line one\nline two"))
    }
}
