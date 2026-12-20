package lab;

import ac.grim.grimac.api.GrimAPIProvider;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Verify Grim's live player registry, not the accuracy of any anti-cheat check. */
public final class GrimProbe extends JavaPlugin {
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(p) || p.isOp()) return false;
        var user = GrimAPIProvider.get().getGrimUser(p.getUniqueId());
        if (user == null || !p.getUniqueId().equals(user.getUniqueId()) || !p.getName().equals(user.getName())
                || !p.getWorld().getUID().equals(user.getWorldUID()) || user.getChecks().isEmpty()) {
            throw new IllegalStateException("Grim registry missing player, world or checks");
        }
        String message = "SCWIRE " + p.getName() + " " + args[0] + " registered";
        getLogger().info(message);
        p.sendMessage(message);
        return true;
    }
}
