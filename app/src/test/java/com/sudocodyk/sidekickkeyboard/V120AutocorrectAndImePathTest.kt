package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.BigramPredictor
import com.sudocodyk.sidekickkeyboard.engine.InputTypeGuard
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.PhysicalKeyRouter
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.SuggestionResult
import com.sudocodyk.sidekickkeyboard.engine.TextPort
import com.sudocodyk.sidekickkeyboard.engine.TypingSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * v1.2.0 end-to-end IME key-event path tests + iPhone-style autocorrect benchmark.
 * Exercises PhysicalKeyRouter + TypingSessionController + SpellEngine + BigramPredictor
 * through realistic fake InputConnections simulating EditText, Flutter/BlueBubbles,
 * Compose, and WebView selection callbacks.
 */
class V120AutocorrectAndImePathTest {

    companion object {
        private lateinit var engine: SpellEngine
        private lateinit var bigrams: BigramPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val dictFile = listOf(
                File("src/main/assets/en_words.tsv"),
                File("app/src/main/assets/en_words.tsv"),
            ).first { it.isFile }
            engine = dictFile.inputStream().use { SpellEngine.loadFromStream(it) }

            val bigramFile = listOf(
                File("src/main/assets/en_bigrams.tsv"),
                File("app/src/main/assets/en_bigrams.tsv"),
            ).first { it.isFile }
            bigrams = bigramFile.inputStream().use { BigramPredictor.loadFromStream(it) }
        }
    }

    /**
     * Simulates an Android InputConnection with configurable editor quirks:
     * - [dropComposingOnUpdate]: like Flutter (BlueBubbles) / Compose / WebView that emit
     *   onUpdateSelection(..., candidatesStart = -1, candidatesEnd = -1) after every edit.
     */
    private class SimInputConnection(
        private val router: PhysicalKeyRouter,
        private val dropComposingOnUpdate: Boolean = false,
    ) : TextPort {
        private val committed = StringBuilder()
        private var composing = ""
        private var prevSel = 0

        val text: String get() = committed.toString() + composing

        private fun fireSelection() {
            val newSel = text.length
            val oldSel = prevSel
            prevSel = newSel
            if (dropComposingOnUpdate) {
                if (composing.isNotEmpty()) {
                    committed.append(composing)
                    composing = ""
                }
                router.onUpdateSelection(this, oldSel, oldSel, newSel, newSel, -1, -1)
            } else {
                val candStart = if (composing.isEmpty()) -1 else committed.length
                val candEnd = if (composing.isEmpty()) -1 else text.length
                router.onUpdateSelection(this, oldSel, oldSel, newSel, newSel, candStart, candEnd)
            }
        }

        override fun getTextBeforeCursor(n: Int): CharSequence {
            val all = text
            return if (all.length <= n) all else all.substring(all.length - n)
        }

        override fun setComposingText(text: CharSequence) {
            composing = text.toString()
            fireSelection()
        }

        override fun commitText(text: CharSequence) {
            composing = ""
            committed.append(text)
            fireSelection()
        }

        override fun finishComposingText() {
            committed.append(composing)
            composing = ""
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            if (composing.isNotEmpty()) finishComposingText()
            val del = minOf(beforeLength, committed.length)
            committed.delete(committed.length - del, committed.length)
            fireSelection()
        }
    }

    private fun sendText(router: PhysicalKeyRouter, ic: SimInputConnection, s: String) {
        for (ch in s) {
            when (ch) {
                ' ' -> {
                    router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(PhysicalKeyRouter.KEYCODE_SPACE, ' '.code))
                    router.onKeyUp(PhysicalKeyRouter.KEYCODE_SPACE)
                }
                else -> {
                    val keyCode = 29 + (ch.lowercaseChar() - 'a').coerceIn(0, 25)
                    router.onKeyDown(
                        ic,
                        PhysicalKeyRouter.KeyInput(
                            keyCode = keyCode,
                            unicodeChar = ch.code,
                            shiftPressed = ch.isUpperCase(),
                        ),
                    )
                    router.onKeyUp(keyCode)
                }
            }
        }
    }

    private fun sendBackspace(router: PhysicalKeyRouter, ic: SimInputConnection) {
        router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(PhysicalKeyRouter.KEYCODE_DEL, 0))
        router.onKeyUp(PhysicalKeyRouter.KEYCODE_DEL)
    }

    @Test
    fun realKeyPathFixesRhatAnsCsrdsBuilidngAndEverydayTyposInNormalAndFlutterEditors() {
        val fieldTypes = listOf(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_CAP_SENTENCES,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_AUTO_COMPLETE,
        )

        for (dropComposing in listOf(false, true)) {
            for (inputType in fieldTypes) {
                val controller = TypingSessionController(engine, bigramPredictor = bigrams)
                controller.settings = KeyboardSettings(autoCapitalize = false)
                val router = PhysicalKeyRouter(controller)
                val ic = SimInputConnection(router, dropComposingOnUpdate = dropComposing)
                router.onStartInput(inputType, restarting = false, port = ic)

                sendText(router, ic, "rhat ans teh adn hte becuase jsut wnat csrds builidng ")
                assertEquals(
                    "Failed for dropComposing=$dropComposing inputType=0x" + inputType.toString(16),
                    "that and the and the because just want cards building ",
                    ic.text,
                )
            }
        }
    }

    @Test
    fun lightingLanesAndBackspaceUndoWorkThroughRealKeyPath() {
        for (dropComposing in listOf(false, true)) {
            val controller = TypingSessionController(engine, bigramPredictor = bigrams)
            controller.settings = KeyboardSettings(autoCapitalize = false)
            val router = PhysicalKeyRouter(controller)
            val ic = SimInputConnection(router, dropComposingOnUpdate = dropComposing)
            router.onStartInput(InputTypeGuard.TYPE_CLASS_TEXT, restarting = false, port = ic)

            sendText(router, ic, "my lighting lanes ")
            assertEquals("my lightning lanes ", ic.text)

            // Backspace undoes retroactive phrase fix cleanly
            sendBackspace(router, ic)
            assertEquals("my lighting lanes ", ic.text)
        }
    }

    @Test
    fun altApostropheInsideContractionKeepsComposingAliveOnTitan() {
        val controller = TypingSessionController(engine, bigramPredictor = bigrams)
        controller.settings = KeyboardSettings(autoCapitalize = false)
        val router = PhysicalKeyRouter(controller)
        val ic = SimInputConnection(router, dropComposingOnUpdate = true)
        router.onStartInput(InputTypeGuard.TYPE_CLASS_TEXT, restarting = false, port = ic)

        sendText(router, ic, "don")
        // Simulate Titan Alt+key producing apostrophe
        router.onKeyDown(ic, PhysicalKeyRouter.KeyInput(keyCode = 75, unicodeChar = '\''.code, altPressed = true))
        router.onKeyUp(75)
        sendText(router, ic, "t ")
        assertEquals("don't ", ic.text)
    }

    @Test
    fun restartingInputMidWordDoesNotWipeComposing() {
        val controller = TypingSessionController(engine, bigramPredictor = bigrams)
        controller.settings = KeyboardSettings(autoCapitalize = false)
        val router = PhysicalKeyRouter(controller)
        val ic = SimInputConnection(router, dropComposingOnUpdate = true)
        val fieldType = InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        router.onStartInput(fieldType, restarting = false, port = ic)

        sendText(router, ic, "rh")
        // Layout change / recomposition restarts input with same field type mid-word
        router.onStartInput(fieldType, restarting = true, port = ic)
        sendText(router, ic, "at ")
        assertEquals("that ", ic.text)
    }

    @Test
    fun passwordVisiblePasswordEmailAndUrlFieldsNeverAutocorrect() {
        val blockedTypes = listOf(
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_PASSWORD,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_URI,
        )
        for (inputType in blockedTypes) {
            val controller = TypingSessionController(engine, bigramPredictor = bigrams)
            val router = PhysicalKeyRouter(controller)
            val ic = SimInputConnection(router, dropComposingOnUpdate = true)
            router.onStartInput(inputType, restarting = false, port = ic)

            sendText(router, ic, "rhat ans teh ")
            assertEquals("Field 0x" + inputType.toString(16) + " must never autocorrect", "rhat ans teh ", ic.text)
        }
    }

    @Test
    fun filterFieldOffersSuggestionsWithoutAutocorrecting() {
        var lastSuggestions: SuggestionResult? = null
        val controller = TypingSessionController(
            spellEngine = engine,
            bigramPredictor = bigrams,
            onSuggestionsChanged = { lastSuggestions = it },
        )
        val router = PhysicalKeyRouter(controller)
        val ic = SimInputConnection(router)
        router.onStartInput(InputTypeGuard.TYPE_CLASS_TEXT or InputTypeGuard.TYPE_TEXT_VARIATION_FILTER, false, ic)

        sendText(router, ic, "rhat")
        assertNotNull(lastSuggestions)
        assertFalse(lastSuggestions!!.willAutocorrect)
        sendText(router, ic, " ")
        assertEquals("rhat ", ic.text)
    }

    @Test
    fun threeSlotIphoneBarAndDeliberateRejectionLearning() {
        val freshDict = listOf(
            File("src/main/assets/en_words.tsv"),
            File("app/src/main/assets/en_words.tsv"),
        ).first { it.isFile }.inputStream().use { SpellEngine.loadFromStream(it) }

        val learned = mutableListOf<String>()
        var lastSuggestions: SuggestionResult? = null
        val controller = TypingSessionController(
            spellEngine = freshDict,
            bigramPredictor = bigrams,
            onLearnPersonalWord = { learned.add(it) },
            onSuggestionsChanged = { lastSuggestions = it },
        )
        controller.settings = KeyboardSettings(autoCapitalize = false)
        val router = PhysicalKeyRouter(controller)
        val ic = SimInputConnection(router, dropComposingOnUpdate = true)
        router.onStartInput(InputTypeGuard.TYPE_CLASS_TEXT, false, ic)

        sendText(router, ic, "rhat")
        val sug = lastSuggestions!!
        assertTrue(sug.willAutocorrect)
        assertTrue("Left slot must be quoted literal", sug.pills[0].label == "\"rhat\"" && sug.pills[0].isLiteral)
        assertTrue("Middle slot must be highlighted correction", sug.pills[1].label == "that" && sug.pills[1].isHighlighted)

        // Tap quoted literal word -> keeps "rhat" this time, but a common typo is not learned yet
        controller.onPickSuggestion(ic, sug.pills[0])
        assertEquals("rhat ", ic.text)
        assertTrue(learned.none { it.equals("rhat", true) })
        assertTrue(!freshDict.isPersonalWord("rhat"))
    }

    @Test
    fun shortWordAdjacentKeyTypoClassIsBroadlyFixed() {
        val cases = mapOf(
            "rhat" to "that",
            "ans" to "and",
            "abd" to "and",
            "anf" to "and",
            "amd" to "and",
            "tje" to "the",
            "thr" to "the",
            "ghe" to "the",
            "rhe" to "the",
            "tge" to "the",
            "thw" to "the",
            "yiu" to "you",
            "tou" to "you",
            "ypu" to "you",
            "yoy" to "you",
            "thst" to "that",
            "tjis" to "this",
            "rhis" to "this",
            "thid" to "this",
            "wuth" to "with",
            "wirh" to "with",
            "witj" to "with",
            "eith" to "with",
            "hsve" to "have",
            "havw" to "have",
            "feom" to "from",
            "fron" to "from",
            "whst" to "what",
            "whay" to "what",
            "jusr" to "just",
            "jyst" to "just",
            "lile" to "like",
            "likw" to "like",
            "wabt" to "want",
            "wsnt" to "want",
            "wanr" to "want",
            "goos" to "good",
            "gppd" to "good",
            "giid" to "good",
            "knpw" to "know",
            "jnow" to "know",
            "knoe" to "know",
            "yime" to "time",
            "timw" to "time",
            "csrd" to "card",
            "csrds" to "cards",
            "sone" to "some",
            "somw" to "some",
            "cime" to "come",
            "cpme" to "come",
            "mske" to "make",
            "tske" to "take",
            "gice" to "give",
            "sre" to "are",
            "arw" to "are",
            "noy" to "not",
            "npt" to "not",
            "ont" to "not",
            "bjt" to "but",
            "byt" to "but",
            "csn" to "can",
            "gey" to "get",
            "grt" to "get",
            "goy" to "got",
            "gpt" to "got",
            "oyt" to "out",
            "nwo" to "now",
            "npw" to "now",
            "hwo" to "how",
            "hpw" to "how",
            "wjy" to "why",
            "wht" to "why",
            "ehy" to "why",
            "lppk" to "look",
            "nwwd" to "need",
            "fppd" to "food",
        )
        val failures = mutableListOf<String>()
        for ((typed, want) in cases) {
            val res = engine.suggest(typed, bigramPredictor = bigrams)
            if (!res.willAutocorrect || res.primary != want) {
                failures.add("$typed -> ${if (res.willAutocorrect) res.primary else "NONE"} (want $want)")
            }
        }
        assertTrue("Short-word adjacent-key failures: $failures", failures.isEmpty())
    }

    @Test
    fun heldOutBenchmarkCorrectionRateFalsePositiveRateAndLatency() {
        val typos = listOf(
            "csrds" to "cards", "builidng" to "building", "rhat" to "that", "ans" to "and",
            "teh" to "the", "hte" to "the", "tge" to "the", "thw" to "the",
            "adn" to "and", "nad" to "and", "anf" to "and", "taht" to "that",
            "thta" to "that", "waht" to "what", "whta" to "what", "jsut" to "just",
            "juts" to "just", "wnat" to "want", "watn" to "want", "wiht" to "with",
            "wtih" to "with", "htis" to "this", "tihs" to "this", "thsi" to "this",
            "fomr" to "from", "frmo" to "from", "hvae" to "have", "ahve" to "have",
            "liek" to "like", "lkie" to "like", "tiem" to "time", "wrok" to "work",
            "konw" to "know", "knwo" to "know", "yuo" to "you", "becuase" to "because",
            "becasue" to "because", "beacuse" to "because", "definately" to "definitely",
            "definitly" to "definitely", "defintely" to "definitely", "tommorow" to "tomorrow",
            "tomorow" to "tomorrow", "tommorw" to "tomorrow", "seperate" to "separate",
            "recieve" to "receive", "wierd" to "weird", "freind" to "friend",
            "firend" to "friend", "thier" to "their", "peopel" to "people",
            "poeple" to "people", "woudl" to "would", "wuold" to "would",
            "shoudl" to "should", "coudl" to "could", "goign" to "going",
            "gonig" to "going", "goinf" to "going", "abuot" to "about",
            "abput" to "about", "thnik" to "think", "thibk" to "think",
            "thimk" to "think", "rigth" to "right", "rihgt" to "right",
            "nigth" to "night", "tonigth" to "tonight", "tonihgt" to "tonight",
            "wehre" to "where", "whre" to "where", "tehre" to "there",
            "thre" to "there", "phoen" to "phone", "pohne" to "phone",
            "phonr" to "phone", "keybaord" to "keyboard", "keybord" to "keyboard",
            "camrea" to "camera", "camra" to "camera", "buton" to "button",
            "bottm" to "bottom", "walet" to "wallet", "wallett" to "wallet",
            "creidt" to "credit", "crdit" to "credit", "thabks" to "thanks",
            "thansk" to "thanks", "tnanks" to "thanks", "hwllo" to "hello",
            "gppd" to "good", "giid" to "good", "plwase" to "please",
            "pleae" to "please", "plase" to "please", "sory" to "sorry",
            "sorru" to "sorry", "workign" to "working", "workng" to "working",
            "wroking" to "working", "messgae" to "message", "mesage" to "message",
            "messge" to "message", "autocorect" to "autocorrect", "autocrrect" to "autocorrect",
            "diseny" to "disney", "ecpot" to "epcot", "ligthning" to "lightning",
            "lightining" to "lightning", "resturant" to "restaurant", "restaraunt" to "restaurant",
            "reservaton" to "reservation", "tickte" to "ticket", "tikcet" to "ticket",
            "fligth" to "flight", "airprot" to "airport", "hoetl" to "hotel",
            "vacaton" to "vacation", "bithday" to "birthday", "chrismas" to "christmas",
            "wednesay" to "wednesday", "wensday" to "wednesday", "thrusday" to "thursday",
            "satruday" to "saturday", "febuary" to "february", "minues" to "minutes",
            "minuts" to "minutes", "yesteday" to "yesterday", "actully" to "actually",
            "actualy" to "actually", "acutal" to "actual", "basicaly" to "basically",
            "belive" to "believe", "beleive" to "believe", "calender" to "calendar",
            "certian" to "certain", "chagne" to "change", "comign" to "coming",
            "comming" to "coming", "completly" to "completely", "diffrent" to "different",
            "diferent" to "different", "disapear" to "disappear", "disapoint" to "disappoint",
            "enviroment" to "environment", "everythign" to "everything", "evrything" to "everything",
            "fianlly" to "finally", "finaly" to "finally", "foward" to "forward",
            "goverment" to "government", "happend" to "happened", "havign" to "having",
            "immediatly" to "immediately", "importnat" to "important", "intresting" to "interesting",
            "languge" to "language", "libary" to "library", "mornign" to "morning",
            "mroning" to "morning", "necesary" to "necessary", "neccessary" to "necessary",
            "occured" to "occurred", "orginal" to "original", "posible" to "possible",
            "prety" to "pretty", "prtty" to "pretty", "probly" to "probably",
            "probaly" to "probably", "problme" to "problem", "remeber" to "remember",
            "rember" to "remember", "scedule" to "schedule", "somethign" to "something",
            "somthing" to "something", "sometims" to "sometimes", "suprise" to "surprise",
            "thoguht" to "thought", "togehter" to "together", "togther" to "together",
            "unfortunatly" to "unfortunately", "untill" to "until", "writting" to "writing",
            "dont" to "don't", "cant" to "can't", "wont" to "won't", "didnt" to "didn't",
            "doesnt" to "doesn't", "isnt" to "isn't", "wasnt" to "wasn't", "wouldnt" to "wouldn't",
            "couldnt" to "couldn't", "shouldnt" to "shouldn't", "ive" to "I've", "im" to "I'm",
            "youre" to "you're", "theyre" to "they're", "thats" to "that's", "whats" to "what's",
        )

        var exact = 0
        val t0 = System.nanoTime()
        for ((typed, want) in typos) {
            val res = engine.suggest(typed, bigramPredictor = bigrams)
            if (res.willAutocorrect && res.primary.equals(want, ignoreCase = true)) exact++
        }
        val avgUs = (System.nanoTime() - t0) / 1000.0 / typos.size

        val validWords = listOf(
            "the", "and", "cards", "building", "lightning", "lanes", "phone", "keyboard",
            "lol", "tbh", "tho", "omg", "idk", "btw", "brb", "eta", "epcot", "disney",
            "oh", "yay", "ok", "okay", "yeah", "yep", "nah", "nope", "haha", "lmao",
            "gonna", "wanna", "gotta", "kinda", "sorta", "prolly", "yall", "bro", "bruh",
            "wifi", "gcam", "sidekick", "titan", "bluebubbles", "skyliner", "monorail",
            "nooo", "soooo", "yaaay", "heyy", "yess", "mickey", "minnie", "pluto",
            "epcots", "todays", "disneys", "credit", "wallet", "bottom", "button",
            "camera", "auto", "correct", "iphone", "android", "tomorrow", "tonight",
            "actually", "honestly", "definitely", "probably", "really", "different",
            "flight", "hotel", "vacation", "ticket", "airport", "restaurant", "schedule",
            "its", "their", "there", "were", "well", "hell", "ill", "wed", "shed", "id",
        )
        var falsePos = 0
        for (w in validWords) {
            if (engine.suggest(w, bigramPredictor = bigrams).willAutocorrect) falsePos++
        }

        val rate = exact * 100.0 / typos.size
        val fpRate = falsePos * 100.0 / validWords.size
        println("V120_BENCHMARK: typos=$exact/${typos.size} (%.1f%%) valid_fp=$falsePos/${validWords.size} (%.1f%%) avg_us=%.0f".format(rate, fpRate, avgUs))
        assertTrue("Expected >= 98%% correction rate, got %.1f%%".format(rate), rate >= 98.0)
        assertEquals("Expected 0 false positives on valid words", 0, falsePos)
        assertTrue("Expected < 2000us avg latency, got %.0fus".format(avgUs), avgUs < 2000.0)
    }

    @Test
    fun unseenHeldOutTypoSetNotInCommonMisspellings() {
        // 80 realistic everyday typos that are NOT in SpellEngine.COMMON_MISSPELLINGS
        val unseen = listOf(
            "brekfast" to "breakfast", "dinne" to "dinner", "lunc" to "lunch", "cofffe" to "coffee",
            "watre" to "water", "chiken" to "chicken", "piza" to "pizza", "burgr" to "burger",
            "sandwhich" to "sandwich", "desrt" to "desert", "choclate" to "chocolate", "strawbery" to "strawberry",
            "weathr" to "weather", "temprature" to "temperature", "suny" to "sunny", "rainig" to "raining",
            "clody" to "cloudy", "windy" to "windy", "umrella" to "umbrella", "jakcet" to "jacket",
            "sweter" to "sweater", "shose" to "shoes", "snakers" to "sneakers", "bakpack" to "backpack",
            "lugage" to "luggage", "suitcse" to "suitcase", "pasport" to "passport", "bordign" to "boarding",
            "secuity" to "security", "terminl" to "terminal", "bagage" to "baggage", "shutle" to "shuttle",
            "traific" to "traffic", "highwy" to "highway", "parkng" to "parking", "drivng" to "driving",
            "walkng" to "walking", "runing" to "running", "swiming" to "swimming", "shoping" to "shopping",
            "cookng" to "cooking", "cleanng" to "cleaning", "readng" to "reading", "watchng" to "watching",
            "listning" to "listening", "playng" to "playing", "sleepng" to "sleeping", "waitng" to "waiting",
            "meetng" to "meeting", "ofice" to "office", "employe" to "employee",
            "compny" to "company", "projct" to "project", "deadlne" to "deadline", "paychek" to "paycheck",
            "benefis" to "benefits", "insurnce" to "insurance", "doctr" to "doctor", "hospitl" to "hospital",
            "medcine" to "medicine", "pharmcy" to "pharmacy", "dentst" to "dentist", "exercse" to "exercise",
            "computr" to "computer", "laptp" to "laptop", "chargre" to "charger", "batery" to "battery",
            "scren" to "screen", "speker" to "speaker", "headphons" to "headphones", "internt" to "internet",
            "mesaging" to "messaging", "notfication" to "notification", "updae" to "update", "downlod" to "download",
            "instll" to "install", "setings" to "settings", "acount" to "account", "pasword" to "password",
        ).filter { it.first != it.second && !SpellEngine.COMMON_MISSPELLINGS.containsKey(it.first) }

        var exact = 0
        val misses = mutableListOf<String>()
        val t0 = System.nanoTime()
        for ((typed, want) in unseen) {
            val res = engine.suggest(typed, bigramPredictor = bigrams)
            if (res.willAutocorrect && res.primary.equals(want, ignoreCase = true)) {
                exact++
            } else {
                misses.add("$typed->${if (res.willAutocorrect) res.primary else "NONE"}(want $want)")
            }
        }
        val avgUs = (System.nanoTime() - t0) / 1000.0 / unseen.size
        val rate = exact * 100.0 / unseen.size
        println("V120_UNSEEN: $exact/${unseen.size} (%.1f%%) avg_us=%.0f misses=$misses".format(rate, avgUs))
        assertTrue("Expected >= 85%% on unseen held-out typos, got %.1f%%: $misses".format(rate), rate >= 85.0)
    }
}
