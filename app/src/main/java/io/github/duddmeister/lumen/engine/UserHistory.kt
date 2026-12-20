package io.github.duddmeister.lumen.engine

import java.io.BufferedReader
import java.io.Writer
import kotlin.math.ln
import kotlin.math.pow

/**
 * Everything Lumen learns from typing, kept on the device only: how often
 * words are used (including words the dictionary does not know) and which
 * words tend to follow each other.
 */
class UserHistory {
    /** [confirmed]: the user insisted on the word (kept it over a correction, or picked it), so it is theirs for good. */
    class WordEntry(var display: String, var count: Int, var lastUsed: Long, var confirmed: Boolean = false)
    class PairEntry(var next: String, var count: Int, var lastUsed: Long)

    private val words = HashMap<String, WordEntry>()
    private val pairs = HashMap<String, PairEntry>()

    /** Set whenever something changed since the last [write]. */
    var dirty = false
        private set

    val wordCount: Int get() = words.size

    /** Every word recorded, counted each time: what [boost] measures a word's share against. */
    private var total = 0L

    /** Contractions the user typed with their apostrophe, and ones the keyboard had to add it to. */
    private var apostrophesTyped = 0
    private var apostrophesAdded = 0

    /** Whether the user leaves apostrophes to the keyboard: it has added nearly all of them. */
    val leavesApostrophes: Boolean get() = apostrophesAdded >= LAZY_MIN && apostrophesAdded >= LAZY_RATIO * apostrophesTyped

    /** Whether the user types their own apostrophes: as many as the keyboard has had to add, or more. */
    val typesApostrophes: Boolean get() = apostrophesTyped >= LAZY_MIN && apostrophesTyped >= apostrophesAdded

    fun noteApostrophe(added: Boolean) {
        if (added) apostrophesAdded++ else apostrophesTyped++
        // Recent habits count: halve both now and then.
        if (apostrophesAdded + apostrophesTyped > APOSTROPHE_MEMORY) { apostrophesAdded /= 2; apostrophesTyped /= 2 }
        dirty = true
    }

    fun entry(word: CharSequence): WordEntry? = words[CharFolding.fold(word)]

    fun count(word: CharSequence): Int = entry(word)?.count ?: 0

    /** How often [word] has been typed straight after [previous]. */
    fun pairCount(previous: CharSequence, word: CharSequence): Int =
        pairs[CharFolding.fold(previous) + SEPARATOR + CharFolding.fold(word)]?.count ?: 0

    /**
     * Frequency bonus (0 to [MAX_BOOST]) for a word the user types more than people in general
     * do, going by its dictionary [frequency] (0 for a word the dictionary lacks): a friend's
     * name, a favourite word. Words everyone types all the time ("the", "in") get none, however
     * often they are typed: counting them up only made slips onto them likelier.
     */
    fun boost(word: CharSequence, frequency: Int): Int {
        val c = count(word)
        if (c == 0) return 0
        val expected = total * 2.0.pow((frequency - Lexicon.MAX_FREQUENCY) / Lexicon.POINTS_PER_BIT.toDouble())
        // The user's own words are mixed in with everyone's, [BOOST_SHARE] to the rest.
        val bits = ln(1 - BOOST_SHARE + BOOST_SHARE * (c + BOOST_PRIOR) / (expected + BOOST_PRIOR)) / LN2
        return (Lexicon.POINTS_PER_BIT * bits).toInt().coerceIn(0, MAX_BOOST)
    }

    /** Records a committed word, optionally with the word typed before it; [confirmed] when the user insisted on it. */
    fun record(word: String, previous: String?, now: Long, weight: Int = 1, confirmed: Boolean = false) {
        if (word.isEmpty() || word.length > MAX_WORD_LENGTH) return
        val key = CharFolding.fold(word)
        val e = words[key]
        total += weight
        if (e == null) {
            words[key] = WordEntry(word, weight, now, confirmed)
        } else {
            e.count += weight
            e.lastUsed = now
            if (confirmed) e.confirmed = true
            // Keep the user's capitalisation unless it was just sentence-start casing.
            if (word != e.display && !(word[0].isUpperCase() && word.substring(1) == e.display.substring(1))) {
                e.display = word
            }
        }
        if (previous != null && previous.isNotEmpty()) {
            val pk = CharFolding.fold(previous) + SEPARATOR + key
            val p = pairs[pk]
            if (p == null) pairs[pk] = PairEntry(word, weight, now) else { p.count += weight; p.lastUsed = now; p.next = word }
        }
        dirty = true
        if (words.size > MAX_WORDS || pairs.size > MAX_PAIRS) prune()
    }

    /** Words most often typed after [previous], best first. */
    fun nextWords(previous: String, limit: Int): List<Pair<String, Int>> {
        val prefix = CharFolding.fold(previous) + SEPARATOR
        val result = ArrayList<Pair<String, Int>>()
        for ((k, v) in pairs) if (k.startsWith(prefix)) result.add(v.next to v.count)
        result.sortByDescending { it.second }
        return if (result.size > limit) result.subList(0, limit) else result
    }

    fun forEachWord(minCount: Int, block: (WordEntry) -> Unit) {
        for (e in words.values) if (e.count >= minCount) block(e)
    }

