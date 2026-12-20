package lab;

import com.viaversion.viaversion.api.Via;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class ViaProbe extends JavaPlugin {
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(p)) return false;
        var via = Via.getAPI();
        int client = via.getPlayerProtocolVersion(p.getUniqueId()).getVersion();
        int server = via.getServerVersion().lowestSupportedProtocolVersion().getVersion();
        String message = "SCWIRE " + p.getName() + " " + args[0] + " " + client + " " + server;
        getLogger().info(message);
        p.sendMessage(message);
        return true;
    }
}
