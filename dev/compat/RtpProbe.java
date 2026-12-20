package lab;

import io.canvasmc.canvas.event.EntityTeleportAsyncEvent;
import java.util.concurrent.atomic.AtomicBoolean;
import me.SuperRonanCraft.BetterRTP.references.customEvents.RTP_TeleportPostEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/** Synthetic players only. Observe BetterRTP itself reporting success, after an independent veto. */
public final class RtpProbe extends JavaPlugin implements Listener {
    private final AtomicBoolean cancel = new AtomicBoolean(true);

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.rtp")) throw new IllegalStateException("Lab only");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler(ignoreCancelled = true)
    public void veto(EntityTeleportAsyncEvent event) {
        if (event.getEntity() instanceof Player player && player.getName().equals("FieldTest")
            && Math.abs(event.getTo().getX()) < 1100 && player.getLocation().getX() > 4000
            && this.cancel.compareAndSet(true, false)) {
            event.setCancelled(true);
            getLogger().info("RTP_VETO owner=" + Bukkit.isOwnedByCurrentRegion(player));
        }
    }

    @EventHandler
    public void post(RTP_TeleportPostEvent event) {
        Player player = event.getPlayer();
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Post event off owner");
        Location pos = player.getLocation();
        Block feet = pos.getBlock();
        Block head = feet.getRelative(0, 1, 0);
        Block floor = feet.getRelative(0, -1, 0);
        boolean clear = feet.isPassable() && !feet.isLiquid() && head.isPassable() && !head.isLiquid();
        boolean arrived = pos.getWorld().getName().equals("world") && pos.distanceSquared(event.getLocation()) < 0.01;
        getLogger().info("RTP_POST " + player.getName() + " arrived=" + arrived + " clear=" + clear
            + " solid=" + floor.getType().isSolid() + " floor=" + floor.getType());
    }
}
