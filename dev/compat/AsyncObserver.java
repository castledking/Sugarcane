package lab;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class AsyncObserver extends JavaPlugin {
    @Override public void onEnable() {
        var plugin = Bukkit.getPluginManager().getPlugin("AsyncProbe");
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
            Bukkit.getPluginManager().disablePlugin(plugin);
            if (nativePlugin==null || !nativePlugin.isEnabled()) throw new AssertionError("missing native probe");
            Bukkit.getPluginManager().disablePlugin(nativePlugin);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, end -> {
                if (plugin.isEnabled() || nativePlugin.isEnabled() || Bukkit.getScheduler().getPendingTasks().stream()
                    .anyMatch(pending -> pending.getOwner()==plugin || pending.getOwner()==nativePlugin))
                    throw new AssertionError("leaked callback");
                getLogger().info("PROBE disable cleanup");
            },50);
        },25);
    }
}
