package probe;

import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent native observer. Only used in the disposable compatibility lab. */
public final class Observer extends JavaPlugin {
    private void log(String s) { getLogger().info("LAB " + s); }

    @Override public void onEnable() {
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            var tag = Bukkit.getTag(Tag.REGISTRY_BLOCKS, NamespacedKey.minecraft("enderman_holdable"), Material.class);
            log("HOLDABLE " + tag.getValues().size());
            for (String name : new String[]{"tps-hud", "WorldEditHotKey", "no-enderman-grief", "LegacyProbe", "AsyncProbe"}) {
                var plugin = Bukkit.getPluginManager().getPlugin(name);
                if (plugin == null) continue;
                if (!plugin.isEnabled() || plugin.getPluginMeta().isFoliaSupported()) log("FAIL metadata " + name);
                log("ENABLED " + name);
            }
            try {
                Bukkit.getScheduler().runTask(this, () -> log("FAIL native"));
                log("FAIL native submission");
            } catch (UnsupportedOperationException expected) {
                log("NATIVE_DENIED");
            }
        }, 2);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        var probe = Bukkit.getPluginManager().getPlugin("LegacyProbe");
        var hud = Bukkit.getPluginManager().getPlugin("tps-hud");
        var async = Bukkit.getPluginManager().getPlugin("AsyncProbe");
        var scheduler = Bukkit.getScheduler();
        var pending = scheduler.getPendingTasks().stream().filter(t -> t.getOwner() == async).toList();
        if (pending.size() != 1 || pending.getFirst().isSync()) log("FAIL async task count");
        try {
            scheduler.runTaskAsynchronously(async, () -> log("FAIL foreign callback"));
            log("FAIL foreign submission");
        } catch (UnsupportedOperationException expected) {
            if (!expected.getMessage().contains("[SugarcaneLegacy]")) throw expected;
        }
        Bukkit.getPluginManager().disablePlugin(async);
        if (async.isEnabled() || pending.stream().anyMatch(t -> !t.isCancelled()
            || scheduler.isQueued(t.getTaskId()))) log("FAIL async disable");
        if (scheduler.getPendingTasks().stream().filter(t -> t.getOwner() == probe).count() != 1
            || scheduler.getPendingTasks().stream().filter(t -> t.getOwner() == hud).count() != 1) {
            log("FAIL outstanding player tasks");
        }
        try {
            scheduler.runTask(probe, () -> log("FAIL unbound"));
            log("FAIL unbound submission");
        } catch (UnsupportedOperationException expected) {
            if (!expected.getMessage().contains("owner=unknown")) throw expected;
            log("UNBOUND_DENIED");
        }
        Bukkit.getPluginManager().disablePlugin(probe);
        Bukkit.getPluginManager().disablePlugin(hud);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            if (probe.isEnabled() || hud.isEnabled() || scheduler.getPendingTasks().stream()
                .anyMatch(t -> t.getOwner() == probe || t.getOwner() == hud)) log("FAIL disable");
            log("DISABLED");
        }, 25);
        return true;
    }
}
