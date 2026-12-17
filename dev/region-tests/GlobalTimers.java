package lab.timer;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Source adapter for audited, world-independent callbacks. Use one scope per plugin generation.
 * Registration and reload run on the global tick. Task IDs belong only to this adapter.
 * A BukkitTask handle can cancel its own timer. No registration in the server BukkitScheduler.
 */
final class GlobalTimers implements AutoCloseable {
    private final Plugin plugin;
    private final int generation;
    private final Map<Integer, Ticket> live = new ConcurrentHashMap<>();
    private static final AtomicInteger ids = new AtomicInteger();
    private volatile boolean closed;

    GlobalTimers(Plugin plugin, int generation) {
        this.plugin = plugin;
        this.generation = generation;
    }

    private UnsupportedOperationException denied(String operation, String target, String recovery) {
        String message = "plugin=" + plugin.getName() + " generation=" + generation
            + " op=" + operation + " target=" + target + " thread=" + Thread.currentThread().getName()
            + " next=" + recovery;
        plugin.getLogger().warning("TIMER_DENY " + message);
        return new UnsupportedOperationException(message);
    }

    private void ensure(boolean condition, String op, String target, String recovery) {
        if (!condition) throw denied(op, target, recovery);
    }

    private final class Ticket implements BukkitTask {
        final int id = ids.incrementAndGet();
        volatile ScheduledTask nativeTask;
        volatile boolean cancelled;
        @Override public int getTaskId() { return id; }
        @Override public Plugin getOwner() { return plugin; }
        @Override public boolean isSync() { return true; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public void cancel() {
            cancelled = true;
            live.remove(id, this);
            ScheduledTask task = nativeTask;
            if (task != null) task.cancel();
        }
        void bind(ScheduledTask task) {
            nativeTask = task;
            if (cancelled || closed) cancel();
        }
    }

    private void lifecycle(String op) {
        ensure(Bukkit.isGlobalTickThread(), op, "global", "register on the global tick");
        ensure(!closed && plugin.isEnabled(), op, "closed", "obtain the current generation");
    }

    BukkitTask runTaskLater(Plugin owner, Runnable callback, long delay) {
        return timer(owner, callback, delay, 0);
    }

    BukkitTask runTaskTimer(Plugin owner, Runnable callback, long delay, long period) {
        ensure(period > 0, "runTaskTimer", "period", "use positive period");
        return timer(owner, callback, delay, period);
    }

    private BukkitTask timer(Plugin owner, Runnable callback, long delay, long period) {
        lifecycle("timer");
        ensure(plugin == owner, "timer", "foreign plugin", "use the plugin's own scope");
        Ticket ticket = new Ticket();
        live.put(ticket.id, ticket);
        java.util.function.Consumer<ScheduledTask> body = task -> {
            if (closed || ticket.cancelled || !plugin.isEnabled()) { ticket.cancel(); return; }
            try {
                ensure(Bukkit.isGlobalTickThread(), "timer", "global", "refuse incorrect dispatch");
                callback.run();
            } catch (RuntimeException | Error failure) {
                ticket.cancel();
                throw failure;
            } finally {
                if (period == 0) live.remove(ticket.id, ticket);
            }
        };
        try {
            var global = Bukkit.getGlobalRegionScheduler();
            ticket.bind(period == 0
                ? global.runDelayed(plugin, body, Math.max(1, delay))
                : global.runAtFixedRate(plugin, body, Math.max(1, delay), period));
            return ticket;
        } catch (RuntimeException | Error failure) {
            ticket.cancel();
            throw failure;
        }
    }

    <T> Future<T> callSyncMethod(Plugin owner, Callable<T> ignored) {
        throw denied("callSyncMethod", "unknown", "declare a target and use a continuation");
    }

    @Override public void close() {
        ensure(!plugin.isEnabled() || Bukkit.isGlobalTickThread(), "close", "global", "close on global tick");
        closed = true;
        for (Ticket ticket : live.values()) ticket.cancel();
    }
}
