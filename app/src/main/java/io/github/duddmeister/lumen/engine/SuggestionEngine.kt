package io.github.duddmeister.lumen.engine

import java.io.BufferedReader

/** One entry in the suggestion strip. */
class Suggestion(val text: String, val kind: Kind, val score: Float) {
    enum class Kind { TYPED, CORRECTION, COMPLETION, SHORTCUT, LEARNED, PREDICTION }

    override fun toString() = "$text($kind,${"%.1f".format(score)})"
}

class SuggestionResult(
    /** The word exactly as typed. */
    val typed: String,
    /** Whether the typed word is a known word (dictionary or learned). */
    val typedIsWord: Boolean,
    /** Ranked alternatives, best first; never contains [typed] itself. */
    val candidates: List<Suggestion>,
    /** What a space or punctuation will turn the typed word into; null keeps it. */
    val autoCorrection: String?,
    /** Emoji matching the typed word, best first. */
    val emoji: List<String>,
    /** Whether a space may correct this word: then it makes [autoCorrection], or keeps the typed word if that's null. */
    val corrects: Boolean = false,
    /**
     * Whether [autoCorrection] is sure enough to make where it can't be undone: enter, which
     * sends or searches straight away. Otherwise enter keeps the word as typed.
     */
    val sure: Boolean = false,
    /**
     * The typed word isn't one, and looks like a slip of one: left as typed, it isn't taken
     * for a word of the user's, however often it turns up, unless they insist on it.
     */
    val slipLike: Boolean = false,
) {
    /** The same, but a space keeps the typed word (a word put back to edit, typed on purpose). */
    fun keepingTyped() = SuggestionResult(typed, typedIsWord, candidates, null, emoji, corrects = false, slipLike = slipLike)

    companion object {
        val EMPTY = SuggestionResult("", false, emptyList(), null, emptyList())
    }
}

class SuggestionOptions(
    val autoCorrect: Boolean = true,
    val emojiSuggestions: Boolean = true,
    val maxResults: Int = 5,
)

class Shortcut(val replacement: String, val autoCorrect: Boolean)

/**
 * Lumen's prediction engine: combines the dictionary, the user's own words,
 * a tap spatial model and context to produce suggestions and autocorrections.
 * Pure Kotlin, so it is unit-tested on the JVM.
 */
