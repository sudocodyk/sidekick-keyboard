package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import org.junit.Test
import java.io.File

class CorpusContextEvalTest {
    @Test
    fun midSentenceCapitalizedAndLists() {
        val dictFile = File("src/main/assets/en_words.tsv")
        val engine = dictFile.inputStream().use { SpellEngine.loadFromStream(it) }
        val bigrams = File("src/main/assets/en_bigrams.tsv").inputStream().use { BigramPredictor.loadFromStream(it) }
        val rows = File("/workspace/kb-work/v120/corpus/gutenberg_tokens.tsv").readLines().map {
            val p = it.split('\t'); p[0] to p[1].toInt()
        }
        var capTok = 0L; var capChanged = 0L; var capTypes = 0; var capChangedTypes = 0
        val samples = ArrayList<Triple<String, Int, String>>()
        for ((tok, count) in rows) {
            if (tok.length < 2 || !tok[0].isUpperCase() || tok.drop(1).any { it.isUpperCase() }) continue
            capTok += count; capTypes++
            val res = engine.suggest(tok, previousWord = "the", bigramPredictor = bigrams)
            if (res.willAutocorrect && !res.primary.equals(tok, true)) {
                capChanged += count; capChangedTypes++
                samples.add(Triple(tok, count, res.primary))
            }
        }
        samples.sortByDescending { it.second }
        println("MIDCAP tokens=$capTok changedTokens=$capChanged types=$capTypes changedTypes=$capChangedTypes")
        println("MIDCAP_TOP: " + samples.take(20).joinToString(", ") { it.first + "->" + it.third + "(" + it.second + ")" })

        val names = listOf(
            "Cody", "Dan", "Noah", "Dakota", "Mickey", "Minnie", "Goofy", "Donald", "Daisy", "Pluto",
            "Epcot", "Disney", "Orlando", "Skyliner", "Monorail", "Cinderella", "Magic", "Animal",
            "Hollywood", "Springs", "BoardWalk", "Yacht", "Beach", "Pop", "Art", "Coronado",
            "Spotify", "BlueBubbles", "Titan", "Android", "Google", "Gmail", "Wallet", "Sidekick",
            "margarita", "margaritas", "margs", "tequila", "mojito", "beer", "wine", "cocktail",
            "lol", "tbh", "tho", "omg", "idk", "brb", "ngl", "imo", "btw", "lmao", "eta", "Eta",
            "favorite", "color", "colors", "theater", "neighborhood", "mom", "dad", "ok", "okay",
            "iphone", "youtube", "instagram", "tiktok", "amazon", "uber", "lyft",
            "screenshot", "texting", "thank", "thanks", "please", "building", "cards", "lightning"
        )
        var bad = 0
        val badList = ArrayList<String>()
        for (w in names) {
            val res = engine.suggest(w, previousWord = "the", bigramPredictor = bigrams)
            if (res.willAutocorrect && !res.primary.equals(w, ignoreCase = true)) {
                bad++
                badList.add(w + "->" + res.primary)
            }
        }
        println("NAMELIST n=" + names.size + " changed=" + bad + " " + badList)
    }
}
