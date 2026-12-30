package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.PhysicalKeyRouter
import com.sudocodyk.sidekickkeyboard.engine.QwertyLayout
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Rigorous large-scale evaluation for Sidekick QWERTY v1.2.0:
 * - 3,000+ varied unseen typos across 6 categories (including 3-4 letter words), strictly excluded from COMMON_MISSPELLINGS
 * - 1,500+ correctly typed casual + everyday English tokens to measure false-positive rate
 * - Full-sentence IME key-path tests across field types + flaky InputConnection (null reads, delayed selection, -1 composing)
 * - Latency percentiles (p50, p95, p99) and heap memory footprint
 */
class V120RigorousEvaluationTest {

    companion object {
        private lateinit var engine: SpellEngine
        private lateinit var bigrams: BigramPredictor
        private lateinit var topWords: List<Pair<String, Long>>
        private var loadMs: Double = 0.0
        private var heapDeltaMb: Double = 0.0

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val dictFile = listOf(
                File("src/main/assets/en_words.tsv"),
                File("app/src/main/assets/en_words.tsv"),
            ).first { it.isFile }
            val bigramFile = listOf(
                File("src/main/assets/en_bigrams.tsv"),
                File("app/src/main/assets/en_bigrams.tsv"),
            ).first { it.isFile }

            topWords = dictFile.readLines()
                .mapNotNull { line ->
                    val tab = line.indexOf('\t')
                    if (tab > 0) line.substring(0, tab) to (line.substring(tab + 1).toLongOrNull() ?: 1L) else null
                }

            System.gc()
            val memBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
            val t0 = System.nanoTime()
            engine = dictFile.inputStream().use { SpellEngine.loadFromStream(it) }
            bigrams = bigramFile.inputStream().use { BigramPredictor.loadFromStream(it) }
            loadMs = (System.nanoTime() - t0) / 1_000_000.0
            val memAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
            heapDeltaMb = ((memAfter - memBefore).coerceAtLeast(0L)) / (1024.0 * 1024.0)
        }
    }

    private fun qwertyNeighbors(ch: Char): List<Char> =
        ('a'..'z').filter { it != ch && QwertyLayout.areAdjacentKeys(ch, it) }

    @Test
    fun largeScaleUnseenTypoEvaluationAndLatency() {
        val rng = Random(20261230L)
        val validSet = topWords.map { it.first }.toHashSet()
        // Use top 1500 common English words (len >= 3, all lowercase letters)
        val pool = topWords.take(1500).map { it.first }.filter { it.length >= 3 && it.all { c -> c in 'a'..'z' } }
        val pool34 = pool.filter { it.length in 3..4 }
        val pool5p = pool.filter { it.length >= 5 }

        data class TypoCase(val category: String, val typed: String, val expected: String)
        val cases = ArrayList<TypoCase>(3500)
        val seen = HashSet<String>()

        fun tryAdd(cat: String, typed: String, expected: String): Boolean {
            if (typed == expected || typed.length < 3) return false
            if (typed in validSet || engine.isKnownWord(typed)) return false
            if (SpellEngine.COMMON_MISSPELLINGS.containsKey(typed)) return false
            if (!seen.add("$cat:$typed")) return false
            cases.add(TypoCase(cat, typed, expected))
            return true
        }

        // Category 1: 3-4 letter adjacent-key substitution (target 600)
        var guard = 0
        while (cases.count { it.category == "adj_3_4" } < 600 && guard++ < 20000) {
            val w = pool34[rng.nextInt(pool34.size)]
            val pos = rng.nextInt(w.length)
            val nbrs = qwertyNeighbors(w[pos])
            if (nbrs.isEmpty()) continue
            val typo = w.substring(0, pos) + nbrs[rng.nextInt(nbrs.size)] + w.substring(pos + 1)
            tryAdd("adj_3_4", typo, w)
        }

        // Category 2: 3-4 letter transposition (target 400)
        guard = 0
        while (cases.count { it.category == "trans_3_4" } < 400 && guard++ < 20000) {
            val w = pool34[rng.nextInt(pool34.size)]
            val pos = rng.nextInt(w.length - 1)
            if (w[pos] == w[pos + 1]) continue
            val typo = w.substring(0, pos) + w[pos + 1] + w[pos] + w.substring(pos + 2)
            tryAdd("trans_3_4", typo, w)
        }

        // Category 3: 5+ letter adjacent-key substitution (target 600)
        guard = 0
        while (cases.count { it.category == "adj_5p" } < 600 && guard++ < 20000) {
            val w = pool5p[rng.nextInt(pool5p.size)]
            val pos = rng.nextInt(w.length)
            val nbrs = qwertyNeighbors(w[pos])
            if (nbrs.isEmpty()) continue
            val typo = w.substring(0, pos) + nbrs[rng.nextInt(nbrs.size)] + w.substring(pos + 1)
            tryAdd("adj_5p", typo, w)
        }

        // Category 4: 5+ letter transposition (target 500)
        guard = 0
        while (cases.count { it.category == "trans_5p" } < 500 && guard++ < 20000) {
            val w = pool5p[rng.nextInt(pool5p.size)]
            val pos = rng.nextInt(w.length - 1)
            if (w[pos] == w[pos + 1]) continue
            val typo = w.substring(0, pos) + w[pos + 1] + w[pos] + w.substring(pos + 2)
            tryAdd("trans_5p", typo, w)
        }

        // Category 5: Missing letter / omission (5+ letter, target 500)
        guard = 0
        while (cases.count { it.category == "omit_5p" } < 500 && guard++ < 20000) {
            val w = pool5p[rng.nextInt(pool5p.size)]
            val pos = 1 + rng.nextInt(w.length - 1) // omit non-initial letter
            val typo = w.removeRange(pos, pos + 1)
            tryAdd("omit_5p", typo, w)
        }

        // Category 6: Extra / bounced / adjacent-inserted letter (target 500)
        guard = 0
        while (cases.count { it.category == "ins_bounce" } < 500 && guard++ < 20000) {
            val w = pool[rng.nextInt(pool.size)]
            val pos = rng.nextInt(w.length)
            val insertChar = if (rng.nextBoolean()) {
                w[pos] // physical key bounce
            } else {
                val nbrs = qwertyNeighbors(w[pos])
                if (nbrs.isEmpty()) w[pos] else nbrs[rng.nextInt(nbrs.size)]
            }
            val typo = w.substring(0, pos) + insertChar + w.substring(pos)
            tryAdd("ins_bounce", typo, w)
        }

        // Category 7: 2-edit typos on 6+ letter words (target 400)
        val pool6p = pool.filter { it.length >= 6 }
        guard = 0
        while (cases.count { it.category == "two_edit_6p" } < 400 && guard++ < 30000) {
            val w = pool6p[rng.nextInt(pool6p.size)]
            // Apply 1 transposition or omission + 1 adjacent-key sub
            val p1 = 1 + rng.nextInt(w.length - 2)
            val mid = w.substring(0, p1) + w[p1 + 1] + w[p1] + w.substring(p1 + 2)
            val p2 = rng.nextInt(mid.length)
            if (p2 == p1 || p2 == p1 + 1) continue
            val nbrs = qwertyNeighbors(mid[p2])
            if (nbrs.isEmpty()) continue
            val typo = mid.substring(0, p2) + nbrs[rng.nextInt(nbrs.size)] + mid.substring(p2 + 1)
            if (SpellEngine.damerauLevenshtein(typo, w) == 2) {
                tryAdd("two_edit_6p", typo, w)
            }
        }

        File("/workspace/kb-work/v120/frozen_3500.tsv").writeText(cases.joinToString("\n") { it.category + "\t" + it.typed + "\t" + it.expected })

        // Warmup JIT
        repeat(100) { i -> engine.suggest(cases[i % cases.size].typed, bigramPredictor = bigrams) }

        val latenciesUs = LongArray(cases.size)
        val byCatTotal = LinkedHashMap<String, Int>()
        val byCatExact = LinkedHashMap<String, Int>()
        val byCatNone = LinkedHashMap<String, Int>()
        val byCatWrong = LinkedHashMap<String, Int>()
        val sampleMisses = LinkedHashMap<String, MutableList<String>>()

        for (i in cases.indices) {
            val c = cases[i]
            byCatTotal[c.category] = (byCatTotal[c.category] ?: 0) + 1
            val t0 = System.nanoTime()
            val res = engine.suggest(c.typed, bigramPredictor = bigrams)
            latenciesUs[i] = (System.nanoTime() - t0) / 1000L

            if (res.willAutocorrect && res.primary.equals(c.expected, ignoreCase = true)) {
                byCatExact[c.category] = (byCatExact[c.category] ?: 0) + 1
            } else if (!res.willAutocorrect) {
                byCatNone[c.category] = (byCatNone[c.category] ?: 0) + 1
                val list = sampleMisses.getOrPut(c.category) { ArrayList() }
                if (list.size < 6) list.add("${c.typed}->NONE(want ${c.expected}, pills=${res.pills.map { it.label }})")
            } else {
                byCatWrong[c.category] = (byCatWrong[c.category] ?: 0) + 1
                val list = sampleMisses.getOrPut(c.category) { ArrayList() }
                if (list.size < 6) list.add("${c.typed}->${res.primary}(want ${c.expected})")
            }
        }

        latenciesUs.sort()
        val p50 = latenciesUs[latenciesUs.size / 2]
        val p95 = latenciesUs[(latenciesUs.size * 95) / 100]
        val p99 = latenciesUs[(latenciesUs.size * 99) / 100]
        val totalExact = byCatExact.values.sum()
        val totalNone = byCatNone.values.sum()
        val totalWrong = byCatWrong.values.sum()

        println("RIGOROUS_SUMMARY: total=${cases.size} exact=$totalExact (%.1f%%) none=$totalNone wrong=$totalWrong load_ms=%.1f heap_mb=%.1f p50=${p50}us p95=${p95}us p99=${p99}us".format(
            totalExact * 100.0 / cases.size, loadMs, heapDeltaMb
        ))
        for ((cat, tot) in byCatTotal) {
            val ex = byCatExact[cat] ?: 0
            val no = byCatNone[cat] ?: 0
            val wr = byCatWrong[cat] ?: 0
            println("  CAT $cat: $ex/$tot (%.1f%%) none=$no wrong=$wr samples=${sampleMisses[cat] ?: emptyList<String>()}".format(ex * 100.0 / tot))
        }

        assertTrue("Expected >= 3000 unseen typo cases, got ${cases.size}", cases.size >= 3000)
        assertTrue("Expected p95 < 2000us, got ${p95}us", p95 < 2000L)
    }

    @Test
    fun largeCasualValidTextCorpusHasNearZeroFalsePositives() {
        val sentences = listOf(
            "Hey what time are we heading to Epcot tomorrow morning",
            "Honestly I think we should grab coffee first and then take the Skyliner over",
            "Lol tbh that makes way more sense tho I kinda wanna sleep in a little",
            "Yeah same ngl my feet are already sore from walking around Disney all day",
            "Do you know what our ETA is for the hotel shuttle",
            "Probably around 8 or 9 depending on traffic near the airport",
            "Wait did you book our Lightning Lanes for Cosmic Rewind and Test Track",
            "Yep got both of them locked in plus dinner at the Yacht Club",
            "Omg yay that is gonna be so good I love that place",
            "Nooo way we actually got a reservation for New Years Eve",
            "Soooo excited rn this trip is already the best vacation ever",
            "Can you check if my credit cards are loaded in Google Wallet",
            "Yeah I switched the red button shortcut on my Titan to open Wallet",
            "The physical keyboard feels way better now with the new Sidekick update",
            "Before it was letting dumb typos slip right through in BlueBubbles",
            "Now it fixes stuff like cards and building automatically when you hit space",
            "Even casual words like lol tbh tho omg bruh prolly gonna wanna stay untouched",
            "Oh and if you ever want to keep a weird word just tap it in quotes or hit backspace",
            "My favorite camera app on this phone is still GCam because stock is blurry",
            "Let me know when you board the flight and send me a text on wifi",
            "Will do btw I packed extra chargers battery packs and rain jackets just in case",
            "Good call Florida weather is always unpredictable in December",
            "Haha true one minute it is sunny and the next minute it is pouring rain",
            "We should definitely stop by the monorail resorts to see the holiday decorations",
            "Mickey Minnie Goofy Donald Daisy and Pluto were all out near Main Street yesterday",
            "Also check out v1.2.0 and 50mp photos on the 2x lens when we get there",
            "NASA and WDW acronyms and iPhone mixed case should never get mangled either",
            "Ok cool brb gotta grab my suitcase and passport before we leave for AUS",
            "Alright safe travels see you in Orlando soon",
            "Thanks man appreciate it talk to you once we land",
        )
        // Build a 1,500+ token corpus by combining the casual sentences with top 1,200 real English words
        val tokens = ArrayList<String>(1600)
        for (s in sentences) {
            tokens.addAll(s.split(" ").filter { it.isNotBlank() })
        }
        val extraRealWords = topWords.take(1250).map { it.first }
            .filter { it.length >= 2 && it.all { c -> c in 'a'..'z' } }
            .filterNot { SpellEngine.HIGH_CONFIDENCE_CONTRACTIONS.containsKey(it) }
        tokens.addAll(extraRealWords)

        var falsePos = 0
        val fpSamples = mutableListOf<String>()
        for (w in tokens) {
            val res = engine.suggest(w, bigramPredictor = bigrams)
            if (res.willAutocorrect) {
                falsePos++
                if (fpSamples.size < 15) fpSamples.add("$w->${res.primary}")
            }
        }
        val fpRate = falsePos * 100.0 / tokens.size
        println("RIGOROUS_VALID: total=${tokens.size} false_pos=$falsePos (%.2f%%) samples=$fpSamples".format(fpRate))
        assertTrue("Expected >= 1500 valid tokens, got ${tokens.size}", tokens.size >= 1500)
        assertTrue("Expected false-positive rate <= 0.5%%, got %.2f%%: $fpSamples".format(fpRate), fpRate <= 0.5)
    }

    /**
     * Simulates flaky InputConnection behaviors seen on real Android 16/17 devices:
     * - delayed selection callbacks (arriving 1-2 keystrokes late)
     * - intermittent null/empty getTextBeforeCursor() reads
     * - candidatesStart=-1, candidatesEnd=-1 (Flutter/BlueBubbles/Compose)
     * - external cursor taps mid-word
     */
    private class FlakyInputConnection(
        private val router: PhysicalKeyRouter,
        private val dropComposing: Boolean = false,
        private val delaySelectionBy: Int = 0,
        private val returnEmptyBeforeCursor: Boolean = false,
    ) : TextPort {
        private val committed = StringBuilder()
        private var composing = ""
        private var prevSel = 0
        private val pendingCallbacks = ArrayDeque<() -> Unit>()

        val text: String get() = committed.toString() + composing

        private fun enqueueSelection() {
            val newSel = text.length
            val oldSel = prevSel
            prevSel = newSel
            val cb: () -> Unit = {
                if (dropComposing) {
                    if (composing.isNotEmpty()) {
                        committed.append(composing)
                        composing = ""
                    }
                    router.onUpdateSelection(this, oldSel, oldSel, newSel, newSel, -1, -1)
                } else {
                    val cs = if (composing.isEmpty()) -1 else committed.length
                    val ce = if (composing.isEmpty()) -1 else text.length
                    router.onUpdateSelection(this, oldSel, oldSel, newSel, newSel, cs, ce)
                }
            }
            if (delaySelectionBy <= 0) {
                cb()
            } else {
                pendingCallbacks.addLast(cb)
                while (pendingCallbacks.size > delaySelectionBy) {
                    pendingCallbacks.removeFirst().invoke()
                }
            }
        }

        fun flushDelayedSelections() {
            while (pendingCallbacks.isNotEmpty()) {
                pendingCallbacks.removeFirst().invoke()
            }
        }

        override fun getTextBeforeCursor(n: Int): CharSequence {
            if (returnEmptyBeforeCursor) return ""
            val all = text
            return if (all.length <= n) all else all.substring(all.length - n)
        }

        override fun setComposingText(text: CharSequence) {
            composing = text.toString()
            enqueueSelection()
        }

        override fun commitText(text: CharSequence) {
            composing = ""
            committed.append(text)
            enqueueSelection()
        }

        override fun finishComposingText() {
            committed.append(composing)
            composing = ""
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            if (composing.isNotEmpty()) finishComposingText()
            val del = minOf(beforeLength, committed.length)
            committed.delete(committed.length - del, committed.length)
            enqueueSelection()
        }
    }

    private fun typeSentence(router: PhysicalKeyRouter, ic: FlakyInputConnection, s: String) {
        for (ch in s) {
            when (ch) {
                ' ' -> {
                    router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(PhysicalKeyRouter.KEYCODE_SPACE, ' '.code))
                    router.onKeyUp(PhysicalKeyRouter.KEYCODE_SPACE)
                }
                else -> {
                    val kc = 29 + (ch.lowercaseChar() - 'a').coerceIn(0, 25)
                    router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(kc, ch.code, shiftPressed = ch.isUpperCase()))
                    router.onKeyUp(kc)
                }
            }
        }
        ic.flushDelayedSelections()
    }

    @Test
    fun fullSentencesAcrossFlakyInputConnectionsAndDelayedSelections() {
        val configs = listOf(
            Triple(false, 0, false), // normal EditText
            Triple(true, 0, false),  // Flutter / BlueBubbles / Compose (-1 composing)
            Triple(false, 1, false), // 1-keystroke delayed selection callback
            Triple(true, 1, false),  // Flutter + 1-keystroke delayed selection
            Triple(true, 0, true),   // Flutter + null/empty getTextBeforeCursor
        )
        for ((dropComp, delay, emptyBefore) in configs) {
            val controller = TypingSessionController(engine, bigramPredictor = bigrams)
            controller.settings = KeyboardSettings(autoCapitalize = false)
            val router = PhysicalKeyRouter(controller)
            val ic = FlakyInputConnection(router, dropComp, delay, emptyBefore)
            router.onStartInput(
                InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                restarting = false,
                port = ic,
            )

            typeSentence(router, ic, "i wnat rhat ans teh csrds becuase im builidng something good ")
            if (emptyBefore) {
                assertEquals(
                    "Unreadable editor must leave typed text unchanged for dropComp=$dropComp delay=$delay",
                    "i wnat rhat ans teh csrds becuase im builidng something good ",
                    ic.text,
                )
            } else {
                assertEquals(
                    "Failed for dropComp=$dropComp delay=$delay emptyBefore=$emptyBefore",
                    "I want that and the cards because I'm building something good ",
                    ic.text,
                )
            }
        }
    }

    @Test
    fun externalCursorJumpMidWordClearsComposingSafely() {
        val controller = TypingSessionController(engine, bigramPredictor = bigrams)
        controller.settings = KeyboardSettings(autoCapitalize = false)
        val router = PhysicalKeyRouter(controller)
        val ic = FlakyInputConnection(router, dropComposing = true)
        router.onStartInput(InputTypeGuard.TYPE_CLASS_TEXT, false, ic)

        typeSentence(router, ic, "hello ")
        // Start typing "rha", then user taps cursor to position 0 (external jump)
        for (ch in "rha") {
            router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(29, ch.code))
            router.onKeyUp(29)
        }
        assertEquals("rha", controller.composingWord)
        // Simulate user tapping to index 0 (selection jump, before-cursor no longer ends with "rha")
        val jumped = router.onUpdateSelection(
            port = object : TextPort by ic {
                override fun getTextBeforeCursor(n: Int): CharSequence = ""
            },
            oldSelStart = 9, oldSelEnd = 9, newSelStart = 0, newSelEnd = 0,
            candidatesStart = -1, candidatesEnd = -1,
        )
        assertTrue("External jump to index 0 must clear composing", jumped)
        assertEquals("", controller.composingWord)
    }
}
