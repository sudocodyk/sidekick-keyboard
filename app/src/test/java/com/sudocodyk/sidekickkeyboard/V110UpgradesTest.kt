package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.PersonalDictionary
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.SuggestionResult
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TextShortcut
import com.sudocodyk.sidekickkeyboard.engine.TextShortcutStore
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class V110UpgradesTest {

    companion object {
        private lateinit var sharedEngine: SpellEngine
        private lateinit var sharedBigrams: BigramPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val dictFile = listOf(
                File("src/main/assets/en_words.tsv"),
                File("app/src/main/assets/en_words.tsv"),
            ).first { it.isFile }
            sharedEngine = dictFile.inputStream().use { SpellEngine.loadFromStream(it) }

            val bigramFile = listOf(
                File("src/main/assets/en_bigrams.tsv"),
                File("app/src/main/assets/en_bigrams.tsv"),
            ).first { it.isFile }
            sharedBigrams = bigramFile.inputStream().use { BigramPredictor.loadFromStream(it) }
        }
    }

    private class FakeTextPort(initial: String = "") : TextPort {
        private val committed = StringBuilder(initial)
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
        val dictFile = listOf(
            File("src/main/assets/en_words.tsv"),
            File("app/src/main/assets/en_words.tsv"),
        ).first { it.isFile }
        return dictFile.inputStream().use { SpellEngine.loadFromStream(it) }
    }

    private fun typeWord(controller: TypingSessionController, port: TextPort, word: String) {
        for (ch in word) controller.onWordChar(port, ch, shiftHeld = ch.isUpperCase())
    }

    // ---- Upgrade 1: Plural & possessive protection ----

    @Test
    fun pluralsOfKnownWordsAreNeverChoppedAndOfferPossessive() {
        val cases = mapOf(
            "epcots" to "epcot's",
            "Epcots" to "Epcot's",
            "todays" to "today's",
            "disneys" to "disney's",
            "Disneys" to "Disney's",
            "mickeys" to "mickey's",
            "minnies" to "minnie's",
            "goofys" to "goofy's",
            "donalds" to "donald's",
            "daisys" to "daisy's",
            "plutos" to "pluto's",
            "sidekicks" to "sidekick's",
            "spotifys" to "spotify's",
            "skyliners" to "skyliner's",
            "monorails" to "monorail's",
            "orlandos" to "orlando's",
            "Dans" to "Dan's",
            "Codys" to "Cody's",
            "Moms" to "Mom's",
        )
        for ((plural, possessive) in cases) {
            val res = sharedEngine.suggest(plural)
            assertFalse("Must NOT chop trailing s on $plural (got ${res.primary})", res.willAutocorrect)
            assertEquals(plural, res.primary)
            assertTrue(
                "Expected possessive $possessive on bar for $plural, got ${res.pills}",
                res.pills.any { it.commitText == possessive },
            )
        }
    }

    // ---- Upgrade 2: Casual words & common misspelling fixes ----

    @Test
    fun casualTextingWordsAreProtected() {
        val casual = listOf(
            "prolly", "tryna", "shoulda", "coulda", "woulda", "mighta", "musta",
            "yknow", "gnight", "hbu", "highkey", "nocap", "bcuz", "thnx", "imessage",
            "sus", "bestie", "omfg", "wtf", "razr", "cmon", "becuz",
            "oh", "yay", "fuck", "fucked", "fucking", "shit", "damn",
            "lmao", "lmfao", "omg", "tbh", "idk", "brb", "rn", "bc", "tho",
            "gonna", "wanna", "gotta", "kinda", "sorta", "yall",
        )
        for (w in casual) {
            val res = sharedEngine.suggest(w)
            assertFalse("Casual word $w must NOT be hijacked (got ${res.primary})", res.willAutocorrect)
            assertEquals(w, res.primary)
        }
    }

    @Test
    fun commonMisspellingsAreFixedAccurately() {
        val fixes = mapOf(
            "alot" to "a lot",
            "fourty" to "forty",
            "realy" to "really",
            "inspite" to "in spite",
            "embarass" to "embarrass",
            "calander" to "calendar",
            "nieghbor" to "neighbor",
            "seperete" to "separate",
            "withold" to "withhold",
            "publically" to "publicly",
            "supercede" to "supersede",
            "shouldof" to "should have",
            "couldof" to "could have",
            "wouldof" to "would have",
        )
        for ((typo, expected) in fixes) {
            val res = sharedEngine.suggest(typo)
            assertTrue("Expected autocorrect for $typo", res.willAutocorrect)
            assertEquals("Wrong fix for $typo", expected, res.primary)
        }
    }

    // ---- Upgrade 3: Physical-key double-tap fixes ----

    @Test
    fun bouncedPhysicalKeysAreFixedWhileExpressiveStretchesStay() {
        val bounced = mapOf(
            "thhe" to "the",
            "annd" to "and",
            "wwas" to "was",
            "ffun" to "fun",
            "ggot" to "got",
            "pllanning" to "planning",
            "sittiing" to "sitting",
            "mmatter" to "matter",
            "happpy" to "happy",
            "betttter" to "better",
        )
        for ((typed, expected) in bounced) {
            val res = sharedEngine.suggest(typed)
            assertTrue("Bounced key $typed should autocorrect to $expected", res.willAutocorrect)
            assertEquals("Wrong dedupe for $typed", expected, res.primary)
        }

        val expressive = listOf(
            "soooo", "nooo", "noo", "yaaay", "ohhh", "heyy", "yess", "ahhh", "ummm", "hahaha",
        )
        for (w in expressive) {
            val res = sharedEngine.suggest(w)
            assertFalse("Expressive stretch $w must stay untouched (got ${res.primary})", res.willAutocorrect)
            assertEquals(w, res.primary)
        }
    }

    // ---- Upgrade 4: Run-together word splitting ----

    @Test
    fun explicitAndGeneralRunTogetherWordsAreSplit() {
        val explicit = mapOf(
            "inthe" to "in the",
            "thankyou" to "thank you",
            "Thankyou" to "Thank you",
            "onmyway" to "on my way",
            "aswell" to "as well",
            "atleast" to "at least",
            "infact" to "in fact",
            "ofcourse" to "of course",
            "eachother" to "each other",
            "infront" to "in front",
            "everytime" to "every time",
            "goodmorning" to "good morning",
            "Goodmorning" to "Good morning",
            "goodnight" to "good night",
            "alot" to "a lot",
            "dontknow" to "don't know",
            "letmeknow" to "let me know",
            "haveagood" to "have a good",
            "seeyou" to "see you",
            "wantto" to "want to",
            "goingto" to "going to",
            "haveto" to "have to",
            "needto" to "need to",
            "tryingto" to "trying to",
        )
        for ((typed, expected) in explicit) {
            val res = sharedEngine.suggest(typed)
            assertTrue("Expected split for $typed", res.willAutocorrect)
            assertEquals("Wrong split for $typed", expected, res.primary)
        }

        // General fallback splits unknown high-frequency pairs:
        val general = mapOf(
            "withyou" to "with you",
            "fromthe" to "from the",
            "overhere" to "over here",
        )
        for ((typed, expected) in general) {
            val res = sharedEngine.suggest(typed)
            assertTrue("Expected general split for $typed", res.willAutocorrect)
            assertEquals("Wrong general split for $typed", expected, res.primary)
        }

        // Valid compound words must NEVER be split:
        for (compound in listOf("notebook", "football", "sunshine", "keyboard", "birthday")) {
            val res = sharedEngine.suggest(compound)
            assertFalse("Valid compound $compound must not be split", res.willAutocorrect)
            assertEquals(compound, res.primary)
        }
    }

    // ---- Upgrade 5: Smart punctuation spacing ----

    @Test
    fun smartPunctuationSnapsOntoPreviousWordAndSupportsBackspaceUndo() {
        val port = FakeTextPort()
        val controller = TypingSessionController(spellEngine = sharedEngine)
        controller.settings = KeyboardSettings(autoCapitalize = false)

        typeWord(controller, port, "hello")
        controller.onSpace(port)
        assertEquals("hello ", port.fullText)

        controller.onPunctuationOrSymbol(port, ',')
        assertEquals("hello,", port.fullText)

        // Backspace undoes smart punctuation back to "hello "
        assertTrue(controller.onBackspace(port))
        assertEquals("hello ", port.fullText)

        // Now type "?" -> snaps to "hello?"
        controller.onPunctuationOrSymbol(port, '?')
        assertEquals("hello?", port.fullText)
    }

    @Test
    fun smartPunctuationDoesNotStripAfterDoubleSpacePeriodOrExistingPunctuation() {
        var now = 1000L
        val port = FakeTextPort()
        val controller = TypingSessionController(spellEngine = sharedEngine, clock = { now })
        controller.settings = KeyboardSettings(autoCapitalize = false)

        typeWord(controller, port, "hello")
        controller.onSpace(port)
        now += 200L
        controller.onSpace(port)
        assertEquals("hello. ", port.fullText)

        // Typing "?" after double-space period must NOT strip the space
        controller.onPunctuationOrSymbol(port, '?')
        assertEquals("hello. ?", port.fullText)

        // Existing punctuation before space is also untouched
        val port2 = FakeTextPort("wait, ")
        controller.onPunctuationOrSymbol(port2, '!')
        assertEquals("wait, !", port2.fullText)
    }

    // ---- Upgrade 6: Lightweight Next-Word Prediction ----

    @Test
    fun bigramPredictorLoadsAndPredictsNextWordsAndContextualPairs() {
        assertTrue("Expected >= 400 bigram entries, got ${sharedBigrams.size}", sharedBigrams.size >= 400)
        assertTrue(sharedBigrams.predictNext("i'm", 3).contains("on"))
        assertTrue(sharedBigrams.predictNext("at", 3).contains("Epcot"))
        assertEquals("you", sharedBigrams.predictNext("thank", 3).first())
        assertEquals("to", sharedBigrams.predictNext("going", 3).first())

        // Contextual disambiguation on the suggestion bar
        val overTheir = sharedEngine.suggest("their", previousWord = "over", bigramPredictor = sharedBigrams)
        assertTrue("Expected 'there' offered after 'over'", overTheir.pills.any { it.commitText == "there" })

        val inThere = sharedEngine.suggest("there", previousWord = "in", bigramPredictor = sharedBigrams)
        assertTrue("Expected 'their' offered after 'in'", inThere.pills.any { it.commitText == "their" })

        val thinkIts = sharedEngine.suggest("its", previousWord = "think", bigramPredictor = sharedBigrams)
        assertTrue("Expected 'it's' offered after 'think'", thinkIts.pills.any { it.commitText == "it's" })
    }

    @Test
    fun typingSpaceShowsNextWordPredictionsAndTappingChainsPredictions() {
        var lastSuggestions: SuggestionResult? = null
        val port = FakeTextPort()
        val controller = TypingSessionController(
            spellEngine = sharedEngine,
            onSuggestionsChanged = { lastSuggestions = it },
            bigramPredictor = sharedBigrams,
        )
        controller.settings = KeyboardSettings(autoCapitalize = false)

        typeWord(controller, port, "going")
        controller.onSpace(port)
        assertEquals("going ", port.fullText)
        assertNotNull(lastSuggestions)
        assertTrue(lastSuggestions!!.isNextWordPrediction)
        assertEquals("to", lastSuggestions!!.pills.first().commitText)

        // Tap "to" -> inserts "to " and chains next-word predictions for "to"
        controller.onPickSuggestion(port, lastSuggestions!!.pills.first())
        assertEquals("going to ", port.fullText)
        assertNotNull(lastSuggestions)
        assertTrue(lastSuggestions!!.isNextWordPrediction)
        assertTrue(lastSuggestions!!.pills.any { it.commitText == "the" || it.commitText == "be" })
    }

    // ---- Upgrade 7: Auto-Learning + Custom Text Shortcuts ----

    @Test
    fun autoLearningPromotesUnknownWordAfterThreeUsesPreservingCasing() {
        val engine = freshEngine()
        val personal = PersonalDictionary()
        val learned = mutableListOf<String>()
        val port = FakeTextPort()
        val controller = TypingSessionController(
            spellEngine = engine,
            onLearnPersonalWord = { learned.add(it) },
            personalDictionary = personal,
        )
        controller.settings = KeyboardSettings(autoCapitalize = false)

        // Type unknown friend name "Zaphod" 3 times as-is
        typeWord(controller, port, "hi"); controller.onSpace(port)
        typeWord(controller, port, "Zaphod"); controller.onSpace(port)
        assertEquals(1, personal.countFor("zaphod"))
        assertTrue(learned.isEmpty())

        typeWord(controller, port, "Zaphod"); controller.onSpace(port)
        assertEquals(2, personal.countFor("zaphod"))
        assertTrue(learned.isEmpty())

        typeWord(controller, port, "Zaphod"); controller.onSpace(port)
        assertEquals(listOf("Zaphod"), learned)
        assertTrue(engine.isPersonalWord("zaphod"))

        // State serialization round-trip
        personal.recordTypedUnknown("Boba", wasAutoCapitalized = false)
        val encoded = PersonalDictionary.encodeState(personal.snapshotCounts(), personal.snapshotCasing())
        val (counts, casing) = PersonalDictionary.decodeState(encoded)
        assertEquals(1, counts["boba"])
        assertEquals("Boba", casing["boba"])
    }

    @Test
    fun textShortcutsExpandOnSpaceAndSupportBackspaceUndo() {
        val store = TextShortcutStore() // seeded with omw -> On my way!
        assertEquals("On my way!", store.lookup("omw"))
        store.addOrUpdate("tyvm", "Thank you very much!")

        val port = FakeTextPort()
        val controller = TypingSessionController(
            spellEngine = sharedEngine,
            textShortcutStore = store,
        )
        controller.settings = KeyboardSettings(autoCapitalize = false)

        typeWord(controller, port, "omw")
        controller.onSpace(port)
        assertEquals("On my way! ", port.fullText)

        // Backspace undoes shortcut back to "omw "
        assertTrue(controller.onBackspace(port))
        assertEquals("omw ", port.fullText)

        // Custom shortcut expands cleanly and survives encode/decode
        typeWord(controller, port, "tyvm")
        controller.onSpace(port)
        assertEquals("omw Thank you very much! ", port.fullText)

        val roundTrip = TextShortcutStore.decodeList(store.encode())
        assertTrue(roundTrip.any { it.trigger == "omw" && it.expansion == "On my way!" })
        assertTrue(roundTrip.any { it.trigger == "tyvm" && it.expansion == "Thank you very much!" })

        // Removing starter shortcut works
        store.remove("omw")
        assertNull(store.lookup("omw"))
    }

    // ---- Upgrade 8: Smarter Auto-Caps ----

    @Test
    fun inputTypeGuardAndControllerRespectCapWordsAndCapCharacters() {
        val wordsPolicy = InputTypeGuard.evaluate(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_WORDS,
        )
        assertEquals(InputTypeGuard.AutoCapMode.WORDS, wordsPolicy.autoCapMode)

        val charsPolicy = InputTypeGuard.evaluate(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_CHARACTERS,
        )
        assertEquals(InputTypeGuard.AutoCapMode.CHARACTERS, charsPolicy.autoCapMode)

        val portWords = FakeTextPort()
        val ctrl = TypingSessionController(spellEngine = sharedEngine)
        ctrl.resetSession(wordsPolicy)
        for (ch in "walt") ctrl.onWordChar(portWords, ch, shiftHeld = false)
        ctrl.onSpace(portWords)
        for (ch in "disney") ctrl.onWordChar(portWords, ch, shiftHeld = false)
        ctrl.onSpace(portWords)
        assertEquals("Walt Disney ", portWords.fullText)

        val portChars = FakeTextPort()
        ctrl.resetSession(charsPolicy)
        for (ch in "wdw") ctrl.onWordChar(portChars, ch, shiftHeld = false)
        assertEquals("WDW", portChars.fullText)
    }

    @Test
    fun abbreviationsDoNotTriggerFalseCapsAndClosingQuotesDoCapitalize() {
        val ctrl = TypingSessionController(spellEngine = sharedEngine)
        // Abbreviations must NOT capitalize next word
        for (abbr in listOf("Mr. ", "Mrs. ", "Ms. ", "Dr. ", "Jr. ", "Sr. ", "etc. ", "vs. ", "St. ", "Ave. ", "approx. ")) {
            assertFalse("Must not auto-cap after $abbr", ctrl.shouldAutoCapitalize(FakeTextPort(abbr)))
        }
        // Closing quotes/brackets after sentence-ending punctuation MUST capitalize
        assertTrue(ctrl.shouldAutoCapitalize(FakeTextPort("\"hi.\" ")))
        assertTrue(ctrl.shouldAutoCapitalize(FakeTextPort("(ok!) ")))
        assertTrue(ctrl.shouldAutoCapitalize(FakeTextPort("\"really?\" ")))
    }
}
