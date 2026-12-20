package sim;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** The simulated device's clock and message loop, one per thread. */
public final class SimClock {
    private static final ThreadLocal<SimClock> CURRENT = ThreadLocal.withInitial(SimClock::new);

    public static SimClock get() { return CURRENT.get(); }

    private static final class Task {
        final long at; final long order; final Runnable run;
        Task(long at, long order, Runnable run) { this.at = at; this.order = order; this.run = run; }
    }

    private long now = 1_000_000L;
    private long order;
    private final List<Task> tasks = new ArrayList<>();

    public long now() { return now; }

    public void post(Runnable r, long delay) { tasks.add(new Task(now + Math.max(0, delay), order++, r)); }

    public void remove(Runnable r) { tasks.removeIf(t -> t.run == r); }

    /** Moves time on by [ms], running what falls due on the way, in order. */
    public void advance(long ms) {
        long end = now + ms;
        while (true) {
            Task next = tasks.stream().filter(t -> t.at <= end).min(Comparator.<Task>comparingLong(t -> t.at).thenComparingLong(t -> t.order)).orElse(null);
            if (next == null) break;
            tasks.remove(next);
            now = Math.max(now, next.at);
            next.run.run();
        }
        now = end;
    }

    public void reset() { tasks.clear(); }
}
