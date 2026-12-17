package lab.timer;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

// This fixture opts in explicitly. It never accesses world or entity state.
public final class LegacyPulse extends JavaPlugin {
    private int generation;
    private final AtomicInteger ticks = new AtomicInteger();
    private BukkitTask repeating;
    private GlobalTimers timers;

    @Override public void onEnable() {
        getConfig().set("period", 1);
        Bukkit.getGlobalRegionScheduler().run(this, task -> {
            try {
                Bukkit.getScheduler().runTask(this, () -> getLogger().severe("PULSE_STALE native"));
                throw new AssertionError("An unknown Bukkit timer bypassed Folia");
            } catch (UnsupportedOperationException expected) {
                getLogger().info("PULSE_NATIVE_DENIED");
            }
            start();
        });
    }

    private void start() {
        int epoch = ++generation;
        long period = getConfig().getLong("period");
        if (period != epoch) throw new AssertionError("Wrong timer period after config reload");
        timers = new GlobalTimers(this, epoch);
        if (epoch == 1) {
            try {
                timers.callSyncMethod(this, () -> 123);
                throw new AssertionError("Missing target was accepted");
            } catch (UnsupportedOperationException expected) {
                if (!expected.getMessage().contains("target=unknown")) throw expected;
            }
        }
        repeating = timers.runTaskTimer(this, () -> {
            if (epoch != generation || !isEnabled()) getLogger().severe("PULSE_STALE " + epoch);
            ticks.incrementAndGet();
        }, 0L, period);
        timers.runTaskLater(this, () -> getLogger().severe("PULSE_STALE cancelled"), 3).cancel();
        timers.runTaskLater(this, () -> getLogger().severe("PULSE_STALE delayed"), 30);
        timers.runTaskLater(this, () -> {
            if (epoch == 1) {
                timers.close();
                if (ticks.get() == 0) throw new AssertionError("No first-generation tick");
                if (!repeating.isCancelled()) throw new AssertionError("Old timer survived rotation");
                // Reload the tiny bundled fixture, not a server or plugin classloader reload.
                getConfig().set("period", 2);
                saveConfig();
                reloadConfig();
                getLogger().info("PULSE_ROTATED period=" + getConfig().getLong("period") + " ticks=" + ticks.getAndSet(0));
                start();
            } else {
                Bukkit.getPluginManager().disablePlugin(this);
            }
        }, 4);
    }

    @Override public void onDisable() {
        if (repeating == null) return;
        timers.close();
        if (generation == 2 && ticks.get() > 0 && repeating.isCancelled()) {
            getLogger().info("PULSE_DISABLED ticks=" + ticks.get());
        }
    }
}
