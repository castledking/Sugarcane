package lab;

import com.sk89q.worldguard.bukkit.util.report.ServerReport;
import fr.xephi.authme.api.v3.AuthMeApi;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class AuthProbe extends JavaPlugin {
    @Override public void onEnable() {
        Bukkit.getGlobalRegionScheduler().run(this, task -> {
            for (String line : new ServerReport().toString().split("\\R")) {
                if (line.contains("BungeeCord support?") || line.contains("Velocity support?")) {
                    getLogger().info("REPORT " + line.trim());
                }
            }
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !Bukkit.isOwnedByCurrentRegion(player)) return false;
        boolean authenticated = AuthMeApi.getInstance().isAuthenticated(player);
        getLogger().info("ACCESS " + player.getName() + " authenticated=" + authenticated);
        player.sendMessage("Probe-access-" + player.getName() + "-" + authenticated);
        return true;
    }
}
