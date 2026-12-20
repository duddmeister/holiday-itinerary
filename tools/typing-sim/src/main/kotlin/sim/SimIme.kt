package sim

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.github.duddmeister.lumen.engine.CharFolding
import io.github.duddmeister.lumen.engine.KeyGeometry
import io.github.duddmeister.lumen.engine.SuggestionEngine
import io.github.duddmeister.lumen.ime.EditorContext
import io.github.duddmeister.lumen.ime.InputLogic
import io.github.duddmeister.lumen.keyboard.Key
import io.github.duddmeister.lumen.keyboard.KeyCodes
import io.github.duddmeister.lumen.keyboard.KeyboardLayout
import io.github.duddmeister.lumen.keyboard.KeyboardMode
import io.github.duddmeister.lumen.keyboard.LayoutOptions
import io.github.duddmeister.lumen.keyboard.Layouts

/** The kinds of field the simulator types into. */
enum class Field(val inputType: Int, val imeOptions: Int) {
    /** A message box: sentences get capitals, enter makes a new line. */
    MESSAGE(
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        EditorInfo.IME_FLAG_NO_ENTER_ACTION,
    ),
    /** A search box: no capitals, enter searches. */
    SEARCH(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH),
}

/**
 * The part of LumenIME that turns key taps into text, on the real layout: which key a touch
 * lands on, shift and automatic capitals, and what each key does. It mirrors LumenIME's own
 * code (onKeyTap, typeCharacter, the shift state), which needs a device to run.
 */
class SimIme(override val engine: SuggestionEngine?, val editor: FakeEditor) : InputLogic.Host {
    private enum class Shift { OFF, ONE_SHOT, AUTO, LOCKED }

    val logic = InputLogic(this)
    var layout: KeyboardLayout = build(Field.MESSAGE)
        private set
    private var geometry: KeyGeometry? = null
    private var context = EditorContext(null)
    private var shift = Shift.OFF
    private var shiftHeld = false
    private var typedWhileShiftHeld = false
    private var lastShiftTap = NEVER
    private var lastShiftFrom = Shift.OFF
    private var autoCapsSuppressed = false

    /** A word as it was typed, when a key ended it, with what the engine made of it. */
    class Commit(val typed: String, val result: io.github.duddmeister.lumen.engine.SuggestionResult, val context: String)
    /** Every word ended since [commits] was last cleared, when [recording]. */
    val commits = ArrayList<Commit>()
    var recording = false

    /**
     * Two words made one as a key ended the second ("belie e" to "believe"): the two as they
     * were typed, and the end of the text before and after.
     */
    class Join(val first: String, val second: String, val before: String, val after: String)
    /** Every such join since [joins] was last cleared, when [recording]. */
    val joins = ArrayList<Join>()

    /** Taps that landed on a key that leaves the letters (symbols page, emoji): the user comes straight back. */
    var strayModeTaps = 0
        private set

    val shifted: Boolean get() = shift != Shift.OFF

    private fun build(field: Field): KeyboardLayout {
        val l = Layouts.build(KeyboardMode.TEXT, LayoutOptions(emojiKey = field == Field.MESSAGE))
        l.layout(WIDTH, ROW_HEIGHT, SIDE_PADDING, 0f, GAP_X, GAP_Y)
        return l
    }

    fun start(field: Field, content: String = "") {
        editor.reset(content)
        editor.onUpdate = { start, end, candidates -> logic.onUpdateSelection(start, end, candidates) }
        val info = EditorInfo().apply {
            inputType = field.inputType
            imeOptions = field.imeOptions
            initialSelStart = content.length
            initialSelEnd = content.length
        }
        context = EditorContext(info)
        layout = build(field)
        geometry = null
        shift = Shift.OFF
        shiftHeld = false
        autoCapsSuppressed = false
        logic.start(context)
        logic.refreshPredictions(editor)
        updateShift()
    }

    fun finish() = logic.finish()

    // ------------------------------------------------------------ InputLogic.Host

    override val connection: InputConnection get() = editor

    override fun keyGeometry(): KeyGeometry? {
        geometry?.let { return it }
        val l = layout
        val centers = HashMap<Char, ArrayList<FloatArray>>()
        for (k in l.keys) {
            if (k.isLetter || k.code == '\''.code) {
                centers.getOrPut(CharFolding.fold(k.code.toChar())) { ArrayList(1) }.add(floatArrayOf(k.bounds.centerX(), k.bounds.centerY()))
            }
        }
        val space = l.keys.firstOrNull { it.code == KeyCodes.SPACE }?.bounds?.let { floatArrayOf(it.left, it.right, it.top) }
        return KeyGeometry(l.keyWidth, l.rowHeight, centers, space).also { geometry = it }
    }

    override fun sendKey(keyCode: Int) = editor.key(keyCode)

    override fun sendRawText(text: String) { editor.commitText(text, 1) }

    override fun onInputChanged() = updateShift()

    // ------------------------------------------------------------ shift (as LumenIME)

    private fun updateShift() {
        if (!shiftHeld && (shift == Shift.OFF || shift == Shift.AUTO)) {
            val autoCaps = !autoCapsSuppressed && logic.autoCapitalize()
            shift = if (autoCaps) Shift.AUTO else Shift.OFF
        }
    }

