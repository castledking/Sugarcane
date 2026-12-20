package lab;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class CoinPermissions extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        if (!Boolean.getBoolean("sugarcane.coinProbe") || Bukkit.getOnlineMode() || Bukkit.getPort() != 25566)
            throw new IllegalStateException("Disposable test instance required");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void grant(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!player.getName().equals("FieldTest") && !player.getName().equals("RidgeTest")) return;
        if (!Bukkit.isOwnedByCurrentRegion(player) || player.isOp()) throw new IllegalStateException("Bad test player");
        var perm = player.addAttachment(this);
        for (var action : new String[]{"balance", "send"}) {
            String node = "coinsengine.command.currency." + action;
            perm.setPermission(node, true);
            if (!player.hasPermission(node)) throw new IllegalStateException("Failed to grant " + node);
        }
        if (player.hasPermission("coinsengine.command.currency.add")) throw new IllegalStateException("Admin permission");
        getLogger().info("Granted balance and send to " + player.getName());
    }
}
