package lab;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Observe one real API teleport without changing or cancelling the event. */
public final class TransferCheck extends JavaPlugin implements Listener {
    private final int target = Boolean.getBoolean("lab.restart") ? 16384 : 8192;
    private int vetoes;

    @Override public void onEnable() {
        if (!Boolean.getBoolean("lab.teleport") || !Bukkit.hasWhitelist() || Bukkit.getOnlineMode()) {
            throw new IllegalStateException("Use the isolated probe");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void veto(PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getTo().getBlockX() != target) return;
        if (Bukkit.isOwnedByCurrentRegion(event.getPlayer()) && !Bukkit.isOwnedByCurrentRegion(event.getTo())) ++vetoes;
    }

    @EventHandler public void login(PlayerJoinEvent event) {
        var player = event.getPlayer();
        player.getScheduler().runDelayed(this, t -> {
            var to = new Location(player.getWorld(), target + .5, -60, .5);
            player.teleportAsync(to).whenComplete((ok, ex) ->
                player.getScheduler().runDelayed(this, u -> {
                    boolean arrived = player.getLocation().distanceSquared(to) < .1;
                    getLogger().info("PROBE transfer outcome=" + ok + " arrived=" + arrived + " vetoes=" + vetoes
                        + " exception=" + (ex != null));
                }, null, 4)
            );
        }, null, 35);
    }
}