    private fun onShiftDown() {
        val now = SimClock.get().now()
        val from = shift
        val doubleTap = now - lastShiftTap < DOUBLE_TAP_MS && lastShiftFrom != Shift.LOCKED
        shift = when {
            from == Shift.LOCKED -> Shift.OFF
            doubleTap -> Shift.LOCKED
            from == Shift.OFF -> Shift.ONE_SHOT
            else -> {
                if (from == Shift.AUTO) autoCapsSuppressed = true
                Shift.OFF
            }
        }
        lastShiftFrom = from
        lastShiftTap = now
        shiftHeld = true
        typedWhileShiftHeld = false
        updateShift()
    }

    private fun onShiftUp() {
        shiftHeld = false
        if (typedWhileShiftHeld && shift == Shift.ONE_SHOT) shift = Shift.OFF
        typedWhileShiftHeld = false
        updateShift()
    }

    private fun consumeShift() {
        if (shiftHeld) typedWhileShiftHeld = true
        else if (shift == Shift.ONE_SHOT || shift == Shift.AUTO) shift = Shift.OFF
    }

    // ------------------------------------------------------------ keys (as LumenIME)

    /** A touch at ([x], [y]) on the keys, lifted where it landed. Returns the key it hit. */
    fun tap(x: Float, y: Float): Key? {
        val key = layout.keyAt(x, y) ?: return null
        if (key.code == KeyCodes.SHIFT) onShiftDown() else lastShiftTap = NEVER
        if (key.code == KeyCodes.SHIFT) { onShiftUp(); return key }
        autoCapsSuppressed = false
        if (recording && logic.composing.isNotEmpty && (key.code == KeyCodes.SPACE || key.code == KeyCodes.ENTER || (key.code > 0 && !key.isLetter))) note()
        watchingForJoins {
            when (key.code) {
                KeyCodes.DELETE -> logic.onDelete(false)
                KeyCodes.SPACE -> logic.onSpace(x, y)
                KeyCodes.ENTER -> logic.onEnter()
                KeyCodes.SYMBOLS, KeyCodes.SYMBOLS_MORE, KeyCodes.ALPHABET, KeyCodes.EMOJI -> strayModeTaps++
                KeyCodes.TEXT -> logic.onText(key.text ?: key.label)
                else -> typeCharacter(key.code, key.isLetter, x, y)
            }
        }
        return key
    }

    /** Runs [key], and notes it if it changed the text before the word being typed: only a join does. */
    private inline fun watchingForJoins(key: () -> Unit) {
        val text = editor.text
        val settled = if (recording && logic.composing.isNotEmpty) text.length - logic.composing.length else -1
        val was = if (settled >= 0) text.toString() else ""
        key()
        if (settled >= 0 && !text.startsWith(was.substring(0, settled))) {
            val typed = commits.takeLast(2).map { it.typed }
            joins.add(Join(typed.first(), typed.last(), was.takeLast(48), text.toString().takeLast(48)))
        }
    }

    /** Taps shift itself, as a typist reaching for a capital does. */
    fun tapShift() { onShiftDown(); onShiftUp() }

    private fun typeCharacter(code: Int, isLetter: Boolean, x: Float, y: Float) {
        val upper = isLetter && shift != Shift.OFF
        val text = String(Character.toChars(if (upper) Character.toUpperCase(code) else code))
        if (isLetter) consumeShift()
        logic.onCharacter(text, x, y)
    }

    private fun note() {
        commits.add(Commit(logic.composing.toString(), logic.result, editor.getTextBeforeCursor(40, 0).toString().dropLast(logic.composing.length)))
    }

    /** A character from a long-press panel, a flick, or the symbols page. */
    fun symbol(text: String, from: Key? = null) {
        autoCapsSuppressed = false
        if (recording && logic.composing.isNotEmpty && text != "'") note()
        watchingForJoins { logic.onCharacter(text, from?.bounds?.centerX() ?: Float.NaN, from?.bounds?.centerY() ?: Float.NaN) }
    }

    fun enter() {
        autoCapsSuppressed = false
        if (recording && logic.composing.isNotEmpty) note()
        watchingForJoins { logic.onEnter() }
    }

    fun keyFor(c: Char): Key? = layout.keys.firstOrNull { it.code == c.code }

    companion object {
        /** A 411 dp wide phone at 2.625 px per dp, with KeyboardView's own paddings and gaps. */
        const val DENSITY = 2.625f
        const val WIDTH = 1080
        const val ROW_HEIGHT = 54f * DENSITY
        const val SIDE_PADDING = 2f * DENSITY
        const val GAP_X = 3f * DENSITY
        const val GAP_Y = 6f * DENSITY
        /** Pixels per millimetre (a dp is 1/160 inch). */
        const val PX_PER_MM = DENSITY * 160f / 25.4f
        private const val DOUBLE_TAP_MS = 320L
        private const val NEVER = Long.MIN_VALUE / 2
        @Suppress("unused") private const val ENTER = KeyEvent.KEYCODE_ENTER
    }
}