class SuggestionEngine(
    val lexicon: Lexicon,
    private val shortcuts: Map<String, Shortcut>,
    private val nextWords: NextWordModel,
    val history: UserHistory,
    private val emojiKeywords: Map<String, List<String>>,
    private val pairs: WordPairs = WordPairs.EMPTY,
) {
    /** Typed words whose autocorrection the user undid; respected for the rest of the session. */
    private val rejected = HashSet<String>()

    /** Pairs of words the user took apart again after they were made one; likewise. */
    private val unjoined = HashSet<String>()

    private class Candidate(val text: String, var score: Float, var cost: Float, var kind: Suggestion.Kind, val freq: Int, val base: Int = freq) {
        /** For words read apart: whether anything but the reading itself says so (a tap above the space bar, a word put right). */
        var evident = false

        /**
         * What reading every typed letter as this word costs, when it can be read so: a word
         * finished from a slip ("inconsisten…") is also a word put right ("inconsistan").
         */
        var fixCost = Float.POSITIVE_INFINITY
    }

    fun suggest(
        word: TypedWord,
        context: List<String>,
        geometry: KeyGeometry?,
        options: SuggestionOptions = SuggestionOptions(),
    ): SuggestionResult {
        val typed = word.toString()
        if (typed.isEmpty()) return SuggestionResult.EMPTY
        val folded = CharFolding.fold(typed)
        val n = folded.length

        val node = lexicon.lookup(typed)
        val learned = history.entry(typed)
        val learnedCount = learned?.count ?: 0
        // A single letter is never the user's word just for turning up often: stray taps do.
        val typedIsWord = node >= 0 || learned?.confirmed == true || (learnedCount >= LEARNED_THRESHOLD && n >= 2) ||
            folded in rejected || isPossessive(typed)
        val hasDigits = typed.any { it.isDigit() }

        val previous = context.lastOrNull()
        val candidates = HashMap<String, Candidate>()
        // [base] is the dictionary's frequency for the word, before what the user's own typing adds.
        fun consider(text: String, freq: Int, cost: Float, kind: Suggestion.Kind, penalty: Float = 0f, base: Int = dictionaryFrequency(text)) {
            if (text == typed) return
            val score = freq - COST_WEIGHT * cost - penalty + pairBonus(previous, text, base)
            val c = candidates[text] ?: Candidate(text, score, cost, kind, freq, base).also { candidates[text] = it }
            if (score > c.score) {
                c.score = score; c.cost = cost; c.kind = kind
            }
            if (kind == Suggestion.Kind.CORRECTION && cost < c.fixCost) c.fixCost = cost
        }

        val maxCost = when {
            // A lone letter that isn't a word may be the key beside "a" or "I".
            n <= 1 -> if (typedIsWord) 0f else 0.85f
            // Enough for a tap squarely on a neighbouring key ("ti" for "to").
            n == 2 -> 0.85f
            n <= 4 -> 1.25f
            n <= 7 -> 2f
            else -> 2.5f
        }
        // A long word that isn't one may be misspelt rather than mistyped; a word typed right isn't.
        val query = SpatialQuery(word, geometry, folded, maxCost, minOf(1f, maxCost), 3, spelling = !typedIsWord && n >= SPELLING_MIN_LENGTH)
        lexicon.fuzzySearch(query) { found, cost, isCompletion ->
            if (lexicon.isSuggestable(found)) {
                val text = lexicon.wordAt(found)
                val base = lexicon.frequency(found)
                val freq = base + history.boost(text, base)
                if (isCompletion) {
                    // Completing a word that also needs correcting is a bigger leap than either alone.
                    val extra = text.length - n
                    val fuzzy = if (cost > 0f) FUZZY_COMPLETION_PENALTY else 0f
                    consider(text, freq, cost, Suggestion.Kind.COMPLETION, COMPLETION_BASE + COMPLETION_PER_CHAR * extra + fuzzy, base)
                } else {
                    consider(text, freq, cost, Suggestion.Kind.CORRECTION, base = base)
                }
            }
        }

        // Words the user taught Lumen that the dictionary does not know.
        history.forEachWord(LEARNED_THRESHOLD) { e ->
            if (lexicon.lookup(e.display) >= 0) return@forEachWord
            val key = CharFolding.fold(e.display)
            if (key.length < 2 && !e.confirmed) return@forEachWord
            val freq = LEARNED_BASE_FREQ + history.boost(e.display, 0)
            if (key.length > n && key.startsWith(folded)) {
                consider(e.display, freq, 0f, Suggestion.Kind.LEARNED, COMPLETION_BASE + COMPLETION_PER_CHAR * (key.length - n), base = 0)
            } else if (key.length in n - 2..n + 2 && n >= 3) {
                val cost = editCost(query, key)
                if (cost <= maxCost) consider(e.display, freq, cost, Suggestion.Kind.LEARNED, base = 0)
            }
        }

        shortcuts[folded]?.let { s ->
            if (s.autoCorrect) consider(s.replacement, SHORTCUT_FREQ, 0f, Suggestion.Kind.SHORTCUT)
            else consider(s.replacement, SUGGESTED_SHORTCUT_FREQ, 0.3f, Suggestion.Kind.SHORTCUT)
        }

        // Context: favour words that often follow the previous word.
        val predicted = if (context.isEmpty()) emptyList() else nextWords.predict(context, history, 24, minCount = 2)
        predicted.forEachIndexed { rank, (w, _) ->
            candidates[w]?.let { it.score += (CONTEXT_BONUS - rank).coerceAtLeast(4).toFloat() }
        }

        val singles = candidates.values.sortedByDescending { it.score }
        val lowercase = typed.none { it.isUpperCase() }
        // A capital typed mid-sentence marks a name: it isn't read apart ("Isla" isn't "Is a"),
        // nor taken for a guess.
        // (Typing all in capitals marks nothing.)
        val shouting = word.isAllCaps && previous != null && previous.length > 1 && previous.all { !it.isLetter() || it.isUpperCase() }
        val named = word.isCapitalized && previous != null && previous != NextWordModel.SENTENCE_START && !shouting
        // A few capitals on their own mid-sentence are an abbreviation ("MOT", "NHS"): left alone.
        val abbreviation = named && word.isAllCaps && n <= MAX_ABBREVIATION_LENGTH
        // Words run together, read apart: "thelink", "sincebthe". Not too far-fetched a reading,
        // though: "autocorected" isn't "auto corrected".
        val split = if (!typedIsWord && !hasDigits && n >= 3 && !named) {
            // The longer what was typed, the less it can be anything else, if there's a sign of
            // a slip in it. Words spelt right with no space ("shoreditch") may be a name instead.
            splitReading(word, folded, geometry, lowercase, previous)?.takeIf {
                it.score >= if (it.evident) MIN_SPLIT_SCORE - SPLIT_FLOOR_DROP * (n - SPLIT_FLOOR_FULL_LENGTH).coerceAtLeast(0) else MIN_PLAIN_SPLIT_SCORE
            }
        } else null
        val ranked = if (split == null) singles else (singles + split).sortedByDescending { it.score }
        val shortcut = shortcuts[folded]
        var sure = false
        // A word typed that another word nearly replaced: not counted as one the user favours.
        var doubtful = false
        val autoCorrection = when {
            !options.autoCorrect || folded in rejected || abbreviation -> null
            shortcut != null && shortcut.autoCorrect && lexicon.findExact(typed) < 0 ->
                applyCase(shortcut.replacement, word).also { sure = true }
            !typedIsWord && !hasDigits -> {
                // Only a close second to the best guess, or the best way to finish what was
                // typed: a guess far behind is usually wrong ("gir" isn't "air" or "girt", and
                // "tomor" isn't "to more"). A much longer word doesn't count as the best guess
                // for a finished one ("br" is "bar", whatever "British" scores).
                val best = ranked.firstOrNull { it.kind != Suggestion.Kind.COMPLETION || it.text.length - n <= 2 }?.score ?: 0f
                val bestFinish = singles.firstOrNull { CharFolding.fold(it.text).startsWith(folded) }
                // And only a likely one: a word Lumen doesn't know may be one it should ("tesco").
                val floor = correctionFloor(n)
                val single = singles.firstOrNull {
                    it.score >= floor && isAutoCorrectable(it, n, lowercase) && (it === bestFinish || best - it.score <= AUTOCORRECT_MARGIN) &&
                        // A name is put right only as another name, and never finished for the user.
                        (!named || it.kind != Suggestion.Kind.COMPLETION && it.text[0].isUpperCase())
                }
                val close = split?.takeIf { best - it.score <= AUTOCORRECT_MARGIN }
                val pick = if (close != null && (single == null || close.score > single.score)) close else single
                // Sure enough to make where it can't be undone: a word put right, well clear of the
                // floor. Not words read apart, nor a word finished, which may have been cut short.
                sure = pick != null && pick === single && pick.score >= floor + SURE_MARGIN &&
                    !(pick.kind == Suggestion.Kind.COMPLETION && pick.cost == 0f)
                // Nothing that sure: the best guess, shown in the middle of the strip, still beats
                // keeping a slip, if it is a word put right or one typed most of the way, and likely.
                (pick ?: ranked.firstOrNull()?.takeIf { n >= 2 && !named && it.score >= floor + GUESS_MARGIN && isBestGuessTaken(it, n, lowercase) })
                    ?.let { applyCase(it.text, word) }
            }
            // A name typed with its capital stays as it is.
            node >= 0 && named -> caseFix(typed, node, word)?.also { sure = true }
            // A slip first, so "tue" (meant "the") isn't taken for "Tue".
            node >= 0 -> likelierWord(node, word, ranked, previous, predicted) { doubtful = true }
                ?.let { applyCase(it.text, word) } ?: caseFix(typed, node, word)?.also { sure = true }
            else -> null
        }?.takeIf { it != typed }

        val seen = HashSet<String>()
        val out = ArrayList<Suggestion>()
        for (c in ranked) {
            val text = applyCase(c.text, word)
            if (text == typed || !seen.add(text)) continue
            out.add(Suggestion(text, c.kind, c.score))
            if (out.size == options.maxResults) break
        }
        val emoji = if (options.emojiSuggestions) emojiFor(folded, autoCorrection) else emptyList()
        // Not a word, but a letter away from a common one, or two run together: most likely a slip.
        val slipLike = doubtful || !typedIsWord && (n == 1 || split != null || singles.any { nearMiss(it, n) })
        return SuggestionResult(
            typed, typedIsWord, out, autoCorrection, emoji, corrects = options.autoCorrect,
            sure = sure && autoCorrection != null, slipLike = slipLike,
        )
    }

    /**
     * Whether two words typed with a space between were one: the space bar was caught in the
     * middle of it, in place of the letter above ("belie e" is "believe", "ha e" is "have").
     * [first] is the earlier word as typed and [committed] what it became; [second] is the
     * word being typed and [kept] what a space would make it; the space between them was
     * tapped at ([spaceX], [spaceY]). Returns the one word, or null to leave them as two.
     *
     * Only a tap near the top of the bar, under a letter, is read so. A space that meant
     * nothing at all ("th e") is not: on simulated typing that reading was wrong nine times
     * in ten, making one word of two typed right ("r u", "dog s").
     */
    fun rejoin(
        first: TypedWord, committed: String, second: TypedWord, kept: String, spaceX: Float, spaceY: Float,
        context: List<String>, geometry: KeyGeometry?,
    ): String? {
        if (geometry == null || first.isEmpty || second.isEmpty || ' ' in committed || ' ' in kept) return null
        if (first.length + second.length > MAX_JOIN_LENGTH) return null
        if (first.chars.any { it.isDigit() } || second.chars.any { it.isDigit() }) return null
        if (keptApart(committed, kept)) return null
        val (letter, spaceCost) = geometry.letterAboveSpace(spaceX, spaceY) ?: return null
        val previous = context.lastOrNull()
        // What the two are worth as they stand.
        val apart = worthAsWord(committed, previous) + worthAsWord(kept, committed) - SPLIT_WORD_OFFSET
        val joined = first.slice(0, first.length)
        joined.add(letter, spaceX, spaceY)
        for (i in 0 until second.length) joined.add(second.chars[i], second.tapX(i), second.tapY(i))
        var best: String? = null
        var bestScore = Float.NEGATIVE_INFINITY
        // The letters as they stand, or with one near miss: anything looser would make one
        // word of two by dropping the second ("did u" isn't "did").
        lexicon.fuzzySearch(SpatialQuery(joined, geometry, CharFolding.fold(joined.toString()), JOIN_MAX_COST, -1f, 0)) { found, cost, isCompletion ->
            if (isCompletion || !lexicon.isSuggestable(found)) return@fuzzySearch
            val text = lexicon.wordAt(found)
            val base = lexicon.frequency(found)
            if (base < MIN_AUTOCORRECT_FREQ) return@fuzzySearch
            val score = base + history.boost(text, base) + pairBonus(previous, text, base) - COST_WEIGHT * (cost + spaceCost)
            if (score > bestScore) { bestScore = score; best = text }
        }
        return best?.takeIf { bestScore - apart >= JOIN_MARGIN }?.let { applyCase(it, first) }
    }

    /**
     * Whether [first] and [second] are two words to this user: taken apart again after being
     * made one, or typed one after the other a few times already.
     */
    private fun keptApart(first: String, second: String): Boolean =
        pairKey(first, second) in unjoined || history.pairCount(first, second) >= LEARNED_THRESHOLD

    private fun pairKey(first: String, second: String) = CharFolding.fold(first) + " " + CharFolding.fold(second)

    /** What [text] is worth as a word after [previous]: little, if it isn't one. */
    private fun worthAsWord(text: String, previous: String?): Float {
        val node = lexicon.lookup(text)
        if (node < 0) return if (history.count(text) >= LEARNED_THRESHOLD && text.length > 1) LEARNED_BASE_FREQ.toFloat() else UNKNOWN_WORTH
        val base = lexicon.frequency(node)
        return base + history.boost(text, base) + pairBonus(previous, lexicon.wordAt(node), base)
    }

    /** "Sarah's", "heating's": a word the dictionary has, with 's. */
    private fun isPossessive(typed: String): Boolean {
        if (typed.length < 4 || !(typed.endsWith("'s") || typed.endsWith("’s"))) return false
        return lexicon.lookup(typed.substring(0, typed.length - 2)) >= 0
    }

    /** Whether [c] is a common word one slip from what was typed, or one letter longer. */
    private fun nearMiss(c: Candidate, typedLength: Int): Boolean = c.base >= NEAR_MISS_FREQ && when (c.kind) {
        Suggestion.Kind.CORRECTION -> c.cost <= NEAR_MISS_COST
        Suggestion.Kind.COMPLETION -> c.cost == 0f && c.text.length == typedLength + 1
        else -> false
    }

    /** One word of a split: the word read there, how common it is, and what reading it cost. */
    private class Part(val text: String, val freq: Int, val cost: Float, val base: Int, val contraction: Boolean = false)

    /**
     * What was typed read as two or more words: spaces never typed ("thelink"), or taps on
     * letters just above the space bar ("sincebthe"), even one tapped on the way to the space
     * bar itself ("imnnotn" is "I'm not"). The words are as typed, contractions too ("im"),
     * or one of them takes a small correction of its own ("lastbniggt"). Null when no reading
     * works.
     */
    /** Words read so far in a split, up to a space: what they are worth, what reading them cost, and whether that space was a tap above the space bar. */
    private class Reading(val parts: List<Part>, val score: Float, val cost: Float, val tapped: Boolean, val anyTap: Boolean = tapped)

    /**
     * What was typed read as two or more words: spaces never typed ("thelink"), or taps on
     * letters just above the space bar ("sincebthe"), even one tapped on the way to the space
     * bar itself ("imnnotn" is "I'm not") or just after it. Each word is as typed, a
     * contraction ("im"), or a small slip from a word ("tjebtraon" is "the train"). Null when
     * no reading works.
     *
     * It reads left to right: from each place a word can start, every word that the letters
     * from there on spell or nearly spell, then the space after it, keeping the best few
     * readings that reach each letter.
     */
    private fun splitReading(word: TypedWord, folded: String, geometry: KeyGeometry?, lowercase: Boolean, previous: String?): Candidate? {
        val n = folded.length
        if (n > MAX_SPLIT_LENGTH) return null
        // What reading each letter as a space costs: NaN where it can't be one.
        val space = FloatArray(n) { geometry?.spaceCost(folded[it], word.tapX(it), word.tapY(it)) ?: Float.NaN }
        val reached = Array(n + 1) { ArrayList<Reading>(2) }
        reached[0].add(Reading(emptyList(), 0f, 0f, false))
        // A first letter above the space bar may be a second tap at the space before.
        if (n > 3 && !space[0].isNaN()) reached[1].add(Reading(emptyList(), -COST_WEIGHT * space[0], space[0], true))
        var best: Candidate? = null
        fun offer(parts: List<Part>, score: Float, cost: Float, tapped: Boolean) {
            if (best.let { it == null || score > it.score }) {
                best = Candidate(parts.joinToString(" ") { it.text }, score, cost, Suggestion.Kind.CORRECTION, parts.minOf { it.freq }).also {
                    it.evident = tapped || parts.any { p -> p.cost > 0f }
                }
            }
        }
        fun reach(at: Int, reading: Reading) {
            val list = reached[at]
            list.add(reading)
            if (list.size > SPLIT_READINGS) list.remove(list.minBy { it.score })
        }
        for (start in 0 until n) {
            val readings = reached[start].filter { it.parts.size < MAX_SPLIT_WORDS }
            if (readings.isEmpty()) continue
            val words = partsFrom(word, folded, start, geometry, lowercase, first = readings.any { it.parts.isEmpty() })
            for (length in 1..n - start) {
                val end = start + length
                for (p in words[length] ?: continue) for (r in readings) {
                    val lead = r.parts.isEmpty()
                    if (!lead && p.contraction) continue
                    val before = r.parts.lastOrNull()?.text ?: previous
                    val score = r.score + p.freq - COST_WEIGHT * p.cost - shortPenalty(p, lead) + pairBonus(before, p.text, p.base) -
                        if (lead) 0f else SPLIT_WORD_OFFSET
                    val cost = r.cost + p.cost
                    // A word as short as two letters is put right only beside a tap above the space bar ("thbevenings").
                    val short = p.cost > 0f && length < 3
                    val parts = r.parts + p
                    if (end == n) {
                        if ((!lead || r.tapped) && !(short && !r.tapped)) offer(parts, score, cost, r.anyTap)
                        continue
                    }
                    if (!(short && !r.tapped)) reach(end, Reading(parts, score - COST_WEIGHT * MISSED_SPACE_COST, cost + MISSED_SPACE_COST, false, r.anyTap))
                    val tap = space[end]
                    if (!tap.isNaN()) {
                        if (end + 1 < n) reach(end + 1, Reading(parts, score - COST_WEIGHT * tap, cost + tap, true))
                        // A last letter above the space bar may be a tap on the way to it, before the real one.
                        else if (n > 3) offer(parts, score - COST_WEIGHT * tap, cost + tap, true)
                    }
                }
            }
        }
        return best
    }

    /**
     * The words that the letters from [from] on spell or nearly spell, by how many letters
     * each takes up: the likeliest few for each length. Letters that spell a word as they
     * stand aren't read as another ("istoo" is "is too", not "is to"). The [first] word may
     * be a contraction typed without its apostrophe.
     */
    private fun partsFrom(word: TypedWord, folded: String, from: Int, geometry: KeyGeometry?, lowercase: Boolean, first: Boolean): Array<ArrayList<Part>?> {
        val n = folded.length - from
        val found = arrayOfNulls<ArrayList<Part>>(n + 1)
        fun add(length: Int, p: Part) {
            val list = found[length] ?: ArrayList<Part>(PARTS_PER_LENGTH + 1).also { found[length] = it }
            if (p.cost == 0f && list.any { it.cost > 0f }) list.removeAll { it.cost > 0f }
            if (p.cost > 0f && list.any { it.cost == 0f }) return
            list.add(p)
            if (list.size > PARTS_PER_LENGTH) list.remove(list.minBy { it.freq - COST_WEIGHT * it.cost })
        }
        val query = SpatialQuery(word.slice(from, folded.length), geometry, folded.substring(from), SPLIT_CORRECTION_COST, -1f, 0)
        lexicon.fuzzyPrefixes(query) { node, length, cost ->
            if (!lexicon.isSuggestable(node)) return@fuzzyPrefixes
            val text = lexicon.wordAt(node)
            // Single letters stand alone only as "a" and "I", and only as typed.
            if (length == 1 && (cost > 0f || (text != "a" && text != "I"))) return@fuzzyPrefixes
            // An apostrophe put in is a contraction, which only opens a split.
            val contraction = cost > 0f && '\'' in text && text.length == length + 1
            if (contraction && !first) return@fuzzyPrefixes
            part(text, lexicon.frequency(node), if (contraction) 0f else cost, lowercase)?.let { add(length, if (contraction) Part(it.text, it.freq, 0f, it.base, true) else it) }
        }
        return found
    }

    /** What the word before says about [text] coming next, on the frequency scale; 0 when it says nothing. */
    /** The dictionary's frequency for [text], or 0 for a word it lacks. */
    private fun dictionaryFrequency(text: String): Int = lexicon.lookup(text).let { if (it >= 0) lexicon.frequency(it) else 0 }

    private fun pairBonus(previous: String?, text: String, frequency: Int): Float {
        val bits = previous?.let { pairs.score(it, text, frequency) } ?: return 0f
        return Lexicon.POINTS_PER_BIT * bits.coerceIn(PAIR_MIN_BITS, PAIR_MAX_BITS)
    }

    /**
     * How well a correction of a word [n] letters long that isn't one must score. Less for a
     * longer word: a small slip from a word Lumen knows is rarely anything else ("dissapoint").
     */
    private fun correctionFloor(n: Int) = MIN_CORRECTION_SCORE - FLOOR_DROP_PER_LETTER * (n - FLOOR_FULL_LENGTH).coerceAtLeast(0)

    /** Single letters stand alone only as "a" and "I", and even those are a stretch, but for "I" first ("iloveyou"). */
    private fun shortPenalty(p: Part, lead: Boolean) = if (p.text.length == 1 && !(lead && p.text == "I")) SPLIT_LETTER_PENALTY else 0f

    /**
     * A side of a split, if common enough. Typed in lower case, a name only if a well-known one
     * ("kaylee" isn't "Kay Lee"), and never an abbreviation ("cheee" isn't "CH see").
     */
    private fun part(text: String, dictFreq: Int, cost: Float, lowercase: Boolean): Part? {
        val freq = dictFreq + history.boost(text, dictFreq)
        if (freq < SPLIT_MIN_FREQ) return null
        if (lowercase && text != "I" && text.any { it.isUpperCase() }) {
            if (text.length > 1 && text.all { !it.isLetter() || it.isUpperCase() }) return null
            if (freq < NAME_MIN_FREQ) return null
        }
        return Part(text, freq, cost, dictFreq)
    }

    /**
     * Typed in lower case, a slip far more likely means an everyday word than an abbreviation
     * or a little-known name: "ppl" isn't "PPP", "lolol" isn't "Rollo".
     */
    private fun unlikelyName(c: Candidate, lowercase: Boolean): Boolean {
        if (!lowercase || c.kind == Suggestion.Kind.LEARNED || c.text.none { it.isUpperCase() }) return false
        return (c.text.length > 1 && c.text.all { !it.isLetter() || it.isUpperCase() }) || c.freq < NAME_MIN_FREQ
    }

    /**
     * The best guess for a word that isn't one, taken by a space when nothing surer is: a word
     * put right, or one typed most of the way: two letters short at most of four typed, three
     * of five ("remem" is "remember").
     */
    private fun isBestGuessTaken(c: Candidate, typedLength: Int, lowercase: Boolean): Boolean {
        if (unlikelyName(c, lowercase)) return false
        return when (c.kind) {
            Suggestion.Kind.CORRECTION, Suggestion.Kind.LEARNED -> c.freq >= MIN_AUTOCORRECT_FREQ || c.kind == Suggestion.Kind.LEARNED
            Suggestion.Kind.COMPLETION -> c.freq >= MIN_AUTOCORRECT_FREQ && (
                if (c.cost > 0f) c.fixCost.isFinite()
                else typedLength >= 4 && c.text.length - typedLength <= (if (typedLength >= 5) 3 else 2)
                )
            else -> false
        }
    }

    private fun isAutoCorrectable(c: Candidate, typedLength: Int, lowercase: Boolean): Boolean {
        if (c.kind == Suggestion.Kind.SHORTCUT) return c.cost == 0f
        // A lone letter becomes only "a" or "I", from the key beside.
        if (typedLength < 2) return c.kind == Suggestion.Kind.CORRECTION && c.text.length == 1 && c.cost <= 0.8f
        if (unlikelyName(c, lowercase)) return false
        val maxAuto = when {
            // One neighbouring key, even squarely on it ("ti" for "to"), or two letters swapped.
            typedLength == 2 -> 0.8f
            typedLength <= 4 -> 1f
            typedLength <= 7 -> 1.6f
            else -> 2.2f
        }
        // Finished from a slip, but just as well a word put right: "inconsistan" is "inconsistent".
        if (c.kind == Suggestion.Kind.COMPLETION && c.cost > 0f && c.fixCost <= maxAuto) return c.freq >= MIN_AUTOCORRECT_FREQ
        if (c.cost > maxAuto) return false
        if (c.kind == Suggestion.Kind.COMPLETION) {
            if (c.cost > 0f) return false
            val extra = c.text.length - typedLength
            // Two or three letters are finished only as an everyday word one longer: "th" is
            // "the" and "ful" is "full" (but "nav" isn't "Navy").
            val dropped = extra == 1 && c.text.none { it.isUpperCase() } &&
                (typedLength == 2 && c.freq >= TWO_LETTER_FINISH_FREQ || typedLength == 3 && c.freq >= SHORT_FINISH_FREQ)
            if (!dropped && !(typedLength >= 4 && extra <= 1) && !(typedLength >= 6 && extra <= 2)) return false
        }
        return c.freq >= MIN_AUTOCORRECT_FREQ || c.kind == Suggestion.Kind.LEARNED
    }

    /**
     * A real word that was most likely a slip onto it: "bur" for "but", "nit" for "not", "tue"
     * for "the", and, going by the word before, "I jeep" for "I keep" and "to he" for "to the".
     * The word a slip away must be likelier here than the word typed by a margin, and by more
     * the surer the taps were of the word typed: a tap squarely on a key takes more to read
     * as the key beside it than one that landed between the two. So rare words typed on
     * purpose stay ("vet", "lime"), as do common ones ("form"), unless what came before makes
     * them very unlikely. A word the user insisted on, or a rare one they have typed before,
     * is theirs and stays.
     *
     * The same word with an apostrophe ("its" for "it's", "ill" for "I'll", "were" for
     * "we're") takes less for someone who leaves apostrophes to the keyboard, and more for
     * someone who types their own.
     *
     * [doubt] is called when the word typed stays, but only just: it isn't then counted as a
     * word the user favours.
     */
    private fun likelierWord(
        node: Int, word: TypedWord, ranked: List<Candidate>, previous: String?, predicted: List<Pair<String, Float>>, doubt: () -> Unit,
    ): Candidate? {
        if (word.length < 2) return null
        val typed = lexicon.wordAt(node)
        val folded = CharFolding.fold(typed)
        val own = history.entry(typed)
        val typedFreq = lexicon.frequency(node)
        if (own != null && (own.confirmed || typedFreq <= OWN_WORD_FREQ)) return null
        if (predicted.any { CharFolding.fold(it.first) == folded }) return null
        // In lower case, a word the dictionary only knows as a name ("kidd") is as good as rare.
        val asName = word.chars.none { it.isUpperCase() } && typed.any { it.isUpperCase() }
        val fits = pairBonus(previous, typed, typedFreq)
        val typedScore = typedFreq + history.boost(typed, typedFreq) - (if (asName) NAME_DISCOUNT else 0f) + fits
        // A word that doesn't belong after the one before needs less to give way ("to he").
        val relief = if (fits <= REAL_WORD_MISFIT) REAL_WORD_MISFIT_RELIEF else 0f
        // Without the taps to go on (a word picked up again at the cursor), only a missing
        // apostrophe or two letters swapped count.
        val tapped = (0 until word.length).none { word.tapX(it).isNaN() }
        var best: Candidate? = null
        // How far past what it needed the best candidate is.
        var bestLead = Float.NEGATIVE_INFINITY
        for (c in ranked.take(REAL_WORD_CANDIDATES)) {
            val score = c.freq + pairBonus(previous, c.text, c.base)
            val lead = when {
                c.text.length == typed.length + 1 && c.text.replace("'", "").equals(typed, ignoreCase = true) ->
                    c.base + pairBonus(previous, c.text, c.base) - typedScore - when {
                        history.typesApostrophes -> CAREFUL_APOSTROPHE_MARGIN
                        history.leavesApostrophes && c.base >= LAZY_APOSTROPHE_FREQ -> LAZY_APOSTROPHE_MARGIN
                        else -> APOSTROPHE_MARGIN
                    }
                // A rare word that is nearly always a slip of a common one ("bot" for "not").
                c.kind == Suggestion.Kind.SHORTCUT -> c.base + pairBonus(previous, c.text, c.base) - typedScore + SHORTCUT_LEAD
                else -> {
                    val cost = when (c.kind) {
                        // A letter typed that the word lacks counts in full, even one doubled: a
                        // real word with a double letter was most likely meant ("wee", "off").
                        Suggestion.Kind.CORRECTION -> if (c.text.length < typed.length) maxOf(c.cost, 1f) else c.cost
                        // One letter short: a tap that never registered.
                        Suggestion.Kind.COMPLETION -> if (c.cost == 0f && c.text.length == typed.length + 1) Lexicon.DROPPED_COST else continue
                        else -> continue
                    }
                    if (cost > REAL_WORD_MAX_COST || ' ' in c.text) continue
                    if (!tapped && cost != Lexicon.TRANSPOSE_COST) continue
                    score - COST_WEIGHT * cost - typedScore - (REAL_WORD_MARGIN + REAL_WORD_TAP_MARGIN * cost - relief)
                }
            }
            if (lead > bestLead) { bestLead = lead; best = c }
        }
        if (best != null && bestLead >= -DOUBT_MARGIN) doubt()
        return best?.takeIf { bestLead >= 0f }
    }

    /**
     * "monday" -> "Monday": capitalise names the dictionary only knows capitalised.
     * Acronyms ("LOL", "PM") are left alone because people type them lowercase on purpose.
     */
    private fun caseFix(typed: String, node: Int, word: TypedWord): String? {
        val dict = lexicon.wordAt(node)
        if (dict == typed || lexicon.findExact(typed) >= 0) return null
        if (!dict[0].isUpperCase() || dict.drop(1).any { it.isUpperCase() }) return null
        if (dict.lowercase() != typed.lowercase()) return null // accents differ: leave the user's spelling
        if (typed.drop(1).any { it.isUpperCase() }) return null
        return applyCase(dict, word)
    }

    private fun emojiFor(folded: String, autoCorrection: String?): List<String> {
        val key = autoCorrection?.let { CharFolding.fold(it) } ?: folded
        return emojiKeywords[key] ?: emptyList()
    }

    /** Next-word predictions after [context] (most recent word last). */
    fun predict(context: List<String>, limit: Int = 5): List<Suggestion> =
        nextWords.predict(context, history, limit * 2)
            .filter { (w, _) -> isOfferable(w) }
            .take(limit)
            .map { (w, s) -> Suggestion(w, Suggestion.Kind.PREDICTION, s) }

    /** Predictions come from curated seeds or the user's own typing; only offensive words are held back. */
    private fun isOfferable(word: String): Boolean {
        val node = lexicon.lookup(word)
        return node < 0 || !lexicon.isOffensive(node)
    }

    /**
     * The user insisted on [typed] over its correction (picked it, or kept it after undoing the
     * correction): it is never corrected again, and is learned as theirs at once if [learn].
     * If the correction had made one word of it and the word before, [first], the two stay
     * two words from now on.
     */
    fun rejectAutoCorrection(typed: String, now: Long, learn: Boolean = true, first: String? = null) {
        rejected.add(CharFolding.fold(typed))
        if (first != null) unjoined.add(pairKey(first, typed))
        if (learn) history.record(typed, first, now, weight = LEARNED_THRESHOLD, confirmed = true)
    }

    /**
     * The user undid an autocorrection of [typed]: it isn't corrected again while they decide.
     * Keeping it rejects the correction; changing it ([releaseAutoCorrection]) means the undo
     * was for something else, such as a comma ("thnks" undone, then fixed by hand).
     */
    fun holdAutoCorrection(typed: String) {
        rejected.add(CharFolding.fold(typed))
    }

    fun releaseAutoCorrection(typed: String) {
        rejected.remove(CharFolding.fold(typed))
    }

    /**
     * Notes how a contraction came about: [added] when the keyboard put its apostrophe in,
     * otherwise typed by the user. Someone who leaves them all to the keyboard means "it's"
     * by "its" far more often than someone who types their own.
     */
    fun noteApostrophe(added: Boolean) = history.noteApostrophe(added)

    /** Records a committed word so that frequent words and phrases rise to the top. */
    fun learn(word: String, previous: String?, now: Long) {
        // A correction can be two words ("a bit", "the station"): each follows the one before.
        var before = previous
        for (part in word.split(' ')) {
            val clean = part.trim('\'', '-', '.')
            if (clean.isEmpty() || clean.any { it.isDigit() } || clean.length > 32) {
                before = null
                continue
            }
            history.record(clean, before, now)
            before = clean
        }
    }

    fun forget(word: String) = history.forget(word)

    /** Weighted edit distance with the same costs as the trie search, for words outside the trie. */
    private fun editCost(q: FuzzyQuery, candidate: String): Float {
        val a = q.input
        val n = a.length
        val m = candidate.length
        var prev2 = FloatArray(n + 1)
        var prev = FloatArray(n + 1)
        var cur = FloatArray(n + 1)
        for (i in 1..n) prev[i] = prev[i - 1] + q.deleteCost(i - 1)
        for (j in 1..m) {
            val c = candidate[j - 1]
            val ins = q.insertCost(c, if (j > 1) candidate[j - 2] else '\u0000')
            cur[0] = prev[0] + ins
            for (i in 1..n) {
                val t = a[i - 1]
                var v = prev[i - 1] + if (t == c) 0f else q.substitutionCost(i - 1, c)
                v = minOf(v, prev[i] + ins, cur[i - 1] + q.deleteCost(i - 1))
                if (i > 1 && j > 1 && t == candidate[j - 2] && a[i - 2] == c && t != c) {
                    v = minOf(v, prev2[i - 2] + Lexicon.TRANSPOSE_COST)
                }
                cur[i] = v
            }
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[n]
    }

    companion object {
        const val COST_WEIGHT = 55f
        const val COMPLETION_BASE = 6f
        const val COMPLETION_PER_CHAR = 3f
        const val FUZZY_COMPLETION_PENALTY = 15f
        const val CONTEXT_BONUS = 28
        const val SHORTCUT_FREQ = 240
        const val SUGGESTED_SHORTCUT_FREQ = 150
        const val LEARNED_BASE_FREQ = 110
        /**
         * A word the dictionary lacks is the user's after this many uses: three, so a slip that
         * autocorrect missed twice isn't taken for a word. Insisting on it counts this much at once.
         */
        const val LEARNED_THRESHOLD = 3
        const val MIN_AUTOCORRECT_FREQ = 40
        /** A word left as typed that isn't one is likely a slip if a word this common is this little away. */
        const val NEAR_MISS_FREQ = 100
        const val NEAR_MISS_COST = 1f
        /** Words typed fewer times than this are looked over again by [tidy]. */
        private const val TIDY_COUNT = 8

        /**
         * Forgets what was taken for the user's words but were most likely slips, which earlier
         * versions learned after three uses: single letters, and words a letter away from a
         * common one. Words the user insisted on, or typed many times, stay. Returns how many went.
         */
        fun tidy(lexicon: Lexicon, history: UserHistory): Int = history.forgetWhere { e ->
            val key = CharFolding.fold(e.display)
            when {
                e.confirmed || lexicon.lookup(e.display) >= 0 -> false
                key.length == 1 -> true
                e.count >= TIDY_COUNT -> false
                else -> {
                    var near = false
                    val query = object : FuzzyQuery(key, NEAR_MISS_COST, -1f, 0) {
                        override fun substitutionCost(index: Int, candidate: Char) = 1f
                    }
                    lexicon.fuzzySearch(query) { found, _, isCompletion ->
                        if (!isCompletion && lexicon.frequency(found) >= NEAR_MISS_FREQ) near = true
                    }
                    near
                }
            }
        }
        /** What the word before says is kept within these bits: a word that doesn't belong there loses much, one that does gains less. */
        const val PAIR_MIN_BITS = -12f
        const val PAIR_MAX_BITS = 8f
        /** Words read apart pay for the second word: the likelier one word is, the less two can win. */
        const val SPLIT_WORD_OFFSET = 230f
        /** A space never typed between two words ("thelink"). */
        const val MISSED_SPACE_COST = 0.8f
        /** Each side of a split must be at least this common a word... */
        const val SPLIT_MIN_FREQ = 80
        /** ...and a lone "a" or "I" pays this much more. */
        const val SPLIT_LETTER_PENALTY = 25f
        /** A word of a split may be a slip this far from what was typed ("lastbniggt")... */
        const val SPLIT_CORRECTION_COST = 1.25f
        /** ...in a split into this many words at most ("letmeknow"). */
        const val MAX_SPLIT_WORDS = 3
        /** Longer than this, and what was typed isn't read apart. */
        const val MAX_SPLIT_LENGTH = 28
        /** How many words are kept for each stretch of letters, and how many readings up to each letter. */
        const val PARTS_PER_LENGTH = 3
        const val SPLIT_READINGS = 4
        /** Capitals this few on their own are an abbreviation, left as typed ("MOT"). */
        const val MAX_ABBREVIATION_LENGTH = 5
        /** Two words are read as one only up to this many letters between them... */
        const val MAX_JOIN_LENGTH = 18
        /** ...if their letters spell the word, or nearly (one near miss)... */
        const val JOIN_MAX_COST = 0.5f
        /** ...and it beats the two as they stand by this much. */
        const val JOIN_MARGIN = 50f
        /** What a word Lumen doesn't know counts for, when weighing it against a reading that does without it. */
        const val UNKNOWN_WORTH = 30f
        /**
         * A real word gives way to one a slip away, among the best [REAL_WORD_CANDIDATES]
         * and at most [REAL_WORD_MAX_COST] off, that is likelier here by this much...
         */
        const val REAL_WORD_MARGIN = 45f
        /** ...and by this much more for each unit the slip costs (measured on simulated typing). */
        const val REAL_WORD_TAP_MARGIN = 33f
        const val REAL_WORD_CANDIDATES = 8
        const val REAL_WORD_MAX_COST = 1f
        /** A word this unlikely after the one before (on the frequency scale) needs this much less to give way. */
        const val REAL_WORD_MISFIT = -35f
        const val REAL_WORD_MISFIT_RELIEF = 30f
        /** A word this rare or rarer that the user has typed before is theirs. */
        const val OWN_WORD_FREQ = 120
        /** Typed in lower case, a word the dictionary only knows as a name counts as this much rarer. */
        const val NAME_DISCOUNT = 30f
        /** The same word with an apostrophe has to be this much likelier ("its" for "it's")... */
        const val APOSTROPHE_MARGIN = 60f
        /** ...or this much, for someone who types their own apostrophes... */
        const val CAREFUL_APOSTROPHE_MARGIN = 80f
        /** ...or only as likely, for someone who leaves them to the keyboard, if a contraction this common. */
        const val LAZY_APOSTROPHE_MARGIN = 0f
        const val LAZY_APOSTROPHE_FREQ = 130
        /** A rare word listed as nearly always a slip of another ("bot" for "not") gives way even to one this much less likely. */
        const val SHORTCUT_LEAD = 10f
        /** A word that stays by less than this isn't counted as one the user favours. */
        const val DOUBT_MARGIN = 40f
        /**
         * Words this long and longer that aren't words are read as possibly misspelt as well as
         * mistyped ("inconsistant"); shorter ones are mostly slips ("summee" is "summer", not "same").
         */
        const val SPELLING_MIN_LENGTH = 7
        /** How far behind the best guess a correction may score (measured on simulated typing). */
        const val AUTOCORRECT_MARGIN = 20f
        /**
         * What a correction of a word Lumen doesn't know must score (how common it is, less what
         * reading the taps as it costs): a weaker guess is more often a name, a shop or slang it
         * lacks than a slip ("tesco" isn't "fresco", nor "lidl" "lid")...
         */
        const val MIN_CORRECTION_SCORE = 40f
        /** ...less this for each letter past this many... */
        const val FLOOR_DROP_PER_LETTER = 5f
        const val FLOOR_FULL_LENGTH = 6
        /** ...and this much more for the best guess, taken when no correction is that sure. */
        const val GUESS_MARGIN = 20f
        /** Enter, which sends or searches at once, makes only corrections this far above the floor. */
        const val SURE_MARGIN = 40f
        /**
         * Words read apart score below one word by design (each extra word pays [SPLIT_WORD_OFFSET]):
         * below this, a reading is too far-fetched to make ("autocorected" isn't "auto corrected")...
         */
        const val MIN_SPLIT_SCORE = -80f
        /** ...less this for each letter past this many: long letters that spell no word are seldom anything else... */
        const val SPLIT_FLOOR_DROP = 20f
        const val SPLIT_FLOOR_FULL_LENGTH = 8
        /** ...but words spelt right with no sign of a slip have to do this well: they may be a name ("shoreditch"). */
        const val MIN_PLAIN_SPLIT_SCORE = 0f
        /** Lower-case typing is corrected to a name only this common ("London", not "Rollo"). */
        const val NAME_MIN_FREQ = 100
        /** Three letters short of an everyday word by one ("wil", "hav") are finished as it... */
        const val SHORT_FINISH_FREQ = 120
        /** ...and two letters only as a very common one ("th", "wa"). */
        const val TWO_LETTER_FINISH_FREQ = 160
        fun applyCase(candidate: String, typed: TypedWord): String = when {
            typed.isAllCaps -> candidate.uppercase()
            typed.isCapitalized && candidate.isNotEmpty() && candidate[0].isLowerCase() ->
                candidate[0].uppercaseChar() + candidate.substring(1)
            else -> candidate
        }

        fun readShortcuts(reader: BufferedReader): Map<String, Shortcut> {
            val map = HashMap<String, Shortcut>()
            while (true) {
                val line = reader.readLine() ?: break
                val f = line.split('\t')
                if (f.size >= 2) map[CharFolding.fold(f[0])] = Shortcut(f[1], f.getOrNull(2) != "s")
            }
            return map
        }

        fun readEmojiKeywords(reader: BufferedReader): Map<String, List<String>> {
            val map = HashMap<String, List<String>>()
            while (true) {
                val line = reader.readLine() ?: break
                val tab = line.indexOf('\t')
                if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1).split(' ')
            }
            return map
        }
    }
}
