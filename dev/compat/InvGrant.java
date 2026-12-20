package lab;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import java.util.concurrent.ConcurrentHashMap;

public final class InvGrant extends JavaPlugin implements Listener {
    private final ConcurrentHashMap<String, Player> players = new ConcurrentHashMap<>();
    private void owners(String event) {
        var actor = players.get("FieldTest");
        var subject = players.get("RidgeTest");
        if (!Bukkit.isOwnedByCurrentRegion(actor) || !Bukkit.isOwnedByCurrentRegion(subject)) {
            throw new IllegalStateException("Expected both players on the current region");
        }
        getLogger().info("OWNERS " + event + " FieldTest RidgeTest true true");
    }
    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (event.getMessage().startsWith("/openinv ")) owners("COMMAND " + event.getPlayer().getName());
    }
    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onClick(InventoryClickEvent event) {
        owners("CLICK " + event.getWhoClicked().getName() + " " + event.getRawSlot());
    }
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this,this);
    }
    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player player=event.getPlayer();
        players.put(player.getName(), player);
        if (player.isOp() || !Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException();
        if (player.getName().equals("FieldTest")) {
            var grant=player.addAttachment(this);
            grant.setPermission("openinv.inventory.open.other", true);
            grant.setPermission("openinv.inventory.edit.other", true);
            grant.setPermission("openinv.access.online", true);
        }
        getLogger().info("GRANT owner "+player.getName()+" "+
            player.hasPermission("openinv.inventory.open.other")+" "+
            player.hasPermission("openinv.inventory.edit.other")+" "+
            player.hasPermission("openinv.access.online"));
    }
}
