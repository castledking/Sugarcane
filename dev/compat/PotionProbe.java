package lab;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Exercise one veto per player. All other interactions use normal survival rules. */
public final class PotionProbe extends JavaPlugin implements Listener {
    private final Set<UUID> vetoed = ConcurrentHashMap.newKeySet();

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private String checked(Player player) {
        if (!Bukkit.isOwnedByCurrentRegion(player) || player.isOp() || player.getGameMode() != GameMode.SURVIVAL) {
            throw new IllegalStateException("Expected non-op survival player on the owning region");
        }
        return player.getName();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void launch(PlayerLaunchProjectileEvent event) {
        Player player = event.getPlayer();
        String name = checked(player);
        Material item = event.getItemStack().getType();
        boolean cancel = item == Material.SPLASH_POTION && vetoed.add(player.getUniqueId());
        if (cancel) event.setCancelled(true);
        getLogger().info(name + (cancel ? " veto " : " launch ") + item + " id=" + event.getProjectile().getEntityId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void consume(PlayerItemConsumeEvent event) {
        getLogger().info(checked(event.getPlayer()) + " consume " + event.getItem().getType());
    }
}
