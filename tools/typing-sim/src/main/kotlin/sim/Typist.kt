package sim

import io.github.duddmeister.lumen.keyboard.Key
import io.github.duddmeister.lumen.keyboard.KeyCodes
import java.util.Random

/**
 * How someone types: how far their thumbs scatter around the keys, in millimetres, and how
 * often they miss a letter out, double one, swap two, or miss the space bar.
 *
 * The scatter follows what studies of thumb typing on phones report (Azenkot and Zhai 2012;
 * Henze et al. 2012; Bi et al. 2013): roughly normal around a point a little below the key's
 * centre, a standard deviation of 1.1 to 2 mm, wider down the keys than across, the odd tap
 * far sloppier than the rest, and each thumb pulling a little towards the middle.
 */
class Profile(
    val name: String,
    val sigmaX: Float,
    val sigmaY: Float,
    val biasX: Float = 0f,
    val biasY: Float = 0.5f,
    val handBias: Float = 0.3f,
    val sloppy: Double = 0.06,
    val sloppyScale: Float = 2f,
    val omit: Double,
    val double: Double,
    val swap: Double,
    val bounce: Double = 0.0,
    val spaceMiss: Double,
    /** Where on the space bar they aim, from its top (0) to its bottom (1): thumbs coming from the letters land high. */
    val spaceAimY: Float = 0.38f,
    val spaceSigmaX: Float = 2.6f,
    /** Never reaches for shift or the apostrophe: leaves capitals and "don't" to the keyboard. */
    val lazy: Boolean = true,
    /** How often a word with a common misspelling is typed that way. */
    val misspell: Double = 0.0,
    val gapMs: Int = 170,
) {
    fun with(name: String = this.name, lazy: Boolean = this.lazy, misspell: Double = this.misspell) = Profile(
        name, sigmaX, sigmaY, biasX, biasY, handBias, sloppy, sloppyScale, omit, double, swap, bounce, spaceMiss, spaceAimY,
        spaceSigmaX, lazy, misspell, gapMs,
    )

    companion object {
        val CAREFUL = Profile("careful", 1.05f, 1.25f, omit = .003, double = .002, swap = .002, spaceMiss = .004, gapMs = 230)
        val NORMAL = Profile("normal", 1.35f, 1.6f, omit = .007, double = .004, swap = .005, bounce = .001, spaceMiss = .010)
        val FAST = Profile("fast", 1.7f, 2.0f, omit = .012, double = .006, swap = .009, bounce = .002, spaceMiss = .020, gapMs = 120)
        /** A different hand: taps drift right and low, more across than down, with few slips of other kinds. */
        val DRIFT = Profile(
            "drift", 1.6f, 1.5f, biasX = 0.7f, biasY = 0.9f, handBias = 0f, sloppy = 0.1, sloppyScale = 1.8f,
            omit = .006, double = .003, swap = .004, spaceMiss = .012, spaceAimY = 0.3f, gapMs = 150,
        )
        /** Never misses: what comes out wrong is the keyboard's doing alone. */
        val PERFECT = Profile("perfect", 0f, 0f, biasY = 0f, handBias = 0f, sloppy = 0.0, omit = 0.0, double = 0.0, swap = 0.0, spaceMiss = 0.0, spaceSigmaX = 0f)
        val ALL = listOf(CAREFUL, NORMAL, FAST, DRIFT)
        fun named(name: String) = (ALL + PERFECT).first { it.name == name }
    }
}

/** One thing the typist does. Offsets are in millimetres from where they aim. */
sealed class Stroke(val gapMs: Int)
class LetterTap(val letter: Char, val upper: Boolean, val dx: Float, val dy: Float, gapMs: Int) : Stroke(gapMs)
class SpaceTap(val dx: Float, val dy: Float, gapMs: Int) : Stroke(gapMs)
/** A tap on a punctuation key of the letters page ("." or ","). */
class PunctTap(val key: Char, val dx: Float, val dy: Float, gapMs: Int) : Stroke(gapMs)
/** A character from a long-press panel or the symbols page: no chance of a slip. */
class SymbolEntry(val text: String, gapMs: Int) : Stroke(gapMs)
class EnterTap(gapMs: Int) : Stroke(gapMs)

class Typist(val profile: Profile, private val misspellings: Map<String, List<String>> = emptyMap()) {

