package io.github.duddmeister.lumen.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class WordPairsTest {
    // "good" was seen 2^10 times, the start of a sentence 2^16 times.
    private val pairs = WordPairs.read(
        BufferedReader(StringReader("# word, others, seen, then next words and scores\ngood\t-2\t20\tmorning 12 idea 9 luck 10\n<s>\t0\t32\ti 6 thanks 4\n")),
    )

    @Test
    fun scoresInBitsWithTheRestShared() {
        assertEquals(6f, pairs.score("good", "morning", 120)!!, 1e-6f)
        assertEquals(4.5f, pairs.score("Good", "Idea", 120)!!, 1e-6f)
        // A word not listed after "good" gets what the listed ones leave.
        assertEquals(-1f, pairs.score("good", "fridge", 90)!!, 1e-6f)
        assertEquals(3f, pairs.score(WordPairs.START, "I", 200)!!, 1e-6f)
        // Nothing to say after a word that has no line.
        assertNull(pairs.score("fridge", "good", 150))
        assertNull(WordPairs.EMPTY.score("good", "morning", 120))
    }

    /** A common word never seen after another, which was seen often enough for it to have been, doesn't belong there. */
    @Test
    fun aCommonWordNeverSeenThereCountsAgainstIt() {
        // "the" (about one word in 14) would have followed "good" some 70 times by chance: it never did.
        val the = pairs.score("good", "the", 222)!!
        assertTrue("$the", the < -4f)
        // A rare word wouldn't have turned up anyway: no more against it than the rest.
        assertEquals(-1f, pairs.score("good", "ox", 92)!!, 1e-6f)
        // The more often the first word was seen, the more a missing word says.
        assertTrue(pairs.score(WordPairs.START, "the", 222)!! < the)
    }

    @Test
    fun theShippedPairsKnowEverydayEnglish() {
        val shipped = TestAssets.pairs(Spelling.BRITISH)
        val lexicon = TestAssets.engine(spelling = Spelling.BRITISH).lexicon
        fun score(first: String, next: String) = shipped.score(first, next, lexicon.frequency(lexicon.lookup(next)))!!
        assertTrue(score("thank", "you") > 3f)
        assertTrue(score("thank", "you") > score("thank", "to"))
        assertTrue(score(WordPairs.START, "the") > score(WordPairs.START, "of"))
        // What doesn't belong: "to he", "my at"; and what does: "a pint", "the app".
        assertTrue(score("to", "he") < -5f)
        assertTrue(score("my", "at") < -4f)
        assertTrue(score("a", "pint") > score("a", "point"))
        assertTrue(score("the", "app") > score("the", "all"))
        // Apostrophes left out by the people who wrote the text were put back before counting.
        assertTrue(score(WordPairs.START, "I'll") > score(WordPairs.START, "ill") + 2f)
    }
}
