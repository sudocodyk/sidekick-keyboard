package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Test
import java.io.File
import java.util.Random

class SloppyTypingEvalTest {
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

    @Test
    fun sloppyDrunkTyping() {
        val engine = File("src/main/assets/en_words.tsv").inputStream().use { SpellEngine.loadFromStream(it) }
        val bigrams = File("src/main/assets/en_bigrams.tsv").inputStream().use { BigramPredictor.loadFromStream(it) }
        val neighbors = mapOf(
            'q' to "wa", 'w' to "qeas", 'e' to "wrsd", 'r' to "etdf", 't' to "ryfg", 'y' to "tugh",
            'u' to "yihj", 'i' to "uojk", 'o' to "ipkl", 'p' to "ol",
            'a' to "qwsz", 's' to "awedxz", 'd' to "serfcx", 'f' to "drtgvc", 'g' to "ftyhbv",
            'h' to "gyujnb", 'j' to "huikmn", 'k' to "jiolm", 'l' to "kop",
            'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn",
            'n' to "bhjm", 'm' to "njk",
        )
        val words = listOf(
            "texting", "thank", "thanks", "screenshot", "building", "cards", "because", "please",
            "tomorrow", "tonight", "margarita", "margaritas", "tequila", "disney", "lightning",
            "reservation", "restaurant", "message", "picture", "weekend", "friend", "really",
            "something", "everything", "already", "another", "people", "little", "before",
        )
        val rng = Random(77)
        data class Case(val cat: String, val typed: String, val expected: String)
        val cases = ArrayList<Case>()
        fun adjacent(ch: Char): Char {
            val n = neighbors[ch] ?: return ch
            return n[rng.nextInt(n.length)]
        }
        for (w in words) {
            if (w.length < 5) continue
            // two adjacent-key slips
            val a = w.toCharArray()
            val i = 1 + rng.nextInt(a.size - 2)
            var j = 1 + rng.nextInt(a.size - 2)
            if (j == i) j = (j + 1).coerceAtMost(a.size - 2)
            a[i] = adjacent(a[i])
            a[j] = adjacent(a[j])
            val multi = String(a)
            if (multi != w && !engine.isKnownWord(multi)) cases.add(Case("multi_adjacent", multi, w))

            // extra neighboring letter
            val pos = rng.nextInt(w.length)
            val extra = w.substring(0, pos) + adjacent(w[pos]) + w.substring(pos)
            if (extra != w && !engine.isKnownWord(extra)) cases.add(Case("extra_neighbor", extra, w))

            // doubled letter
            val dpos = rng.nextInt(w.length)
            val doubled = w.substring(0, dpos) + w[dpos] + w.substring(dpos)
            if (!engine.isKnownWord(doubled)) cases.add(Case("doubled", doubled, w))
        }
        // missing spaces
        val pairs = listOf(
            "thankyou" to "thank you",
            "goodnight" to "good night",
            "ofcourse" to "of course",
            "atleast" to "at least",
            "aswell" to "as well",
            "inthe" to "in the",
            "eachother" to "each other",
            "letme" to "let me",
            "seeyou" to "see you",
            "comehere" to "come here",
        )
        for ((typed, expected) in pairs) cases.add(Case("missing_space", typed, expected))

        val byTot = LinkedHashMap<String, Int>()
        val byOk = LinkedHashMap<String, Int>()
        val misses = ArrayList<String>()
        for (c in cases) {
            byTot[c.cat] = (byTot[c.cat] ?: 0) + 1
            val res = engine.suggest(c.typed, bigramPredictor = bigrams)
            val got = if (res.willAutocorrect) res.primary.lowercase() else c.typed.lowercase()
            if (got == c.expected) byOk[c.cat] = (byOk[c.cat] ?: 0) + 1
            else if (misses.size < 25) misses.add(c.cat + " " + c.typed + "->" + got + " want " + c.expected)
        }
        val total = cases.size
        val exact = byOk.values.sum()
        println("SLOPPY total=$total exact=$exact " + "%.1f".format(exact * 100.0 / total))
        for ((cat, n) in byTot) {
            val e = byOk[cat] ?: 0
            println("  $cat $e/$n " + "%.1f".format(e * 100.0 / n))
        }
        println("SLOPPY_MISSES " + misses.joinToString("; "))

        val drinks = listOf("margs", "margarita", "margaritas", "tequila", "epcot", "disney", "beer", "wine")
        val drinkBad = drinks.filter {
            val res = engine.suggest(it, bigramPredictor = bigrams)
            res.willAutocorrect && !res.primary.equals(it, true)
        }
        println("DRINK_CHANGED " + drinkBad)

        val c = TypingSessionController(engine, bigramPredictor = bigrams)
        c.settings = KeyboardSettings(autoCapitalize = false)
        val p = Port()
        for (ch in "textimg tjank scteenshot ") {
            if (ch == ' ') c.onSpace(p) else c.onWordChar(p, ch, false)
        }
        println("SLOPPY_SENTENCE " + p.sb)
    }
}
