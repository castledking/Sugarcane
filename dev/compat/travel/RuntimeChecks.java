package lab;

import net.ess3.api.events.teleport.PreTeleportEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Isolated two-client fixture only. Never install on a real server. */
public final class RuntimeChecks extends JavaPlugin implements Listener {
    private volatile boolean denyNext;

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        event.getPlayer().setInvulnerable(true);
    }

    @EventHandler
    public void teleport(PreTeleportEvent event) {
        Player mover = event.getTeleportee().getBase();
        getLogger().info("CHECK MOVER " + mover.getName() + " owned=" + Bukkit.isOwnedByCurrentRegion(mover));
        if (denyNext) {
            denyNext = false;
            event.setCancelled(true);
            getLogger().info("CHECK CANCELLED");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player && args.length == 1) {
            var loc = player.getLocation();
            getLogger().info("CHECK POS " + args[0] + " " + player.getName() + " " + player.getWorld().getName()
                + " " + loc.getX() + " " + loc.getY() + " " + loc.getZ() + " alive=" + !player.isDead());
        } else if (sender == Bukkit.getConsoleSender()) {
            if (args.length == 1 && args[0].equals("deny")) denyNext = true;
            else getLogger().info("CHECK WORLDS " + Bukkit.getWorlds().stream()
                .map(world -> world.getName() + "=" + world.getWorldType()).toList());
        }
        return true;
    }
}