    /** What the typist's thumbs do to type [text], slips and all; the same [seed] gives the same strokes. */
    fun strokes(text: String, seed: Long, enter: Boolean = false): List<Stroke> {
        val rnd = Random(seed)
        val p = profile
        val out = ArrayList<Stroke>()
        fun gap() = (p.gapMs * (0.6 + 0.8 * rnd.nextDouble())).toInt()
        fun scatter(sx: Float, sy: Float): FloatArray {
            val scale = if (rnd.nextDouble() < p.sloppy) p.sloppyScale else 1f
            return floatArrayOf((rnd.nextGaussian() * sx * scale).toFloat(), (rnd.nextGaussian() * sy * scale).toFloat())
        }
        fun letter(c: Char) {
            val s = scatter(p.sigmaX, p.sigmaY)
            out.add(LetterTap(c.lowercaseChar(), c.isUpperCase(), s[0], s[1], gap()))
        }
        val chars = misspell(text, rnd)
        var i = 0
        while (i < chars.length) {
            val c = chars[i]
            when {
                c.isLetter() && c.code < 128 -> {
                    val r = rnd.nextDouble()
                    val next = chars.getOrNull(i + 1)
                    when {
                        r < p.omit -> Unit
                        r < p.omit + p.swap && next != null && next.isLetter() && next.code < 128 && next != c -> {
                            letter(next); letter(c); i++
                        }
                        else -> {
                            letter(c)
                            if (rnd.nextDouble() < p.double) {
                                val first = out.last() as LetterTap
                                out.add(LetterTap(first.letter, false, first.dx + (rnd.nextGaussian() * 0.3).toFloat(), first.dy + (rnd.nextGaussian() * 0.3).toFloat(), 90))
                            }
                            if (rnd.nextDouble() < p.bounce) {
                                // A stray touch beside the key just typed.
                                val side = if (rnd.nextBoolean()) 6.4f else -6.4f
                                val first = out.last() as LetterTap
                                out.add(LetterTap(first.letter, false, first.dx + side, first.dy + (rnd.nextGaussian() * 1.5).toFloat(), 60))
                            }
                        }
                    }
                }
                c == ' ' -> if (rnd.nextDouble() >= p.spaceMiss) {
                    val s = scatter(p.spaceSigmaX, p.sigmaY)
                    out.add(SpaceTap(s[0], s[1], gap()))
                    if (rnd.nextDouble() < p.double * 0.5) out.add(SpaceTap(s[0], s[1], 100))
                }
                c == '\'' || c == '’' -> if (!p.lazy) out.add(SymbolEntry("'", gap() + 250))
                c == '.' || c == ',' -> {
                    val s = scatter(p.sigmaX, p.sigmaY)
                    out.add(PunctTap(c, s[0], s[1], gap()))
                }
                else -> out.add(SymbolEntry(c.toString(), gap() + 300))
            }
            i++
        }
        if (enter) out.add(EnterTap(gap() + 100))
        return out
    }

    /** [text] with some of its words spelt the way people commonly misspell them. */
    private fun misspell(text: String, rnd: Random): String {
        if (profile.misspell <= 0.0 || misspellings.isEmpty()) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (!text[i].isLetter()) { out.append(text[i]); i++; continue }
            var j = i
            while (j < text.length && text[j].isLetter()) j++
            val word = text.substring(i, j)
            val wrong = misspellings[word.lowercase()]
            if (wrong != null && rnd.nextDouble() < profile.misspell) {
                val w = wrong[rnd.nextInt(wrong.size)]
                out.append(if (word[0].isUpperCase()) w.replaceFirstChar { it.uppercaseChar() } else w)
            } else {
                out.append(word)
            }
            i = j
        }
        return out.toString()
    }
}

/** Plays a typist's strokes on a [SimIme]. */
class Hands(private val ime: SimIme, private val profile: Profile, private val clock: SimClock = SimClock.get()) {
    private var lastLeft = false
    /** Touches that hit a key other than the one aimed at. */
    var slips = 0
        private set
    var taps = 0
        private set

    private val mm = SimIme.PX_PER_MM
    /** For measuring what knowing each thumb's lean would be worth: with -Dsim.unbiased=1 the lean is taken out. */
    private val lean = if (System.getProperty("sim.unbiased") != null) 0f else 1f

    fun play(strokes: List<Stroke>) {
        for (s in strokes) {
            clock.advance(s.gapMs.toLong())
            when (s) {
                is LetterTap -> {
                    val key = ime.keyFor(s.letter) ?: continue
                    if (s.upper && !profile.lazy && !ime.shifted) ime.tapShift()
                    val left = key.bounds.centerX() < SimIme.WIDTH / 2f
                    val hand = if (left) profile.handBias else -profile.handBias
                    touch(key, key.bounds.centerX() + ((profile.biasX + hand) * lean + s.dx) * mm, key.bounds.centerY() + (profile.biasY * lean + s.dy) * mm)
                    lastLeft = left
                }
                is SpaceTap -> {
                    val key = ime.layout.keys.first { it.code == KeyCodes.SPACE }
                    // The thumb that didn't type the last letter takes the space, on its own side of the bar.
                    val aim = key.bounds.left + key.bounds.width() * (if (lastLeft) 0.66f else 0.34f)
                    touch(key, aim + (profile.biasX * lean + s.dx) * mm, key.bounds.top + key.bounds.height() * profile.spaceAimY + (profile.biasY * 0.5f * lean + s.dy) * mm)
                }
                is PunctTap -> {
                    val key = ime.keyFor(s.key) ?: continue
                    touch(key, key.bounds.centerX() + (profile.biasX * lean + s.dx) * mm, key.bounds.centerY() + (profile.biasY * lean + s.dy) * mm)
                }
                is SymbolEntry -> ime.symbol(s.text)
                is EnterTap -> ime.enter()
            }
        }
        clock.advance(400)
    }

    private fun touch(aimed: Key, x: Float, y: Float) {
        taps++
        val hit = ime.tap(x.coerceIn(0f, SimIme.WIDTH - 1f), maxOf(0f, y))
        if (hit !== aimed) slips++
    }
}
