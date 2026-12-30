package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/** v1.0.2: autocorrect must never make dumb replacements, but still fix real typos. */
class SmartAutocorrectTest {

    companion object {
        private lateinit var engine: SpellEngine

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val assetFile = listOf(
                File("src/main/assets/en_words.tsv"),
                File("app/src/main/assets/en_words.tsv"),
            ).first { it.isFile }
            engine = assetFile.inputStream().use { SpellEngine.loadFromStream(it) }
        }
    }

    private fun assertUntouched(word: String) {
        val res = engine.suggest(word)
        assertFalse("'$word' must NOT be auto-corrected (got '" + res.primary + "')", res.willAutocorrect)
        assertEquals("'$word' must stay as typed", word, res.primary)
    }

    private fun assertCorrected(typed: String, expected: String) {
        val res = engine.suggest(typed)
        assertTrue("'$typed' should auto-correct to '$expected'", res.willAutocorrect)
        assertEquals("Wrong correction for '$typed'", expected, res.primary)
    }

    @Test
    fun ohStaysOhAndNeverBecomesOn() {
        for (w in listOf("oh", "Oh", "OH")) {
            val res = engine.suggest(w)
            assertFalse(res.willAutocorrect)
            assertEquals(w, res.primary)
            assertNotEquals("on", res.primary.lowercase())
        }
        assertTrue(engine.isKnownWord("oh"))
    }

    @Test
    fun yayStaysYayAndNeverBecomesGay() {
        for (w in listOf("yay", "Yay", "YAY", "yayy", "yaaay")) {
            val res = engine.suggest(w)
            assertFalse("'$w' must not be auto-corrected", res.willAutocorrect)
            assertEquals(w, res.primary)
            assertNotEquals("gay", res.primary.lowercase())
        }
        assertTrue(engine.isKnownWord("yay"))
    }

    @Test
    fun casualAndExpressiveWordsStayUntouched() {
        val words = listOf(
            "oh", "ok", "okay", "hi", "hey", "yo", "ha", "haha", "hahaha", "hahahaha", "ah", "ahh",
            "eh", "um", "umm", "uh", "uhh", "ya", "yea", "yeah", "yep", "yup", "nah", "nope", "oof",
            "hmm", "hmmm", "ugh", "meh", "aww", "awww", "ooh", "yay", "wow", "whoa", "woah", "lol",
            "lmao", "lmfao", "rofl", "omg", "idk", "idc", "tbh", "btw", "brb", "gtg", "rn", "af",
            "tho", "thru", "cuz", "bc", "pls", "plz", "thx", "ty", "tysm", "np", "gn", "gm", "gg",
            "wyd", "wya", "lmk", "smh", "fr", "ngl", "imo", "imho", "fyi", "asap", "tbd", "eta",
            "irl", "dm", "dms", "pic", "pics", "app", "apps", "wifi", "fav", "fave", "vibe", "vibes",
            "gonna", "wanna", "gotta", "kinda", "sorta", "dunno", "yall", "probs", "prob", "def",
            "wdw", "epcot", "disney", "mickey", "minnie", "goofy", "donald", "daisy", "pluto",
            "skyliner", "monorail", "titan", "sidekick", "bluebubbles", "gcam", "cody", "dan",
            "huh", "heh", "duh", "ew", "eww", "yum", "yuck", "bro", "sis", "sup", "wah",
            "Oh", "Yay", "Ok", "Yeah", "Lol", "Disney", "Epcot", "Cody", "Dan",
        )
        for (w in words) assertUntouched(w)
    }

    @Test
    fun everyWhitelistWordIsInTheDictionaryOrWhitelist() {
        for (w in SpellEngine.EVERYDAY_WHITELIST) {
            assertTrue("whitelist word '$w' should be known", engine.isKnownWord(w))
            assertUntouched(w)
        }
    }

    @Test
    fun oneAndTwoLetterWordsAreNeverHijackedOnSpace() {
        val words = listOf(
            "oh", "ok", "hi", "yo", "ha", "um", "uh", "ur", "rn", "gm", "gn", "ty", "np", "bc",
            "id", "ad", "tv", "oi", "xq", "zt", "uu", "bv", "kj", "pz", "Ah", "Eh",
        )
        for (w in words) assertUntouched(w)
        // ...but the two explicit short contractions still work.
        assertCorrected("i", "I")
        assertCorrected("im", "I'm")
    }

    @Test
    fun twoLetterWordsMayStillOfferSuggestionsOnTheBar() {
        val res = engine.suggest("oi")
        assertFalse(res.willAutocorrect)
        assertTrue(res.pills.any { it.commitText == "oi" })
    }

    @Test
    fun realTyposAndContractionsStillCorrect() {
        val cases = mapOf(
            "teh" to "the",
            "hte" to "the",
            "nad" to "and",
            "taht" to "that",
            "helpp" to "help",
            "goood" to "good",
            "helo" to "help",
            "peice" to "piece",
            "wnat" to "want",
            "recieve" to "receive",
            "tommorrow" to "tomorrow",
            "becuase" to "because",
            "definately" to "definitely",
            "seperate" to "separate",
            "wendsday" to "Wednesday",
            "im" to "I'm",
            "dont" to "don't",
            "cant" to "can't",
            "thats" to "that's",
            "i" to "I",
            "Teh" to "The",
            "Dont" to "Don't",
            "Recieve" to "Receive",
        )
        for ((typed, expected) in cases) assertCorrected(typed, expected)
    }

    @Test
    fun unknownShortWordsAreNotHijackedByTwoEditGuesses() {
        // 3-4 letter gibberish with no single-edit common match must be left alone.
        for (w in listOf("xqz", "qzv", "vxqj", "zqwx", "jjqk", "xqzt", "pjqw", "qzjv")) {
            assertUntouched(w)
        }
    }

    @Test
    fun stretchedWordsAreNotTurnedIntoUnrelatedWords() {
        for (w in listOf("soooo", "sooo", "hahaha", "hahahaha", "nooo", "nooooo", "yesss", "ohhh", "heyyy", "yaaay", "lolol", "brooo", "hiii")) {
            assertUntouched(w)
        }
    }

    @Test
    fun acronymsDigitsAndMixedCaseAreLeftAlone() {
        for (w in listOf("NASA", "WDW", "ASAP", "NYC", "TEH", "v1", "2x", "50mp", "iPhone", "McD")) {
            assertUntouched(w)
        }
    }

    @Test
    fun personalDictionaryProtectsWordsIncludingContractions() {
        val local = SpellEngine(listOf("the" to 1000L, "on" to 900L), initialPersonalWords = setOf("im", "teh"))
        assertFalse(local.suggest("im").willAutocorrect)
        assertFalse(local.suggest("teh").willAutocorrect)
    }

    // ---- Session-level undo / verbatim learning ----

    private class FakeTextPort : TextPort {
        private val committed = StringBuilder()
        private var composing: String = ""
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

    private fun freshEngine(): SpellEngine {
        val assetFile = listOf(
            File("src/main/assets/en_words.tsv"),
            File("app/src/main/assets/en_words.tsv"),
        ).first { it.isFile }
        return assetFile.inputStream().use { SpellEngine.loadFromStream(it) }
    }

    private fun type(controller: TypingSessionController, port: TextPort, word: String) {
        for (ch in word) controller.onWordChar(port, ch, shiftHeld = false)
    }

    @Test
    fun undoingAutocorrectWithBackspaceProtectsWordFromBeingRecorrected() {
        val e = freshEngine()
        val learned = mutableListOf<String>()
        val port = FakeTextPort()
        val controller = TypingSessionController(spellEngine = e, onLearnPersonalWord = { learned.add(it) })
        controller.settings = KeyboardSettings(autoCapitalize = false)

        type(controller, port, "see"); controller.onSpace(port)
        type(controller, port, "teh"); controller.onSpace(port)
        assertEquals("see the ", port.fullText)

        assertTrue(controller.onBackspace(port))
        assertEquals("see teh ", port.fullText)
        assertTrue("one undo must not learn an obvious typo", learned.none { it.equals("teh", true) })

        type(controller, port, "teh"); controller.onSpace(port)
        assertEquals("see teh the ", port.fullText)
    }

    @Test
    fun undoingContractionWithBackspaceKeepsTheTypedFormNextTime() {
        val e = freshEngine()
        val port = FakeTextPort()
        val controller = TypingSessionController(spellEngine = e)
        controller.settings = KeyboardSettings(autoCapitalize = false)

        type(controller, port, "ok"); controller.onSpace(port)
        type(controller, port, "im"); controller.onSpace(port)
        assertEquals("ok I'm ", port.fullText)
        assertTrue(controller.onBackspace(port))
        assertEquals("ok im ", port.fullText)

        type(controller, port, "im"); controller.onSpace(port)
        assertEquals("ok im I'm ", port.fullText)
    }

    @Test
    fun tappingVerbatimWordOnTheBarProtectsItAfterwards() {
        val e = freshEngine()
        val learned = mutableListOf<String>()
        val port = FakeTextPort()
        val controller = TypingSessionController(spellEngine = e, onLearnPersonalWord = { learned.add(it) })
        controller.settings = KeyboardSettings(autoCapitalize = false)

        type(controller, port, "go"); controller.onSpace(port)
        type(controller, port, "recieve")
        val literal = e.suggest("recieve").pills.first { it.isLiteral }
        assertEquals("recieve", literal.commitText)
        controller.onPickSuggestion(port, literal)
        assertEquals("go recieve ", port.fullText)
        assertTrue("one tap must not learn a common misspelling", learned.none { it.equals("recieve", true) })

        type(controller, port, "recieve"); controller.onSpace(port)
        assertEquals("go recieve receive ", port.fullText)
    }
}
