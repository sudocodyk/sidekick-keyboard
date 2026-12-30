package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import org.junit.Test
import java.io.File

class CorpusEvalTest {
    @Test
    fun gutenbergValidTextFalsePositives() {
        val dictFile = File("src/main/assets/en_words.tsv").takeIf { it.isFile } ?: File("app/src/main/assets/en_words.tsv")
        val bigramFile = File("src/main/assets/en_bigrams.tsv").takeIf { it.isFile } ?: File("app/src/main/assets/en_bigrams.tsv")
        val engine = dictFile.inputStream().use { SpellEngine.loadFromStream(it) }
        val bigrams = bigramFile.inputStream().use { BigramPredictor.loadFromStream(it) }
        val rows = File("/workspace/kb-work/v120/corpus/gutenberg_tokens.tsv").readLines().map {
            val p = it.split('\t'); p[0] to p[1].toInt()
        }
        var tokTotal = 0L; var tokFp = 0L; var typeTotal = 0; var typeFp = 0
        val fp = ArrayList<Triple<String, Int, String>>()
        for ((tok, count) in rows) {
            val res = engine.suggest(tok, bigramPredictor = bigrams)
            tokTotal += count; typeTotal++
            if (res.willAutocorrect) {
                tokFp += count; typeFp++
                fp.add(Triple(tok, count, res.primary))
            }
        }
        fp.sortByDescending { it.second }
        val out = File("/workspace/kb-work/v120/corpus/fp_" + (System.getenv("EVAL_TAG") ?: "cur") + ".tsv")
        out.writeText(fp.joinToString("\n") { "${it.first}\t${it.second}\t${it.third}" })
        println("CORPUS tokens=$tokTotal fpTokens=$tokFp (%.3f%%) types=$typeTotal fpTypes=$typeFp (%.3f%%)".format(tokFp * 100.0 / tokTotal, typeFp * 100.0 / typeTotal))
        println("TOP_FP: " + fp.take(150).joinToString(", ") { "${it.first}->${it.third}(${it.second})" })
    }
}
