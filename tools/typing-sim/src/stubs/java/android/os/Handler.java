package android.os;

public class Handler {
    public Handler() {}
    public Handler(Looper looper) {}
    public final boolean post(Runnable r) { sim.SimClock.get().post(r, 0); return true; }
    public final boolean postDelayed(Runnable r, long delayMillis) { sim.SimClock.get().post(r, delayMillis); return true; }
    public final void removeCallbacks(Runnable r) { sim.SimClock.get().remove(r); }
}
