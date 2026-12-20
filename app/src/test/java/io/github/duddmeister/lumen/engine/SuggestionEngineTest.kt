package io.github.duddmeister.lumen.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionEngineTest {
    private val geometry = KeyGeometry.qwerty()

    private fun word(text: String) = TypedWord().apply { for (c in text) add(c) }

    private fun result(text: String, context: List<String> = emptyList(), engine: SuggestionEngine = shared) =
        engine.suggest(word(text), context, geometry)

    private fun corrected(text: String) = result(text).autoCorrection

    /**
     * [text] typed tap by tap, each squarely on its key, except the tap at [slipAt], which
     * lands [lean] of the way (0 to 1) from its key's centre towards [towards].
     */
    private fun tapped(text: String, slipAt: Int = -1, towards: Char = ' ', lean: Float = 0f) = TypedWord().apply {
        for ((i, c) in text.withIndex()) {
            val p = geometry.center(c)!!
            if (i == slipAt) {
                val q = geometry.center(towards)!!
                add(c, p[0] + lean * (q[0] - p[0]), p[1] + lean * (q[1] - p[1]))
            } else {
                add(c, p[0], p[1])
            }
        }
    }

    private fun corrected(word: TypedWord, engine: SuggestionEngine = shared) = engine.suggest(word, emptyList(), geometry).autoCorrection

    /** What [word] becomes after the words in [before]. */
    private fun corrected(word: TypedWord, before: String) = shared.suggest(word, before.split(' '), geometry).autoCorrection

    /** [text] typed squarely on each key, except the letters at [spacesAt], tapped low on their keys, just above the space bar. */
    private fun tappedLow(text: String, vararg spacesAt: Int) = TypedWord().apply {
        for ((i, c) in text.withIndex()) {
            val p = geometry.center(c)!!
            add(c, p[0], if (i in spacesAt) p[1] + 0.45f * geometry.keyHeight else p[1])
        }
    }

    @Test
    fun correctsCommonTypos() {
        val cases = mapOf(
            "teh" to "the",
            "thw" to "the",
            "recieve" to "receive",
            "becuase" to "because",
            "definately" to "definitely",
            "wierd" to "weird",
            "somethign" to "something",
            "accomodate" to "accommodate",
            "occured" to "occurred",
            "tommorow" to "tomorrow",
            "untill" to "until",
            "beleive" to "believe",
            "freind" to "friend",
            "goverment" to "government",
            "probaly" to "probably",
        )
        val failures = cases.filter { (typo, fix) -> corrected(typo) != fix }
            .map { (typo, fix) -> "$typo -> ${corrected(typo)} (wanted $fix; ${result(typo).candidates.take(3)})" }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Mistakes of spelling, not of the thumb: in a long word, one vowel for another is a near miss. */
    @Test
    fun correctsSpellingMistakes() {
        val cases = mapOf(
            "inconsistant" to "inconsistent", "inconsitant" to "inconsistent", "inconsistan" to "inconsistent",
            "seperate" to "separate", "definatly" to "definitely", "visable" to "visible",
            "independant" to "independent", "existance" to "existence",
        )
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        // Short words are mostly slips: "summee" is "summer", not "same".
        assertEquals("summer", corrected(tapped("summee")))
        assertEquals("helping", corrected(tapped("heping")))
    }

    /** "bluetooth", as people write it, is a word, and slips of it are put right. */
    @Test
    fun knowsBluetooth() {
        assertNull(corrected(tapped("bluetooth")))
        assertEquals("bluetooth", corrected(tapped("blutooth")))
        assertEquals("bluetooth", corrected(tapped("bluetoth")))
    }

    @Test
    fun addsApostrophesAndFixesCapitalisation() {
        assertEquals("don't", corrected("dont"))
        assertEquals("you're", corrected("youre"))
        assertEquals("that's", corrected("thats"))
        assertEquals("I'm", corrected("im"))
        assertEquals("I", corrected("i"))
        assertEquals("a lot", corrected("alot"))
        assertEquals("Monday", corrected("monday"))
        assertEquals("English", corrected("english"))
    }

    @Test
    fun keepsTheUsersCase() {
        assertEquals("The", corrected("Teh"))
        assertEquals("THE", corrected("TEH"))
    }

    @Test
    fun leavesRealWordsAlone() {
        for (w in listOf("cat", "form", "its", "were", "ok", "lol", "hmm", "cafe", "us", "pm")) {
            assertNull("$w was changed to ${corrected(w)}", corrected(w))
        }
    }

    /** A slip that lands on a rare word is put right, as one that lands on no word is. */
    @Test
    fun correctsSlipsOntoRareWords() {
        // The tap on R leaned towards T, the one on I towards O.
        assertEquals("but", corrected(tapped("bur", 2, 't', 0.4f)))
        assertEquals("not", corrected(tapped("nit", 1, 'o', 0.4f)))
        // Squarely on R: "bur" is rare enough, and "but" common enough, to correct anyway.
        assertEquals("but", corrected(tapped("bur")))
        // Two letters swapped.
        assertEquals("any", corrected(tapped("nay")))
        // A rare name is no excuse: "tue" meant "the". Names still get their capitals.
        assertEquals("the", corrected(tapped("tue", 1, 'h', 0.4f)))
        assertEquals("Monday", corrected(tapped("monday")))
    }

    /** Rare words typed on purpose, each tap on its key, stay; so do common ones, however the taps lean. */
    @Test
    fun keepsRealWordsTypedOnPurpose() {
        for (w in listOf("vet", "carer", "lime", "hut", "nook", "partied", "covet", "ream", "sob", "wee", "swat")) {
            assertNull("$w was changed to ${corrected(tapped(w))}", corrected(tapped(w)))
        }
        assertNull(corrected(tapped("bit", 1, 'u', 0.45f)))
        assertNull(corrected(tapped("form", 2, 'o', 0.45f)))
        // Without the taps to go on (a word picked up again at the cursor), a real word stays.
        assertNull(corrected("bur"))
    }

    /** Chat shorthand is left alone, not turned into the nearest dictionary word ("nah" was "Nash"). */
    @Test
    fun keepsChatShorthand() {
        for (w in listOf("nah", "ppl", "wtf", "rly", "convo", "yea", "iirc", "lolol", "hmu", "ngl", "imma", "bruh", "lowkey", "kk", "idk", "tbh")) {
            assertNull("$w was changed to ${corrected(tapped(w))}", corrected(tapped(w)))
        }
        // Recognised, but never offered.
        assertTrue(result("wt").candidates.none { it.text == "wtf" })
    }

    @Test
    fun addsApostrophesToContractions() {
        val cases = mapOf(
            "hes" to "he's", "shes" to "she's", "theyre" to "they're", "youll" to "you'll",
            "havent" to "haven't", "wouldve" to "would've", "whos" to "who's", "ive" to "I've",
        )
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        // A real word is only offered its contraction.
        assertNull(corrected(tapped("were")))
        assertEquals("we're", result("were").candidates.first().text)
    }

    /** Two-letter slips, even with the tap squarely on the key beside: "ti" for "to". */
    @Test
    fun correctsTwoLetterSlips() {
        val cases = mapOf("ti" to "to", "wr" to "we", "ib" to "in", "pf" to "of", "ot" to "to")
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        // A letter missed out of a very common word is likelier than a slip: "ys" is "yes", not "us".
        assertEquals("yes", corrected(tapped("ys")))
    }

    /** Lower-case typing is corrected to well-known names, not to abbreviations or little-known names. */
    @Test
    fun correctsToNamesPeopleUse() {
        val cases = mapOf("facebok" to "Facebook", "chirstmas" to "Christmas", "englsih" to "English", "londno" to "London")
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        assertTrue(corrected(tapped("icrd")) != "ICRC")
        // A guess far behind the best one isn't forced on the user: "gir" was "air".
        assertEquals("girl", corrected(tapped("gir")))
    }

    /** A word missing its last letter, as when a tap doesn't register: "wil" is "will". */
    @Test
    fun finishesWordsMissingALetter() {
        val cases = mapOf(
            "ful" to "full", "wil" to "will", "hav" to "have", "lik" to "like", "kno" to "know",
            "wha" to "what", "som" to "some", "muc" to "much", "stil" to "still",
        )
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        // Not to names or abbreviations, and not past what's typed on purpose.
        assertNull(corrected(tapped("nav")))
        for (w in listOf("abt", "tho", "thx", "cuz", "fam", "brb")) assertNull(w, corrected(tapped(w)))
    }

    @Test
    fun separatesWordsRunTogether() {
        val cases = mapOf(
            "abit" to "a bit", "aswell" to "as well", "infact" to "in fact", "atleast" to "at least",
            "eachother" to "each other", "thankyou" to "thank you",
        )
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
    }

    /** A rare word the user has typed before, or put back after a correction, is theirs. */
    @Test
    fun keepsRareWordsTheUserUses() {
        val now = System.currentTimeMillis()
        val typedIt = TestAssets.engine()
        typedIt.learn("bur", null, now)
        assertNull(corrected(tapped("bur", 2, 't', 0.4f), typedIt))
        val undidIt = TestAssets.engine()
        undidIt.rejectAutoCorrection("nit", now)
        assertNull(corrected(tapped("nit", 1, 'o', 0.4f), undidIt))
    }

    /** The same word with an apostrophe: what came before decides, and whether the user leaves apostrophes to the keyboard. */
    @Test
    fun putsApostrophesBackWhereTheyBelong() {
        val start = NextWordModel.SENTENCE_START
        // "Ill" opens a sentence only as "I'll", and "id" follows "your" only as an ID.
        assertEquals("I'll", corrected(tapped("ill"), start))
        assertEquals("I'd", corrected(tapped("id"), start))
        assertNull(corrected(tapped("id"), "your"))
        assertNull(corrected(tapped("lets"), "he"))
        assertNull(corrected(tapped("ill"), "feeling"))
        // "its" could be either: left alone, until the keyboard has seen that this user never types apostrophes.
        assertNull(corrected(tapped("its"), "think"))
        val lazy = TestAssets.engine()
        repeat(5) { lazy.noteApostrophe(added = true) }
        assertEquals("it's", lazy.suggest(tapped("its"), listOf("think"), geometry).autoCorrection)
        assertEquals("Let's", lazy.suggest(tapped("Lets"), listOf(start), geometry).autoCorrection)
        assertEquals("It's", lazy.suggest(tapped("Its"), listOf(start), geometry).autoCorrection)
        // Someone who types their own means "its".
        val careful = TestAssets.engine()
        repeat(5) { careful.noteApostrophe(added = false) }
        assertNull(careful.suggest(tapped("its"), listOf(start), geometry).autoCorrection)
        // "Sarah's" and "heating's" are words, though the dictionary lists neither.
        assertTrue(result("heating's").typedIsWord)
        assertNull(result("heating's", listOf("the")).autoCorrection)
    }

    /** A real word that doesn't belong after the one before is a slip, even if a common one: "to he" is "to the". */
    @Test
    fun correctsCommonWordsThatDoNotBelong() {
        assertEquals("the", corrected(tapped("he"), "to"))
        assertEquals("is", corrected(tapped("us"), "it"))
        // Where they belong, they stay.
        assertNull(corrected(tapped("he"), "and"))
        assertNull(corrected(tapped("us"), "with"))
        assertNull(corrected(tapped("pint"), "a"))
        assertNull(corrected(tapped("off"), "day"))
    }

    /** Capitals typed mid-sentence mark a name or an abbreviation: left as typed, or put right only as another name. */
    @Test
    fun leavesNamesAndAbbreviationsAlone() {
        for (w in listOf("Jas", "Chidi", "Arjun", "MOT", "Ed")) {
            assertNull("$w was changed to ${corrected(tapped(w), "and")}", corrected(tapped(w), "and"))
        }
        assertEquals("London", corrected(tapped("Londno"), "in"))
        // A whole message in capitals is still put right.
        assertEquals("THE", shared.suggest(tapped("TEH"), listOf("STOP"), geometry).autoCorrection)
    }

    /** A lone letter that isn't a word is the key beside "a" or "I". */
    @Test
    fun readsALoneLetterBesideAOrI() {
        assertEquals("a", corrected(tapped("s"), "got"))
        assertEquals("a", corrected(tapped("s", 0, 'a', 0.4f), "is"))
        // "u" and "k" are words people type.
        assertNull(corrected(tapped("u"), "see"))
        assertNull(corrected(tapped("k"), NextWordModel.SENTENCE_START))
    }

    /** The space bar caught in the middle of a word: the two halves are one word after all. */
    @Test
    fun rejoinsAWordCutInTwoByTheSpaceBar() {
        val bar = geometry.center('v')!!.let { floatArrayOf(it[0], 3.05f * geometry.keyHeight) }
        fun rejoin(first: String, second: String, x: Float = bar[0], y: Float = bar[1], before: String = "I") =
            shared.rejoin(tapped(first), first, tapped(second), second, x, y, listOf(before), geometry)
        // The space bar was hit just under "v": "belie e" is "believe", "ha e" is "have".
        assertEquals("believe", rejoin("belie", "e"))
        assertEquals("have", rejoin("ha", "e"))
        // Only a space in place of a letter. Letters typed as words stay two ("r u" isn't
        // "RU"), and so does a word with a letter after it that isn't its ending.
        assertNull(rejoin("r", "u", before = "where"))
        assertNull(rejoin("dog", "s", before = "the"))
        assertNull(rejoin("for", "m", before = "is"))
        assertNull(rejoin("th", "e", before = "in"))
        // A tap well into the bar was a space: "so e" stays.
        assertNull(rejoin("so", "e", y = 3.6f * geometry.keyHeight))
        // Two real words stay two, and so do words that only make one by dropping letters.
        assertNull(rejoin("a", "bit"))
        assertNull(rejoin("did", "u", before = "what"))
        assertNull(rejoin("be", "nice", x = geometry.center('n')!![0]))
        // Taken apart again by the user and kept so, the two stay two.
        val engine = TestAssets.engine()
        fun again() = engine.rejoin(tapped("belie"), "belie", tapped("e"), "e", bar[0], bar[1], listOf("I"), geometry)
        assertEquals("believe", again())
        engine.rejectAutoCorrection("e", System.currentTimeMillis(), first = "belie")
        assertNull(again())
        // So do two words typed one after the other a few times already ("a count", under "c").
        fun account(e: SuggestionEngine) = e.rejoin(tapped("a"), "a", tapped("count"), "count", geometry.center('c')!![0], bar[1], listOf("my"), geometry)
        assertEquals("account", account(shared))
        val habit = TestAssets.engine()
        repeat(3) { habit.learn("count", "a", System.currentTimeMillis()) }
        assertNull(account(habit))
    }

    /** Words run together where both were mistyped, or a letter was tapped after the space. */
    @Test
    fun readsMistypedWordsRunTogether() {
        // "zend" for "send", then "n" low on its key for the space, then "tk" for "to".
        assertEquals("send to", corrected(tappedLow("zendntk", 4), "please"))
        assertEquals("really good", corrected(tappedLow("reallyvvood", 6), "was"))
        assertEquals("the same bug", shared.suggest(tappedLow("rhebsamevbug", 3, 8), listOf(NextWordModel.SENTENCE_START), geometry).autoCorrection)
        // A name the dictionary lacks isn't cut up for spelling two words: "shoreditch" isn't "shore ditch".
        assertNull(corrected(tapped("shoreditch"), "in"))
    }

    /** What isn't a word but looks like a slip is never taken for one of the user's words. */
    @Test
    fun doesNotLearnSlipsAsWords() {
        // A letter from "the", a stray letter, two words run together: slips.
        for (w in listOf("thr", "e", "thelink")) assertTrue(w, shared.suggest(tapped(w), listOf("in"), geometry).slipLike)
        // A name like nothing else isn't.
        assertTrue(!shared.suggest(tapped("Duddmeister"), listOf("in"), geometry).slipLike)
        // A lone letter never counts as a word, however often it turns up.
        val engine = TestAssets.engine()
        val now = System.currentTimeMillis()
        repeat(5) { engine.learn("e", null, now) }
        assertTrue(!result("e", engine = engine).typedIsWord)
        // What earlier versions learned that way is forgotten: "e" and "thr" go, a name and a word insisted on stay.
        val history = UserHistory()
        repeat(4) { history.record("e", null, now); history.record("thr", null, now); history.record("Duddmeister", null, now) }
        history.record("teh", null, now, weight = 3, confirmed = true)
        assertEquals(2, SuggestionEngine.tidy(TestAssets.lexicon, history))
        assertEquals(0, history.count("thr"))
        assertEquals(4, history.count("Duddmeister"))
        assertEquals(3, history.count("teh"))
    }

    /** Words the user types a lot gain a little; words everyone types all the time gain nothing. */
    @Test
    fun favoursTheUsersOwnWordsNotEveryonesWords() {
        val history = UserHistory()
        val now = System.currentTimeMillis()
        // Some 5,000 words typed: "the" as often as anyone types it, and a friend's name a dozen times.
        repeat(4500) { history.record("word$it", null, now) }
        repeat(300) { history.record("the", null, now) }
        repeat(12) { history.record("Priya", null, now) }
        assertEquals(0, history.boost("the", 222))
        assertTrue(history.boost("Priya", 60) in 8..UserHistory.MAX_BOOST)
        // What was learned survives saving, with what the user insisted on marked.
        history.record("innit", null, now, weight = 3, confirmed = true)
        repeat(6) { history.noteApostrophe(added = true) }
        val saved = java.io.StringWriter().also { history.write(it) }.toString()
        val read = UserHistory.read(java.io.BufferedReader(java.io.StringReader(saved)))
        assertTrue(read.entry("innit")!!.confirmed)
        assertTrue(read.leavesApostrophes)
        assertEquals(history.boost("Priya", 60), read.boost("Priya", 60))
    }

    @Test
    fun offersCompletionsWhileTyping() {
        val words = result("beau").candidates.map { it.text }
        assertTrue(words.toString(), "beautiful" in words)
        val th = result("th").candidates.map { it.text }
        assertTrue(th.toString(), "the" in th)
    }

    /** Two letters with one missing from a very common word: "th" is "the", "yu" is "you". */
    @Test
    fun finishesTwoLetterWordsMissingALetter() {
        val cases = mapOf("th" to "the", "wa" to "was", "yu" to "you", "ll" to "all")
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        // Real two-letter words stay.
        for (w in listOf("he", "an", "or", "us")) assertNull(w, corrected(tapped(w)))
    }

    /** Missed spaces: two or three words read apart, and one of them put right too. */
    @Test
    fun readsWordsRunTogether() {
        val cases = mapOf(
            "thelink" to "the link", "canyou" to "can you", "seeyou" to "see you", "thinkso" to "think so",
            "letmeknow" to "let me know",
        )
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed)))
        assertEquals("I love you", corrected(tapped("iloveyou"), NextWordModel.SENTENCE_START))
        // Words typed right stay as typed: "istoo" isn't "is to", "hasbeen" isn't "had been".
        assertEquals("is too", corrected(tapped("istoo")))
        assertEquals("has been", corrected(tapped("hasbeen")))
        // Each extra word must be worth it: "somebtead" is "some bread", not "so me bread".
        assertEquals("some bread", corrected(tapped("somebtead"), "grab"))
        // A contraction only opens a split: "dunihed" isn't "dunk he'd".
        assertTrue(corrected(tapped("dunihed")) != "dunk he'd")
        // Typed with a capital mid-sentence, it's a name: "Isla" isn't "Is a".
        assertTrue(corrected(tapped("Isla"), "with")?.contains(' ') != true)
        // A slip is a likelier reading than a word and a letter: "drinka" isn't "drink a".
        assertTrue(corrected(tapped("drinka")) != "drink a")
        // Typed in lower case, a side is never an abbreviation.
        assertTrue(corrected(tapped("cheee")) != "CH see")
    }

    /** A tap low on C, V, B or N that meant the space bar below. */
    @Test
    fun readsATapAboveTheSpaceBarAsASpace() {
        assertEquals("since the", corrected(tappedLow("sincebthe", 5)))
        assertEquals("what you", corrected(tappedLow("whatvyou", 4)))
        // Where the break is that plain, a side as short as two letters is put right too.
        assertEquals("the evenings", corrected(tappedLow("thbevenings", 2)))
        // Contractions without their apostrophes, and a tap on the way to the space bar at the end.
        assertEquals("I'm not", corrected(tappedLow("imnnotn", 2, 6)))
        assertEquals("I'm going", corrected(tappedLow("imngoing", 2)))
        assertEquals("don't know", corrected(tappedLow("dontnknow", 4)))
        // Squarely on the key, N is an N: "innit" isn't "in it".
        assertTrue(corrected(tapped("innit"), "with")?.contains(' ') != true)
        // Squarely on the key, B is a B.
        assertNull(corrected(tapped("bread")))
    }

    /** The word before tells a slip from what was meant. */
    @Test
    fun usesTheWordBefore() {
        // Not a word: "tou" after "thank" is "you".
        assertEquals("you", corrected(tapped("tou"), "thank"))
        // A real word that doesn't fit, one slip from one that does.
        assertEquals("keep", corrected(tapped("jeep"), "I"))
        // A word that fits stays.
        assertNull(corrected(tapped("jeep"), "the"))
        assertNull(corrected(tapped("met"), "we"))
    }

    /** A tap read as a key well away from it is a long shot, however common the word it makes. */
    @Test
    fun weighsFarTapsAsLongShots() {
        assertEquals("lock", corrected(tapped("lovk")))
        assertEquals("link", corrected(tapped("lonk")))
    }

    @Test
    fun suggestsShortcutsForRealWords() {
        val words = result("ill").candidates.map { it.text }
        assertTrue(words.toString(), "I'll" in words.take(2))
    }

    @Test
    fun predictsNextWords() {
        val afterI = shared.predict(listOf("I")).map { it.text }
        assertTrue(afterI.toString(), "am" in afterI)
        val start = shared.predict(listOf(NextWordModel.SENTENCE_START)).map { it.text }
        assertTrue(start.toString(), "I" in start)
    }

    @Test
    fun learnsNewWordsAndStopsCorrectingThem() {
        val engine = TestAssets.engine()
        val now = System.currentTimeMillis()
        // Twice isn't enough: a slip that autocorrect missed twice isn't a word.
        engine.learn("Duddmeister", null, now)
        engine.learn("Duddmeister", null, now)
        assertTrue(!result("duddmeister", engine = engine).typedIsWord)
        engine.learn("Duddmeister", null, now)
        assertNull(result("duddmeister", engine = engine).autoCorrection)
        val completions = result("dudd", engine = engine).candidates.map { it.text }
        assertTrue(completions.toString(), "Duddmeister" in completions)
    }

    @Test
    fun undoingAnAutocorrectionIsRemembered() {
        val engine = TestAssets.engine()
        val typo = "teh"
        assertEquals("the", result(typo, engine = engine).autoCorrection)
        engine.rejectAutoCorrection(typo, System.currentTimeMillis())
        assertNull(result(typo, engine = engine).autoCorrection)
        assertTrue("insisting on a word learns it at once", result(typo, engine = engine).typedIsWord)
    }

    /** Undone, a correction waits: kept, the word is the user's; changed, the correction comes back and nothing is learned. */
    @Test
    fun anUndoneCorrectionWaitsForWhatTheUserDoes() {
        val engine = TestAssets.engine()
        engine.holdAutoCorrection("teh")
        assertNull(result("teh", engine = engine).autoCorrection)
        engine.releaseAutoCorrection("teh")
        assertEquals("the", result("teh", engine = engine).autoCorrection)
        assertEquals(0, engine.history.count("teh"))
    }

    /** When nothing is sure, the strip's best guess still beats keeping a slip. */
    @Test
    fun aSpaceTakesTheBestGuessForAWordThatIsNone() {
        // Two slips in four letters ("j" for "h", a "y" too many) are past what's sure.
        val r = shared.suggest(tapped("wjyy"), emptyList(), geometry)
        assertEquals("why", r.candidates.first().text)
        assertEquals("why", r.autoCorrection)
        // Not for a single letter, nor a name typed mid-sentence.
        assertNull(result("o").autoCorrection)
        assertNull(shared.suggest(tapped("Saoirse"), listOf("with"), geometry).autoCorrection)
    }

    /**
     * A word Lumen doesn't know may be one it should: a shop, a name, slang. Only a likely fix
     * replaces it, though a long word a small slip from one it knows is still put right.
     */
    @Test
    fun leavesUnknownWordsWithoutALikelyFix() {
        // Shops only the British dictionary knows: not "fresco", "waitress", "avocado" or "band's".
        for (w in listOf("tesco", "waitrose", "ocado", "nandos")) {
            assertNull("$w was changed to ${corrected(tapped(w))}", corrected(tapped(w)))
        }
        assertEquals("disappear", corrected(tapped("dissapear")))
        assertEquals("restaurant", corrected(tapped("restaraunt")))
        // A slip in "autocorrected" puts it right, rather than reading it as two words.
        assertEquals("Autocorrected", shared.suggest(tapped("Sutocorrected"), emptyList(), geometry).autoCorrection)
        assertNull(corrected(tapped("autocorrected")))
    }

    /** Enter sends or searches before a correction can be undone, so it makes only sure ones. */
    @Test
    fun onlySureCorrectionsAreMadeByEnter() {
        val sure = mapOf("teh" to "the", "seperate" to "separate", "inconsistant" to "inconsistent", "dont" to "don't", "monday" to "Monday")
        for ((typed, fixed) in sure) {
            val r = shared.suggest(tapped(typed), emptyList(), geometry)
            assertEquals(typed, fixed, r.autoCorrection)
            assertTrue("$typed -> $fixed should be sure", r.sure)
        }
        // A space makes these, but enter doesn't: a fix only just likely enough, words read
        // apart, a word finished, the best of guesses.
        val unsure = mapOf("dissapear" to "disappear", "thelink" to "the link", "remem" to "remember", "wjyy" to "why")
        for ((typed, fixed) in unsure) {
            val r = shared.suggest(tapped(typed), emptyList(), geometry)
            assertEquals(typed, fixed, r.autoCorrection)
            assertFalse("$typed -> $fixed shouldn't be sure", r.sure)
        }
    }

    /** In British English, the shops, slang and names people use every day are words. */
    @Test
    fun knowsBritishShopsSlangAndNames() {
        val british = TestAssets.engine(spelling = Spelling.BRITISH)
        val cases = mapOf("tesco" to "Tesco", "aldi" to "Aldi", "sainsburys" to "Sainsbury's", "nandos" to "Nando's", "greggs" to "Greggs")
        for ((typed, fixed) in cases) assertEquals(typed, fixed, corrected(tapped(typed), british))
        for (w in listOf("innit", "skint", "cuppa", "Isla", "Aoife")) assertNull(w, corrected(tapped(w), british))
        // And slips of them are put right.
        assertEquals("Tesco", corrected(tapped("tescp"), british))
    }

    @Test
    fun usesContext() {
        val result = result("yo", listOf("thank"))
        assertTrue(result.candidates.toString(), result.candidates.first().text == "you")
    }

    @Test
    fun offersEmoji() {
        assertTrue(result("pizza").emoji.contains("🍕"))
    }

    @Test
    fun isFastEnoughForEveryKeystroke() {
        val words = listOf("t", "th", "tha", "than", "thank", "thanks", "definately", "acommodation", "x")
        repeat(3) { for (w in words) result(w) } // warm up
        val start = System.nanoTime()
        val rounds = 20
        repeat(rounds) { for (w in words) result(w) }
        val perCall = (System.nanoTime() - start) / 1e6 / (rounds * words.size)
        println("suggest(): %.2f ms per call".format(perCall))
        assertTrue("suggest() took $perCall ms", perCall < 25)
    }

    companion object {
        val shared: SuggestionEngine by lazy { TestAssets.engine() }
    }
}
