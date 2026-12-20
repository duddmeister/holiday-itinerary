package sim

import io.github.duddmeister.lumen.engine.UserHistory
import io.github.duddmeister.lumen.keyboard.KeyCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keyboard end to end: taps on the real layout, through InputLogic and the engine,
 * into a text field. For what the engine's own tests can't see: edits to text already
 * written (a word cut in two by the space bar, put back together).
 */
class KeyboardTest {
    /**
     * Types [script] on a new keyboard and returns the text. Each character is tapped
     * squarely on its key; "_x" is a tap on the space bar just under the key of letter x,
     * as a thumb reaching for x lands (or a space that happened to land there); "<" is
     * backspace. The text field reports each change back after [reportDelay] ms: longer
     * than the 400 ms between taps, and the keyboard is working from its own count of
     * where the cursor is.
     */
    private fun type(script: String, history: UserHistory = UserHistory(), learn: Boolean = true, reportDelay: Long = 12): String {
        val clock = SimClock.get()
        clock.reset()
        val ime = SimIme(assets.engine(history), FakeEditor())
        ime.editor.updateDelay = { reportDelay }
        ime.logic.settings.learn = learn
        ime.start(Field.MESSAGE)
        val space = ime.layout.keys.first { it.code == KeyCodes.SPACE }.bounds
        val delete = ime.layout.keys.first { it.code == KeyCodes.DELETE }.bounds
        var i = 0
        while (i < script.length) {
            val c = script[i++]
            // Slower than a double tap of the space bar, which makes a full stop.
            clock.advance(400)
            when (c) {
                ' ' -> ime.tap(space.left + space.width() * 0.4f, space.centerY())
                '_' -> ime.tap(ime.keyFor(script[i++])!!.bounds.centerX(), space.top + space.height() * 0.1f)
                '<' -> ime.tap(delete.centerX(), delete.centerY())
                else -> {
                    val key = ime.keyFor(c)
                    if (key != null) ime.tap(key.bounds.centerX(), key.bounds.centerY()) else ime.symbol(c.toString())
                }
            }
        }
        clock.advance(400)
        ime.finish()
        clock.advance(500)
        return ime.editor.text.toString()
    }

    @Test
    fun putsAWordCutInTwoByTheSpaceBarBackTogether() {
        assertEquals("I believe you", type("i belie_ve you"))
        assertEquals("I have to go", type("i ha_ve to go"))
    }

    @Test
    fun aSecondRepairLeavesTheWordsBeforeAlone() {
        // "you e" is read as "you've"; what follows must not take "you" away with it.
        val text = type("have you_ve_ver.")
        assertTrue(text, text.startsWith("Have you"))
    }

    @Test
    fun backspaceTakesAJoinedWordApartAgain() {
        assertEquals("I belie e", type("i belie_ve <"))
        // Typed on, the two stay as they were typed.
        assertEquals("I belie e ok", type("i belie_ve < ok"))
    }

    @Test
    fun twoWordsKeptApartStayApart() {
        // Taken apart once and kept, they are not made one again: with learning, and without.
        for (learn in listOf(true, false)) {
            assertEquals("I belie e. I belie e ", type("i belie_ve <. i belie_ve ", learn = learn))
        }
        // Changed after the undo, the join was not what was wrong: it may come back.
        assertEquals("I belie. I believe ", type("i belie_ve <<<. i belie_ve "))
    }

    @Test
    fun leavesLettersTypedAsWordsAlone() {
        assertEquals("Where r u working now", type("where r u working now"))
        assertEquals("Ok c u later", type("ok c u later"))
        assertEquals("Wow v v impressed", type("wow v v impressed"))
    }

    @Test
    fun worksWhenTheTextFieldIsSlowToReportBack() {
        for (delay in listOf(150L, 900L, 2500L)) {
            assertEquals("$delay ms", "I believe you", type("i belie_ve you", reportDelay = delay))
            assertEquals("$delay ms", "I belie e ok", type("i belie_ve < ok", reportDelay = delay))
            assertEquals("$delay ms", "I belie e. I belie e ", type("i belie_ve <. i belie_ve ", reportDelay = delay))
            assertEquals("$delay ms", "Where r u working now", type("where r u working now", reportDelay = delay))
        }
    }

    @Test
    fun probe() {
        for (s in System.getProperty("sim.probe", "").split(';').filter { it.isNotEmpty() }) println("PROBE [$s] -> [${type(s)}]")
    }

    companion object {
        private val assets by lazy { Assets("en_GB") }
    }
}
