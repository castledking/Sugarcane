package lab;

import java.util.concurrent.atomic.LongAdder;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Many listeners that do what most plugins do when a player moves: nothing until the player is in another block, and then a
 * look at the block below. With and without "folia-supported", to see what the server itself does for each of them.
 */
public final class MoveListeners extends JavaPlugin {
    private static final LongAdder CALLS = new LongAdder(), BLOCKS = new LongAdder();

    @Override
    public void onEnable() {
        int count = Integer.getInteger("crowd.listeners");
        for (int i = 0; i < count; i++) this.getServer().getPluginManager().registerEvents(new Mover(), this);
        System.out.println(count + " listeners for moves");
    }

    @Override
    public void onDisable() {
        System.out.println("Listeners were called " + CALLS + " times, " + BLOCKS + " times for another block");
    }

    public static final class Mover implements Listener {
        @EventHandler(ignoreCancelled = true)
        public void onMove(PlayerMoveEvent event) {
            CALLS.increment();
            Location from = event.getFrom(), to = event.getTo();
            if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
            if (to.getWorld().getBlockAt(to.getBlockX(), to.getBlockY() - 1, to.getBlockZ()).getType() != Material.AIR) BLOCKS.increment();
        }
    }
}
