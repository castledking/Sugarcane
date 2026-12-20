package probe;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

/** Same owner-and-async contract as the 26.4 branch, without worker-thread admission. */
public final class AsyncProbe extends JavaPlugin {
    private final AtomicInteger pulses = new AtomicInteger();

    private void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private void checkAsync(BukkitTask task) {
        check(isEnabled() && !task.isSync() && task.getOwner() == this, "wrong handle");
        check(Bukkit.getScheduler().isCurrentlyRunning(task.getTaskId()), "not running");
        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "async on tick thread");
    }

    @Override public void onEnable() {
        var scheduler = Bukkit.getScheduler();
        Runnable forbidden = () -> getLogger().severe("LAB FAIL cancelled or off-owner callback");
        var byId = scheduler.runTaskLaterAsynchronously(this, forbidden, 200);
        scheduler.cancelTask(byId.getTaskId());
        check(byId.isCancelled() && !scheduler.isQueued(byId.getTaskId()), "cancel by id");
        var byPlugin = scheduler.runTaskTimerAsynchronously(this, forbidden, 200, 10);
        scheduler.cancelTasks(this);
        check(byPlugin.isCancelled() && !scheduler.isQueued(byPlugin.getTaskId()), "cancel by plugin");
        var delayed = scheduler.runTaskLaterAsynchronously(this, forbidden, 1200);
        check(scheduler.isQueued(delayed.getTaskId()), "disable fixture missing");
        scheduler.runTaskTimerAsynchronously(this, task -> {
            checkAsync(task);
            if (pulses.incrementAndGet() != 2) return;
            task.cancel();
            check(task.isCancelled() && !scheduler.isQueued(task.getTaskId()), "cancel from consumer");
            // A wall-clock callback has no implied owner, including the global region.
            try {
                scheduler.runTask(this, forbidden);
                throw new AssertionError("accepted sync work from async timer");
            } catch (UnsupportedOperationException expected) {
                check(expected.getMessage().contains("[SugarcaneLegacy]"), "wrong refusal");
            }
            new BukkitRunnable() {
                @Override public void run() {
                    check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "nested async on tick thread");
                    getLogger().info("LAB ASYNC_OK");
                }
            }.runTaskAsynchronously(this);
        }, 0, 1);
    }
}
