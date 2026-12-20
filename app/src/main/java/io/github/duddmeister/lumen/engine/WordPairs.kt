package io.github.duddmeister.lumen.engine

import java.io.BufferedReader

/**
 * How much likelier one word is right after another than in general, learned from thirty
 * million words of everyday English (see tools/build_bigrams.py): after "thank", "tou" is
 * "you" rather than "to", and after "I", "jeep" is "keep".
 *
 * Words are interned once; each first word keeps its next words sorted by id for lookup.
 */
class WordPairs private constructor(
    private val ids: HashMap<String, Int>,
    private val lines: Array<Line?>,
) {
    private class Line(val others: Byte, val seen: Byte, val next: IntArray, val scores: ByteArray)

    /**
     * log2 of how much likelier [next] is after [first] than in general, in bits; null when
     * [first] isn't known well enough to say. Both are matched in lower case. [frequency]
     * is the dictionary's for [next]: a common word that was never seen after [first],
     * though [first] was seen often enough for it to have been, doesn't belong there
     * ("my at", "to he").
     */
    fun score(first: String, next: String, frequency: Int): Float? {
        val line = ids[first.lowercase()]?.let { lines[it] } ?: return null
        val i = ids[next.lowercase()]?.let { line.next.binarySearch(it) } ?: -1
        if (i >= 0) return line.scores[i] / 2f
        // Times it would have followed [first] by chance, as a power of two.
        val expected = line.seen / 2f + (frequency - Lexicon.MAX_FREQUENCY) / Lexicon.POINTS_PER_BIT
        return minOf(line.others / 2f, UNLISTED_LOG2 - expected).coerceAtLeast(LOWEST_BITS)
    }

    companion object {
        /** The first word standing for the start of a sentence. */
        const val START = "<s>"

        val EMPTY = WordPairs(HashMap(), emptyArray())

        /** An unlisted pair was seen fewer than 3 times (log2 of 3). */
        private const val UNLISTED_LOG2 = 1.585f
        private const val LOWEST_BITS = -12f

        /** Reads "word<TAB>others<TAB>seen<TAB>next score next score ..." lines; "#" starts a comment. */
        fun read(reader: BufferedReader): WordPairs {
            val ids = HashMap<String, Int>()
            fun id(word: String) = ids.getOrPut(word) { ids.size }
            val firsts = IntList()
            val read = ArrayList<Line>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty() || line[0] == '#') continue
                val t1 = line.indexOf('\t')
                val t2 = line.indexOf('\t', t1 + 1)
                val t3 = line.indexOf('\t', t2 + 1)
                if (t1 <= 0 || t2 < 0 || t3 < 0) continue
                val others = line.substring(t1 + 1, t2).toIntOrNull() ?: continue
                val seen = line.substring(t2 + 1, t3).toIntOrNull() ?: continue
                val parts = if (t3 + 1 == line.length) emptyList() else line.substring(t3 + 1).split(' ')
                val count = parts.size / 2
                val pairs = LongArray(count)
                for (k in 0 until count) {
                    val score = parts[2 * k + 1].toIntOrNull() ?: 0
                    pairs[k] = (id(parts[2 * k]).toLong() shl 8) or (score.toLong() and 0xFF)
                }
                pairs.sort()
                firsts.add(id(line.substring(0, t1)))
                read.add(Line(others.toByte(), seen.toByte(), IntArray(count) { (pairs[it] shr 8).toInt() }, ByteArray(count) { pairs[it].toByte() }))
            }
            val lines = arrayOfNulls<Line>(ids.size)
            for (k in 0 until firsts.size) lines[firsts[k]] = read[k]
            return WordPairs(ids, lines)
        }
    }
}
