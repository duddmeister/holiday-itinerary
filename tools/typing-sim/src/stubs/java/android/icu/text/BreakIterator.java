package android.icu.text;

public class BreakIterator {
    public static final int DONE = -1;
    private final java.text.BreakIterator it;
    private BreakIterator(java.text.BreakIterator it) { this.it = it; }
    public static BreakIterator getCharacterInstance() { return new BreakIterator(java.text.BreakIterator.getCharacterInstance()); }
    public void setText(String text) { it.setText(text); }
    public int preceding(int offset) { return it.preceding(offset); }
}