    /** Forgets every word [doubtful] says isn't one, with the pairs it is part of. */
    fun forgetWhere(doubtful: (WordEntry) -> Boolean): Int {
        val gone = words.values.filter(doubtful).map { it.display }
        for (word in gone) forget(word)
        return gone.size
    }

    fun forget(word: String) {
        val key = CharFolding.fold(word)
        words.remove(key)?.let { total -= it.count; dirty = true }
        val iterator = pairs.entries.iterator()
        while (iterator.hasNext()) {
            val (k, _) = iterator.next()
            if (k.endsWith(SEPARATOR + key) || k.startsWith(key + SEPARATOR)) { iterator.remove(); dirty = true }
        }
    }

    fun clear() {
        words.clear()
        pairs.clear()
        total = 0
        apostrophesTyped = 0
        apostrophesAdded = 0
        dirty = true
    }

    /**
     * Adds what [other] learned. A word or pair known to both keeps the higher count, so
     * adding the same words twice changes nothing.
     */
    fun merge(other: UserHistory) {
        for ((k, e) in other.words) {
            val mine = words[k]
            if (mine == null) {
                words[k] = WordEntry(e.display, e.count, e.lastUsed, e.confirmed)
            } else {
                mine.count = maxOf(mine.count, e.count)
                mine.confirmed = mine.confirmed || e.confirmed
                if (e.lastUsed > mine.lastUsed) {
                    mine.lastUsed = e.lastUsed
                    mine.display = e.display
                }
            }
        }
        total = words.values.sumOf { it.count.toLong() }
        for ((k, p) in other.pairs) {
            val mine = pairs[k]
            if (mine == null) {
                pairs[k] = PairEntry(p.next, p.count, p.lastUsed)
            } else {
                mine.count = maxOf(mine.count, p.count)
                if (p.lastUsed > mine.lastUsed) {
                    mine.lastUsed = p.lastUsed
                    mine.next = p.next
                }
            }
        }
        apostrophesTyped = maxOf(apostrophesTyped, other.apostrophesTyped)
        apostrophesAdded = maxOf(apostrophesAdded, other.apostrophesAdded)
        dirty = true
        if (words.size > MAX_WORDS || pairs.size > MAX_PAIRS) prune()
    }

    private fun prune() {
        fun <T> trim(map: HashMap<String, T>, max: Int, count: (T) -> Int, last: (T) -> Long) {
            if (map.size <= max) return
            val keep = map.entries
                .sortedWith(compareByDescending<Map.Entry<String, T>> { count(it.value) }.thenByDescending { last(it.value) })
                .take(max * 3 / 4)
                .map { it.key }
                .toHashSet()
            map.keys.retainAll(keep)
        }
        trim(words, MAX_WORDS, { it.count }, { it.lastUsed })
        trim(pairs, MAX_PAIRS, { it.count }, { it.lastUsed })
        total = words.values.sumOf { it.count.toLong() }
    }

    /** Writes everything learned; [saved] marks it as saved (a backup copy is not). */
    fun write(out: Writer, saved: Boolean = true) {
        out.write("# lumen user history v1\n")
        out.write("a\t$apostrophesTyped\t$apostrophesAdded\n")
        for ((_, e) in words) out.write("w\t${e.display}\t${e.count}\t${e.lastUsed}${if (e.confirmed) "\tc" else ""}\n")
        for ((k, p) in pairs) {
            val prev = k.substringBefore(SEPARATOR)
            out.write("p\t$prev\t${p.next}\t${p.count}\t${p.lastUsed}\n")
        }
        if (saved) dirty = false
    }

    companion object {
        private const val SEPARATOR = '\u0001'
        private const val MAX_WORD_LENGTH = 40
        /** The most a word the user favours gains: as much as being about 25 times as common. */
        const val MAX_BOOST = 40
        /** A word counts as favoured only once it has been typed a few times more than expected. */
        private const val BOOST_PRIOR = 2.0
        private const val BOOST_SHARE = 0.25
        /** The keyboard has added this many apostrophes, and this many times what the user typed themselves. */
        private const val LAZY_MIN = 4
        private const val LAZY_RATIO = 4
        private const val APOSTROPHE_MEMORY = 200
        private val LN2 = ln(2.0)
        const val MAX_WORDS = 12_000
        const val MAX_PAIRS = 30_000

        fun read(reader: BufferedReader): UserHistory {
            val h = UserHistory()
            while (true) {
                val line = reader.readLine() ?: break
                val f = line.split('\t')
                try {
                    when (f[0]) {
                        "w" -> h.words[CharFolding.fold(f[1])] = WordEntry(f[1], f[2].toInt(), f[3].toLong(), f.getOrNull(4) == "c")
                        "a" -> { h.apostrophesTyped = f[1].toInt(); h.apostrophesAdded = f[2].toInt() }
                        "p" -> h.pairs[CharFolding.fold(f[1]) + SEPARATOR + CharFolding.fold(f[2])] =
                            PairEntry(f[2], f[3].toInt(), f[4].toLong())
                    }
                } catch (_: RuntimeException) {
                    // Skip malformed lines rather than losing the whole history.
                }
            }
            h.total = h.words.values.sumOf { it.count.toLong() }
            return h
        }
    }
}
