package lab;

import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;

/** Independent inventory observations and a placeholder for the isolated 26.4.1 fixture. */
public final class DeluxeProbe extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.deluxe") || getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires the isolated menu fixture");
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (!new PlaceholderExpansion() {
            private final ConcurrentHashMap<String, Integer> cycles = new ConcurrentHashMap<>();
            public String getIdentifier() { return "lab"; }
            public String getAuthor() { return "Lab"; }
            public String getVersion() { return "1"; }
            public boolean persist() { return true; }
            public String onPlaceholderRequest(Player player, String key) {
                if (!key.equals("viewer") && !key.equals("cycle")) return null;
                if (!Bukkit.isOwnedByCurrentRegion(player)) getLogger().warning("PLACEHOLDER_OFF_OWNER " + player.getName());
                if (key.equals("cycle")) return cycles.merge(player.getName(), 1, Integer::sum).toString();
                return player.getName();
            }
        }.register()) throw new IllegalStateException("Missing lab placeholder");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Off-owner menu");
        var item = event.getInventory().getItem(4);
        getLogger().info("OPEN " + player.getName() + " " + (item == null ? "EMPTY"
            : item.getType().name() + " " + Base64.getEncoder().encodeToString(item.serializeAsBytes())));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        boolean empty = player.getItemOnCursor().isEmpty() && !player.getInventory().contains(Material.EMERALD)
            && !player.getInventory().contains(Material.DIAMOND) && !player.getInventory().contains(Material.CLOCK);
        getLogger().info("CLEAN " + player.getName() + " " + empty);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void clicked(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            var button = event.getView().getTopInventory().getItem(4);
            if (button != null) getLogger().info("VISIBLE " + player.getName() + " " + button.getType().name()
                + " " + Base64.getEncoder().encodeToString(button.serializeAsBytes()));
            getLogger().info("CLICK " + player.getName() + " " + event.getRawSlot() + " " + event.isCancelled());
        }
    }
}
