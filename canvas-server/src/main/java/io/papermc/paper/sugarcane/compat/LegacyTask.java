package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** A Bukkit handle backed by exactly one native task. Never hold a lock while invoking plugin code. */
final class LegacyTask implements BukkitTask {
    final LegacyCompat.Session session;
    private final int id;
    private final Owner owner;
    /** Who started this background work. Only a scheduling address for its results, never proof of ownership. */
    final Owner origin;
    private final Object callback;
    private final long period;
    private volatile ScheduledTask delegate;
    private volatile boolean cancelled;
    private volatile boolean running;

    LegacyTask(int id, LegacyCompat.Session session, Owner owner, Owner origin, Object callback, long period) {
        this.id = id;
        this.session = session;
        this.owner = owner;
        this.origin = origin;
        this.callback = callback;
        this.period = period;
    }

    @Override public int getTaskId() { return this.id; }
    @Override public Plugin getOwner() { return this.session.plugin; }
    @Override public boolean isSync() { return this.owner != Owner.Async.INSTANCE; }
    @Override public boolean isCancelled() { return this.cancelled; }

    boolean repeats(Class<?> type, long ticks) {
        return this.callback.getClass() == type && this.period == ticks && this.running;
    }

    boolean running() { return this.running; }
    boolean queued() { return !this.cancelled && (!this.running || this.period > 0); }

    void submit(long delay) {
        try {
            this.delegate = this.owner.submit(getOwner(), this::run, this::retire, delay, this.period);
            // Retirement, disable or cancellation can race publication of the native handle.
            if (this.delegate == null) retire();
            else if (this.cancelled) this.delegate.cancel();
        } catch (RuntimeException | Error ex) {
            retire();
            throw ex;
        }
    }

    @Override
    public void cancel() {
        retire();
        ScheduledTask task = this.delegate;
        if (task != null) task.cancel();
    }

    // May run inside EntityScheduler's removal path. No plugin, scheduler or world calls here.
    private void retire() {
        this.cancelled = true;
        LegacyCompat.remove(this);
    }

    private void run(ScheduledTask task) {
        this.running = true;
        try {
            if (this.cancelled || !this.session.live()) {
                cancel();
                return;
            }
            if (!this.owner.current()) {
                throw LegacyCompat.denied(this.session, "task #" + this.id, this.owner, "owner check failed");
            }
            if (this.owner instanceof Owner.At at && !at.world().isChunkLoaded(at.x(), at.z())) {
                cancel();
                return;
            }
            LegacyCompat.invoke(this, isSync() ? this.owner : null, this::invoke);
        } catch (RuntimeException | Error ex) {
            cancel();
            throw ex;
        } finally {
            if (this.period <= 0) LegacyCompat.remove(this);
            this.running = false;
        }
    }

    @SuppressWarnings("unchecked")
    private void invoke() {
        if (this.callback instanceof Runnable runnable) runnable.run();
        else ((Consumer<? super BukkitTask>) this.callback).accept(this);
    }
}
