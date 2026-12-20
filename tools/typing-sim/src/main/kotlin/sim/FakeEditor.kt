package sim

import android.os.Bundle
import android.os.Handler
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo

/**
 * A text field as a keyboard sees it: the text, the selection and the composing region,
 * edited through [InputConnection] the way Android's own editors do it, with selection
 * updates reported back a little later, as they are on a phone.
 */
class FakeEditor(private val clock: SimClock = SimClock.get()) : InputConnection {
    val text = StringBuilder()
    var selStart = 0
        private set
    var selEnd = 0
        private set
    var compStart = -1
        private set
    var compEnd = -1
        private set

    /** Called with (selection start, selection end, composing start) some time after they change. */
    var onUpdate: ((Int, Int, Int) -> Unit)? = null
    /** How long after an edit its update arrives, in ms. */
    var updateDelay: () -> Long = { 12L }
    /** What enter does: null types a new line, else the action is recorded in [actions]. */
    val actions = ArrayList<Pair<Int, String>>()
    /** Some web pages end the composition after every letter. */
    var dropsComposing = false

    private var batch = 0
    private var changed = false
    private var reportPending = false
    private var lastReported = Triple(0, 0, -1)
    private val report = Runnable {
        reportPending = false
        val now = Triple(selStart, selEnd, compStart)
        if (now != lastReported) {
            lastReported = now
            onUpdate?.invoke(selStart, selEnd, compStart)
        }
    }

    fun reset(content: String = "") {
        text.setLength(0)
        text.append(content)
        selStart = text.length; selEnd = text.length
        compStart = -1; compEnd = -1
        clock.remove(report)
        reportPending = false
        lastReported = Triple(selStart, selEnd, -1)
        batch = 0
        changed = false
    }

    private fun touched() {
        if (batch > 0) { changed = true; return }
        if (dropsComposing && compStart >= 0) { compStart = -1; compEnd = -1 }
        if (!reportPending) {
            reportPending = true
            clock.post(report, updateDelay())
        }
    }

    private fun replace(from: Int, to: Int, with: CharSequence) {
        text.replace(from, to, with.toString())
    }

    /** The user moves the cursor themselves (a tap in the text). */
    fun userSelection(start: Int, end: Int) {
        selStart = start.coerceIn(0, text.length); selEnd = end.coerceIn(0, text.length)
        touched()
    }

    // ------------------------------------------------------------ reading

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = text.substring(maxOf(0, selStart - n), selStart)

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = text.substring(selEnd, minOf(text.length, selEnd + n))

    override fun getSelectedText(flags: Int): CharSequence? = if (selStart == selEnd) null else text.substring(selStart, selEnd)

    /** As TextUtils.getCapsMode. */
    override fun getCursorCapsMode(reqModes: Int): Int {
        val off = selStart
        var mode = 0
        if (reqModes and CAP_CHARACTERS != 0) mode = mode or CAP_CHARACTERS
        if (reqModes and (CAP_WORDS or CAP_SENTENCES) == 0) return mode
        var i = off
        while (i > 0) {
            val c = text[i - 1]
            if (c != '"' && c != '\'' && Character.getType(c) != Character.START_PUNCTUATION.toInt()) break
            i--
        }
        var j = i
        while (j > 0 && (text[j - 1] == ' ' || text[j - 1] == '\t')) j--
        if (j == 0 || text[j - 1] == '\n') return mode or CAP_WORDS
        if (reqModes and CAP_SENTENCES == 0) {
            if (i != j) mode = mode or CAP_WORDS
            return mode
        }
        if (i == j) return mode
        while (j > 0) {
            val c = text[j - 1]
            if (c != '"' && c != '\'' && Character.getType(c) != Character.END_PUNCTUATION.toInt()) break
            j--
        }
        if (j > 0) {
            val c = text[j - 1]
            if (c == '.' || c == '?' || c == '!') {
                if (c == '.') {
                    var k = j - 2
                    while (k >= 0) {
                        val d = text[k]
                        if (d == '.') return mode
                        if (!d.isLetter()) break
                        k--
                    }
                }
                return mode or CAP_SENTENCES
            }
        }
        return mode
    }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null

    // ------------------------------------------------------------ editing

    override fun setComposingText(t: CharSequence, newCursorPosition: Int): Boolean {
        val from = if (compStart >= 0) compStart else selStart
        val to = if (compStart >= 0) compEnd else selEnd
        replace(from, to, t)
        if (t.isEmpty()) { compStart = -1; compEnd = -1 } else { compStart = from; compEnd = from + t.length }
        selStart = from + t.length; selEnd = selStart
        touched()
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        val a = minOf(start, end).coerceIn(0, text.length)
        val b = maxOf(start, end).coerceIn(0, text.length)
        if (a == b) { compStart = -1; compEnd = -1 } else { compStart = a; compEnd = b }
        touched()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (compStart >= 0) { compStart = -1; compEnd = -1; touched() }
        return true
    }

    override fun commitText(t: CharSequence, newCursorPosition: Int): Boolean {
        val from = if (compStart >= 0) compStart else selStart
        val to = if (compStart >= 0) compEnd else selEnd
        replace(from, to, t)
        compStart = -1; compEnd = -1
        selStart = from + t.length; selEnd = selStart
        touched()
        return true
    }

    /** As BaseInputConnection: counted from outside the composing region, which stays. */
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        var a = selStart
        var b = selEnd
        if (compStart >= 0) { a = minOf(a, compStart); b = maxOf(b, compEnd) }
        var deleted = 0
        if (beforeLength > 0) {
            val start = maxOf(0, a - beforeLength)
            text.delete(start, a)
            deleted = a - start
        }
        if (afterLength > 0) {
            val from = b - deleted
            text.delete(from, minOf(text.length, from + afterLength))
        }
        selStart -= deleted; selEnd -= deleted
        if (compStart >= 0) { compStart -= deleted; compEnd -= deleted }
        touched()
        return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = deleteSurroundingText(beforeLength, afterLength)

    override fun setSelection(start: Int, end: Int): Boolean {
        selStart = minOf(start, end).coerceIn(0, text.length)
        selEnd = maxOf(start, end).coerceIn(0, text.length)
        touched()
        return true
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        actions.add(editorAction to text.toString())
        return true
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean = true

    /** A raw key press, as the service's sendDownUpKeyEvents sends it. */
    fun key(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                if (selStart != selEnd) commitText("", 1)
                else if (selStart > 0) { finishComposingText(); deleteSurroundingText(1, 0) }
            }
            KeyEvent.KEYCODE_ENTER -> commitText("\n", 1)
        }
    }

    override fun beginBatchEdit(): Boolean { batch++; return true }

    override fun endBatchEdit(): Boolean {
        if (batch > 0) batch--
        if (batch == 0 && changed) { changed = false; touched() }
        return batch > 0
    }

    // ------------------------------------------------------------ unused

    override fun commitCompletion(text: CompletionInfo?) = false
    override fun commitCorrection(correctionInfo: CorrectionInfo?) = false
    override fun performContextMenuAction(id: Int) = false
    override fun clearMetaKeyStates(states: Int) = false
    override fun reportFullscreenMode(enabled: Boolean) = false
    override fun performPrivateCommand(action: String?, data: Bundle?) = false
    override fun requestCursorUpdates(cursorUpdateMode: Int) = false
    override fun getHandler(): Handler? = null
    override fun closeConnection() = Unit
    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?) = false

    private companion object {
        const val CAP_CHARACTERS = 0x1000
        const val CAP_WORDS = 0x2000
        const val CAP_SENTENCES = 0x4000
    }
}
