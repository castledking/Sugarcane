package codes.castled.sugarcarpet.core;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** A color is shared by all worlds and region workers. Reset and insert are atomic. */
public final class Counter {
    private final Map<String, Long> counts = new TreeMap<>();
    private long started;
    private long total;

    public synchronized void record(String item, int amount, long now) {
        if (amount < 1) throw new IllegalArgumentException("Amount must be positive");
        if (total == 0) started = now;
        counts.merge(item, (long) amount, Long::sum);
        total += amount;
    }

    public synchronized void reset() {
        counts.clear();
        total = 0;
    }

    public synchronized Reading read(long now) {
        long elapsed = Math.max(TimeUnit.SECONDS.toNanos(1), now - started);
        return new Reading(total, total * (double) TimeUnit.HOURS.toNanos(1) / elapsed, Map.copyOf(counts));
    }

    public record Reading(long total, double hourly, Map<String, Long> items) {}
}
