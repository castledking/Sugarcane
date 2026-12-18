package lab;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

public final class AsyncObserver extends JavaPlugin {
    @Override public void onEnable() {
        var plugin = Bukkit.getPluginManager().getPlugin("AsyncProbe");
        var worker = Bukkit.getPluginManager().getPlugin("WorkerProbe");
        if (worker==null || !worker.isEnabled()) throw new AssertionError("missing worker");
        Thread.ofPlatform().start(() -> {
            try {
                var wrapper = (BukkitRunnable) worker.getClass().getMethod("workerRunnable").invoke(worker);
                try {
                    wrapper.runTaskAsynchronously(worker);
                    throw new AssertionError("borrowed BukkitRunnable accepted");
                } catch (UnsupportedOperationException expected) {
                    if (!expected.getMessage().contains("missing plugin context")) throw expected;
                    getLogger().info("PROBE worker foreign wrapper denied");
                }
                Runnable borrowed = (Runnable) worker.getClass().getMethod("workerCallback").invoke(worker);
                Bukkit.getScheduler().runTaskAsynchronously(worker, borrowed);
                throw new AssertionError("borrowed callback accepted");
            } catch (UnsupportedOperationException expected) {
                if (!expected.getMessage().contains("missing plugin context")) throw expected;
                getLogger().info("PROBE worker foreign caller denied");
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        });
        var nativePlugin = Bukkit.getPluginManager().getPlugin("NativeAsync");
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            if (plugin==null || !plugin.isEnabled()) throw new AssertionError("missing probe");
            try {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {});
                throw new AssertionError("foreign work accepted");
            } catch (UnsupportedOperationException expected) {
                if (!expected.getMessage().contains("SugarcaneLegacy")) throw expected;
                getLogger().info("PROBE foreign denied");
            }
            Bukkit.getPluginManager().disablePlugin(worker);
            Bukkit.getPluginManager().disablePlugin(plugin);
            if (nativePlugin==null || !nativePlugin.isEnabled()) throw new AssertionError("missing native probe");
            Bukkit.getPluginManager().disablePlugin(nativePlugin);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, end -> {
                if (worker.isEnabled() || plugin.isEnabled() || nativePlugin.isEnabled() || Bukkit.getScheduler().getPendingTasks().stream()
                    .anyMatch(pending -> pending.getOwner()==worker || pending.getOwner()==plugin || pending.getOwner()==nativePlugin))
                    throw new AssertionError("leaked callback");
                getLogger().info("PROBE disable cleanup");
            },50);
        },25);
    }
}
