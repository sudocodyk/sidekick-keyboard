package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import org.junit.Test
import java.io.File

class FrozenCompareTest {
    @Test
    fun scoreFrozen() {
        val dict = File("src/main/assets/en_words.tsv")
        val engine = dict.inputStream().use { SpellEngine.loadFromStream(it) }
        val bigrams = File("src/main/assets/en_bigrams.tsv").inputStream().use { BigramPredictor.loadFromStream(it) }
        val rows = File("/workspace/kb-work/v120/frozen_3500.tsv").readLines().filter { it.isNotBlank() }.map { it.split('\t') }
        val tot = LinkedHashMap<String, Int>()
        val ok = LinkedHashMap<String, Int>()
        var exact = 0
        for (r in rows) {
            val cat = r[0]; val typed = r[1]; val expected = r[2]
            tot[cat] = (tot[cat] ?: 0) + 1
            val res = engine.suggest(typed, bigramPredictor = bigrams)
            if (res.willAutocorrect && res.primary.equals(expected, true)) {
                exact++
                ok[cat] = (ok[cat] ?: 0) + 1
            }
        }
        println("FROZEN total=" + rows.size + " exact=" + exact + " " + "%.1f".format(exact * 100.0 / rows.size))
        for ((cat, n) in tot) {
            val e = ok[cat] ?: 0
            println("  " + cat + " " + e + "/" + n + " " + "%.1f".format(e * 100.0 / n))
        }
    }
}
