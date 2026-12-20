package sim

/** Words of [text] for comparing: lower case, without the punctuation around them. */
fun words(text: String, strict: Boolean = false, apostrophes: Boolean = true): List<String> =
    text.split(Regex("\\s+")).mapNotNull { raw ->
        if (strict) return@mapNotNull raw.takeIf { it.isNotEmpty() }
        var w = raw.lowercase().replace('’', '\'').trim { !it.isLetterOrDigit() }
        if (!apostrophes) w = w.replace("'", "")
        w.takeIf { it.isNotEmpty() }
    }

/** A word of the text meant beside the word that came out for it; either is null where the other has no partner. */
class Pairing(val meant: String?, val got: String?)

/** Lines [meant] up with [got], changing as few words as possible. */
fun align(meant: List<String>, got: List<String>): List<Pairing> {
    val n = meant.size
    val m = got.size
    val d = Array(n + 1) { IntArray(m + 1) }
    for (i in 0..n) d[i][0] = i
    for (j in 0..m) d[0][j] = j
    for (i in 1..n) for (j in 1..m) {
        d[i][j] = minOf(d[i - 1][j - 1] + if (meant[i - 1] == got[j - 1]) 0 else 1, d[i - 1][j] + 1, d[i][j - 1] + 1)
    }
    val out = ArrayList<Pairing>()
    var i = n
    var j = m
    while (i > 0 || j > 0) {
        when {
            i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + (if (meant[i - 1] == got[j - 1]) 0 else 1) -> {
                out.add(Pairing(meant[i - 1], got[j - 1])); i--; j--
            }
            i > 0 && d[i][j] == d[i - 1][j] + 1 -> { out.add(Pairing(meant[i - 1], null)); i-- }
            else -> { out.add(Pairing(null, got[j - 1])); j-- }
        }
    }
    out.reverse()
    return out
}

fun distance(meant: List<String>, got: List<String>): Int = align(meant, got).count { it.meant != it.got }

/** What became of the words of a run of sentences. */
class Tally {
    var sentences = 0
    var perfect = 0
    var words = 0
    /** Words wrong as typed, before any correction. */
    var rawErrors = 0
    /** Words wrong in what came out: ignoring case and punctuation, exactly, and also ignoring apostrophes. */
    var errors = 0
    var strictErrors = 0
    var looseErrors = 0
    /** Typed wrong and put right; typed wrong and left; typed wrong and made something else; typed right and changed. */
    var fixed = 0
    var kept = 0
    var wrong = 0
    var broken = 0
    var taps = 0
    var slips = 0

    fun add(o: Tally) {
        sentences += o.sentences; perfect += o.perfect; words += o.words; rawErrors += o.rawErrors; errors += o.errors
        strictErrors += o.strictErrors; looseErrors += o.looseErrors; fixed += o.fixed; kept += o.kept; wrong += o.wrong
        broken += o.broken; taps += o.taps; slips += o.slips
    }

    private fun pct(a: Int, b: Int) = if (b == 0) 0.0 else 100.0 * a / b

    override fun toString() = "words %6d  typed wrong %5.2f%%  still wrong %5.2f%% (loose %5.2f%%, exact %5.2f%%)  fixed %5d kept %4d wrong %4d broken %4d  perfect sentences %5.1f%%  missed keys %4.1f%%".format(
        words, pct(rawErrors, words), pct(errors, words), pct(looseErrors, words), pct(strictErrors, words), fixed, kept, wrong, broken,
        pct(perfect, sentences), pct(slips, taps),
    )

    fun row() = "%d\t%.3f\t%.3f\t%.3f\t%.3f\t%d\t%d\t%d\t%d\t%.1f".format(
        words, pct(rawErrors, words), pct(errors, words), pct(looseErrors, words), pct(strictErrors, words), fixed, kept, wrong, broken, pct(perfect, sentences),
    )
}
