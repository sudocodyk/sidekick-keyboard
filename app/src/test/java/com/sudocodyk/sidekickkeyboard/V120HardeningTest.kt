package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class V120HardeningTest {
    private fun engine(): SpellEngine {
        val f = listOf(File("src/main/assets/en_words.tsv"), File("app/src/main/assets/en_words.tsv")).first { it.isFile }
        return f.inputStream().use { SpellEngine.loadFromStream(it) }
    }

    private class Port : TextPort {
        val sb = StringBuilder()
        override fun getTextBeforeCursor(n: Int): CharSequence = if (sb.length <= n) sb.toString() else sb.substring(sb.length - n)
        override fun setComposingText(text: CharSequence) { sb.append(text) }
        override fun commitText(text: CharSequence) { sb.append(text) }
        override fun finishComposingText() {}
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            sb.delete(sb.length - minOf(beforeLength, sb.length), sb.length)
        }
    }

    private fun type(c: TypingSessionController, p: Port, s: String) {
        for (ch in s) {
            if (ch == ' ') c.onSpace(p) else c.onWordChar(p, ch, false)
        }
    }

    @Test
    fun requiredTyposCorrectOnSpace() {
        val e = engine()
        for ((typed, want) in mapOf(
            "rhat" to "that",
            "ans" to "and",
            "textimg" to "texting",
            "tjank" to "thank",
            "scteenshot" to "screenshot",
            "csrds" to "cards",
            "builidng" to "building",
        )) {
            val c = TypingSessionController(e)
            c.settings = KeyboardSettings(autoCapitalize = false)
            val p = Port()
            type(c, p, typed)
            c.onSpace(p)
            assertEquals(typed, want + " ", p.sb.toString())
        }
    }

    @Test
    fun popIpBecomesPopUpButIpAloneStays() {
        val e = engine()
        val c = TypingSessionController(e)
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        type(c, p, "the pop ip ")
        assertEquals("the pop up ", p.sb.toString())

        val c2 = TypingSessionController(e)
        c2.settings = KeyboardSettings(autoCapitalize = false)
        val p2 = Port()
        type(c2, p2, "ip address ")
        assertEquals("ip address ", p2.sb.toString())
    }

    @Test
    fun margsAndDrinkWordsStay() {
        val e = engine()
        for (w in listOf("margs", "margarita", "margaritas", "tequila", "epcot")) {
            val res = e.suggest(w)
            assertFalse(w, res.willAutocorrect && !res.primary.equals(w, true))
            assertEquals(w, w, res.primary.lowercase())
        }
    }

    @Test
    fun restoredLegitimateWordsStay() {
        val e = engine()
        for (w in listOf("nog", "lats", "ole", "rae", "nome", "moet", "cid", "bern", "wen", "aldo", "noe", "eben", "gere", "arr", "yer")) {
            val res = e.suggest(w)
            assertEquals(w, w, res.primary.lowercase())
            assertFalse(w, res.willAutocorrect && res.primary.lowercase() != w)
        }
        val c = TypingSessionController(e)
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        type(c, p, "egg nog ")
        assertEquals("egg nog ", p.sb.toString())
        val ans = e.suggest("ans")
        assertEquals("and", ans.primary)
        assertTrue(ans.willAutocorrect)
    }

    @Test
    fun migrationDropsObviousTyposAndKeepsNames() {
        val e = engine()
        val saved = setOf("rhat", "ans", "Dakota", "disney", "margs", "Noah")
        val (kept, dropped) = LearnedTypoFilter.migrate(saved, e)
        assertTrue(dropped.contains("rhat"))
        assertTrue(dropped.contains("ans"))
        assertTrue(kept.contains("Dakota"))
        assertTrue(kept.contains("Noah"))
        assertTrue(kept.contains("disney"))
        assertTrue(kept.contains("margs"))
    }

    @Test
    fun oneBackspaceDoesNotLearnRhatOrAns() {
        val e = engine()
        val learned = mutableListOf<String>()
        val c = TypingSessionController(e, onLearnPersonalWord = { learned.add(it.lowercase()) })
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        type(c, p, "see ")
        type(c, p, "rhat")
        c.onSpace(p)
        assertEquals("see that ", p.sb.toString())
        assertTrue(c.onBackspace(p))
        assertEquals("see rhat ", p.sb.toString())
        assertFalse(learned.contains("rhat"))
        assertFalse(e.isPersonalWord("rhat"))

        type(c, p, "ans")
        c.onSpace(p)
        assertTrue(p.sb.toString().endsWith("and "))
        assertTrue(c.onBackspace(p))
        assertTrue(p.sb.toString().endsWith("ans "))
        assertFalse(learned.contains("ans"))
    }

    @Test
    fun repeatedRejectionEventuallyLearnsOrdinaryWord() {
        val e = engine()
        val learned = mutableListOf<String>()
        val c = TypingSessionController(e, onLearnPersonalWord = { learned.add(it.lowercase()) })
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        // Find an unknown word the engine corrects that is not a short common typo, or use rhat with 3 taps.
        type(c, p, "rhat")
        var sug = e.suggest("rhat")
        c.onPickSuggestion(p, sug.pills.first { it.isLiteral })
        assertFalse(e.isPersonalWord("rhat"))
        type(c, p, "rhat")
        sug = e.suggest("rhat")
        c.onPickSuggestion(p, sug.pills.first { it.isLiteral })
        assertFalse(e.isPersonalWord("rhat"))
        type(c, p, "rhat")
        sug = e.suggest("rhat")
        c.onPickSuggestion(p, sug.pills.first { it.isLiteral })
        assertTrue("third deliberate tap should learn obvious typo", e.isPersonalWord("rhat"))
    }

    @Test
    fun expandedCoverageFixesJutsAndLetMeAndPreservesCasualWords() {
        val e = engine()
        val c = TypingSessionController(e)
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        type(c, p, "juts letme gif margs goin ")
        assertEquals("just let me gif margs goin ", p.sb.toString())
    }
}
