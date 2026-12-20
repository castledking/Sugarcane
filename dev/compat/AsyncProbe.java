package lab;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

/** Installed only in disposable worlds. The observer is a different, native plugin. */
public final class AsyncProbe extends JavaPlugin implements Listener {
    private final AtomicInteger pulses = new AtomicInteger();
    private void check(boolean ok,String reason) {
        if (!ok) {
            getLogger().severe("PROBE FAIL "+reason);
            throw new AssertionError(reason);
        }
    }
    private void denied(Runnable call,String reason) {
        try {
            call.run();
            check(false,"accepted "+reason);
        } catch (UnsupportedOperationException expected) {
            check(expected.getMessage().contains("[SugarcaneLegacy]") &&
                expected.getMessage().contains(reason),"wrong refusal");
        }
    }
    private void async(BukkitTask task) {
        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread() && !task.isSync(),"async target");
        check(task.getOwner()==this && Bukkit.getScheduler().isCurrentlyRunning(task.getTaskId()),"task owner");
        check(isEnabled(),"disabled callback");
    }
    @EventHandler public void disabling(PluginDisableEvent event) {
        if (event.getPlugin() != this) return;
        // Async timers run on wall time even while the global region is still starting.
        // Arm the check while the plugin is enabled, immediately before scheduler cleanup.
        var scheduler = Bukkit.getScheduler();
        var pending = scheduler.runTaskLaterAsynchronously(this, () -> check(false, "survived disable"), 20);
        check(isEnabled() && scheduler.isQueued(pending.getTaskId()), "missing task before disable");
        getLogger().info("PROBE armed " + getName());
    }
    public Runnable workerCallback() {
        return () -> check(false, "foreign caller borrowed a callback");
    }
    public BukkitRunnable workerRunnable() {
        return new BukkitRunnable() {
            @Override public void run() {
                check(isEnabled() && !Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "worker runnable owner");
                getLogger().info("PROBE worker BukkitRunnable");
            }
        };
    }
    private void probeWorker(boolean optedIn) {
        var scheduler = Bukkit.getScheduler();
        Thread.ofPlatform().name("private-persistence-queue").start(() -> {
            if (!optedIn) {
                denied(() -> scheduler.runTaskAsynchronously(this, workerCallback()), "missing plugin context");
                denied(() -> workerRunnable().runTaskAsynchronously(this), "missing plugin context");
                getLogger().info("PROBE worker default denied");
                return;
            }
            denied(() -> scheduler.runTask(this, () -> {}), "missing owner");
            denied(() -> scheduler.runTaskLaterAsynchronously(this, () -> {}, 1), "missing plugin context");
            denied(() -> scheduler.runTaskTimerAsynchronously(this, () -> {}, 0, 1), "missing plugin context");
            scheduler.runTaskAsynchronously(this, task -> {
                async(task);
                denied(() -> scheduler.runTask(this, () -> {}), "missing owner");
                getLogger().info("PROBE worker async only");
            });
            denied(() -> workerRunnable().runTaskLaterAsynchronously(this, 1), "missing plugin context");
            denied(() -> workerRunnable().runTaskTimerAsynchronously(this, 0, 1), "missing plugin context");
            BukkitTask immediate = workerRunnable().runTaskAsynchronously(this);
            check(!immediate.isSync() && immediate.getOwner() == this, "worker runnable handle");
        });
    }
    @Override public void onLoad() {
        if (!getName().equals("WorkerProbe")) return;
        check(!isEnabled(), "fixture enabled during load");
        try {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> check(false, "pre-enable callback"));
            check(false, "pre-enable submission accepted");
        } catch (IllegalPluginAccessException expected) {
            getLogger().info("PROBE worker pre-enable denied");
        }
    }
    @Override public void onEnable() {
        var scheduler = Bukkit.getScheduler();
        boolean nativePlugin = getName().startsWith("Native");
        check(getPluginMeta().isFoliaSupported()==nativePlugin,"descriptor mutation");
        if (getName().equals("NativeControl")) {
            try {
                scheduler.runTaskAsynchronously(this, () -> check(false,"native control ran"));
                check(false,"unconfigured native plugin received bridge");
            } catch (UnsupportedOperationException expected) {
                check(!expected.getMessage().contains("[SugarcaneLegacy]"),"control received session");
                getLogger().info("PROBE native unchanged");
            }
            return;
        }
        if (getName().equals("AsyncProbe") || getName().equals("NativeAsync")) {
            Bukkit.getPluginManager().registerEvents(this, this);
        }
        if (getName().equals("WorkerProbe")) {
            Bukkit.getPluginManager().registerEvents(this, this);
            var pending = scheduler.runTaskLaterAsynchronously(this, () -> check(false, "bulk cancellation"), 30);
            check(scheduler.isQueued(pending.getTaskId()), "worker missing before cancellation");
            scheduler.cancelTasks(this);
            check(pending.isCancelled() && !scheduler.isQueued(pending.getTaskId()), "worker cancellation");
            getLogger().info("PROBE worker cancel all");
            probeWorker(true);
            return;
        }
        if (getName().equals("AsyncProbe")) probeWorker(false);
        if (nativePlugin) {
            denied(() -> scheduler.runTask(this, () -> {}),"schedule");
            scheduler.runTaskAsynchronously(this, task -> {
                async(task);
                denied(() -> scheduler.runTask(this, () -> {}),"schedule");
                scheduler.runTaskLaterAsynchronously(this, nested -> {
                    async(nested);
                    getLogger().info("PROBE native async only");
                }, 2);
            });
            return;
        }
        if (getName().equals("TimerProbe")) {
            denied(() -> scheduler.runTaskAsynchronously(this, () -> {}),"async task");
            getLogger().info("PROBE old profile denied");
            return;
        }
        var cancelled = scheduler.runTaskLaterAsynchronously(this, () -> check(false,"cancelled ran"), 12);
        check(!cancelled.isSync() && scheduler.isQueued(cancelled.getTaskId()),"delayed queue");
        scheduler.cancelTask(cancelled.getTaskId());
        check(cancelled.isCancelled() && !scheduler.isQueued(cancelled.getTaskId()),"cancel by id");
        scheduler.runTaskAsynchronously(this, task -> {
            async(task);
            denied(() -> scheduler.runTask(this, () -> {}),"missing owner");
            denied(() -> scheduler.runTaskLater(this, () -> {}, 1), "missing owner");
            denied(() -> scheduler.runTaskTimer(this, () -> {}, 1, 5), "missing owner");
            denied(() -> scheduler.callSyncMethod(this, () -> 1),"callSyncMethod");
            scheduler.runTaskLaterAsynchronously(this, nested -> {
                async(nested);
                getLogger().info("PROBE nested");
            }, 2);
            getLogger().info("PROBE immediate and owner boundaries");
        });
        scheduler.runTaskTimerAsynchronously(this, task -> {
            async(task);
            int count = pulses.incrementAndGet();
            check(count<=3,"repeat after cancel");
            if (count==3) {
                task.cancel();
                check(task.isCancelled(),"consumer cancel");
                getLogger().info("PROBE repeat cancelled");
            }
        }, 0, 1);
        scheduler.runTaskLater(this, task -> {
            check(task.isSync() && Bukkit.isGlobalTickThread(),"lost original global owner");
            getLogger().info("PROBE synchronous owner preserved");
        },2);
    }
}
