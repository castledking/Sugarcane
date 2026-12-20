package lab;

import com.github.sirblobman.combatlogx.api.ICombatLogX;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class HookProbe extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        event.getPlayer().addAttachment(this, "placeholderapi.parse", true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(player)) {
            return false;
        }
        var combat = ((ICombatLogX) Bukkit.getPluginManager().getPlugin("CombatLogX")).getCombatManager();
        switch (args[0]) {
            case "stone", "dirt" -> {
                var block = player.getLocation().add(1, 0, 0).getBlock();
                if (!Bukkit.isOwnedByCurrentRegion(block)) throw new IllegalStateException("Unowned target");
                block.setType(args[0].equals("stone") ? Material.STONE : Material.DIRT, false);
                boolean success = player.breakBlock(block);
                getLogger().info("BREAK " + player.getName() + " " + args[0] + " result=" + success + " after=" + block.getType());
            }
            case "strike" -> {
                var target = Bukkit.getPlayerExact("RidgeTest");
                if (target == null || !Bukkit.isOwnedByCurrentRegion(target) || target == player
                        || player.getLocation().distanceSquared(target.getLocation()) > 9) {
                    throw new IllegalStateException("Expected a nearby owned opponent");
                }
                double before = target.getHealth();
                target.damage(1.0, player);
                getLogger().info("STRIKE " + player.getName() + " damage=" + (before - target.getHealth()));
            }
            case "before", "after", "expired" ->
                getLogger().info("TAG " + args[0] + " " + player.getName() + "=" + combat.isInCombat(player));
            default -> { return false; }
        }
        return true;
    }
}
