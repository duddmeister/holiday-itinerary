package android.os;

public final class SystemClock {
    public static long uptimeMillis() { return sim.SimClock.get().now(); }
    public static long elapsedRealtime() { return sim.SimClock.get().now(); }
}
