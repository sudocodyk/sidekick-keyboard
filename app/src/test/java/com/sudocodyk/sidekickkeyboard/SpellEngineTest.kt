package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class SpellEngineTest {

    companion object {
        private lateinit var sharedEngine: SpellEngine

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val assetFile = listOf(
                File("src/main/assets/en_words.tsv"),
                File("app/src/main/assets/en_words.tsv"),
            ).first { it.isFile }
            sharedEngine = assetFile.inputStream().use { SpellEngine.loadFromStream(it) }
        }
    }

    @Test
    fun dictionaryLoadsFullCuratedWordList() {
        assertTrue("Expected >= 35000 words, got ${sharedEngine.dictionarySize}", sharedEngine.dictionarySize >= 35000)
        assertTrue(sharedEngine.isKnownWord("the"))
        assertTrue(sharedEngine.isKnownWord("qwerty"))
        assertTrue(sharedEngine.isKnownWord("sidekick"))
        assertTrue(sharedEngine.isKnownWord("disney"))
        assertTrue(sharedEngine.isKnownWord("epcot"))
        assertTrue(sharedEngine.isKnownWord("yacht"))
        assertTrue(sharedEngine.isKnownWord("skyliner"))
        assertTrue(sharedEngine.isKnownWord("titan"))
        assertTrue(sharedEngine.isKnownWord("unihertz"))
        assertTrue(sharedEngine.isKnownWord("bluebubbles"))
        assertTrue(sharedEngine.isKnownWord("spotify"))
        assertTrue(sharedEngine.isKnownWord("iphone"))
        assertTrue(sharedEngine.isKnownWord("android"))
        assertTrue(sharedEngine.isKnownWord("gcam"))
        assertTrue(sharedEngine.isKnownWord("grok"))
    }

    @Test
    fun autocorrectsCommonTypos() {
        val cases = mapOf(
            "teh" to "the",
            "abd" to "and",
            "qwerrty" to "qwerty",
            "definately" to "definitely",
            "recieve" to "receive",
            "seperate" to "separate",
            "becuase" to "because",
            "thier" to "their",
            "tommorow" to "tomorrow",
            "freind" to "friend",
            "helo" to "help",
            "helllo" to "hello",
            "wrold" to "world",
        )
        for ((typo, expected) in cases) {
            val res = sharedEngine.suggest(typo)
            assertTrue("Expected willAutocorrect=true for '$typo'", res.willAutocorrect)
            assertEquals("Wrong correction for '$typo'", expected, res.primary)
        }
    }

    @Test
    fun autocorrectsHighConfidenceContractionsAndStandaloneI() {
        val cases = mapOf(
            "i" to "I",
            "im" to "I'm",
            "ive" to "I've",
            "dont" to "don't",
            "doesnt" to "doesn't",
            "didnt" to "didn't",
            "cant" to "can't",
            "wont" to "won't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "hasnt" to "hasn't",
            "havent" to "haven't",
            "hadnt" to "hadn't",
            "thats" to "that's",
            "whats" to "what's",
            "heres" to "here's",
            "theres" to "there's",
            "wheres" to "where's",
            "whos" to "who's",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "youd" to "you'd",
            "theyre" to "they're",
            "theyve" to "they've",
            "theyll" to "they'll",
            "weve" to "we've",
            "hes" to "he's",
            "shes" to "she's",
            "lets" to "let's",
            "aint" to "ain't",
        )
        for ((input, expected) in cases) {
            val res = sharedEngine.suggest(input)
            assertTrue("Expected willAutocorrect=true for '$input'", res.willAutocorrect)
            assertEquals("Wrong contraction for '$input'", expected, res.primary)
        }
    }

    @Test
    fun protectsAmbiguousWordsAndOffersContractionsAsSuggestions() {
        val ambiguous = mapOf(
            "ill" to "I'll",
            "id" to "I'd",
            "its" to "it's",
            "well" to "we'll",
            "were" to "we're",
            "shell" to "she'll",
            "hell" to "he'll",
            "wed" to "we'd",
        )
        for ((word, contraction) in ambiguous) {
            val res = sharedEngine.suggest(word)
            assertFalse("Must NOT forcibly autocorrect ambiguous word '$word'", res.willAutocorrect)
            assertEquals(word, res.primary)
            assertTrue(
                "Expected '$contraction' offered in pills for '$word', got ${res.pills}",
                res.pills.any { it.commitText == contraction }
            )
        }
    }

    @Test
    fun preservesUserCasing() {
        assertEquals("The", sharedEngine.suggest("Teh").primary)
        // ALL-CAPS words are treated as acronyms and never auto-replaced (v1.0.2).
        assertFalse(sharedEngine.suggest("TEH").willAutocorrect)
        assertEquals("TEH", sharedEngine.suggest("TEH").primary)
        assertFalse(sharedEngine.suggest("DONT").willAutocorrect)
        assertEquals("DONT", sharedEngine.suggest("DONT").primary)
        assertEquals("Don't", sharedEngine.suggest("Dont").primary)
        assertEquals("I'm", sharedEngine.suggest("Im").primary)
        assertFalse(sharedEngine.suggest("IM").willAutocorrect)
        assertEquals("IM", sharedEngine.suggest("IM").primary)
    }

    @Test
    fun suggestionPillsShowQuotedAsTypedAndHighlightedPrimary() {
        val res = sharedEngine.suggest("teh")
        assertTrue(res.willAutocorrect)
        assertTrue(res.pills.size >= 2)
        assertEquals("\"teh\"", res.pills[0].label)
        assertTrue(res.pills[0].isLiteral)
        assertEquals("the", res.pills[1].label)
        assertTrue(res.pills[1].isHighlighted)
    }

    @Test
    fun personalDictionaryPreventsAutocorrect() {
        val localEngine = SpellEngine(
            entries = listOf("the" to 100000L, "hello" to 50000L),
            initialPersonalWords = setOf("sudocodyk", "helo"),
        )
        val res = localEngine.suggest("helo")
        assertFalse(res.willAutocorrect)
        assertEquals("helo", res.primary)
    }
}
