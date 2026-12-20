package lab;

import com.alessiodp.parties.api.events.bukkit.BukkitPartiesEvent;
import com.alessiodp.parties.api.events.bukkit.party.BukkitPartiesPartyPreCreateEvent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class ServiceProbe extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        var perms = event.getPlayer().addAttachment(this);
        for (String node : new String[]{"accept", "info", "sendmessage"}) {
            perms.setPermission("parties.user." + node, true);
        }
    }

    @EventHandler public void onParty(BukkitPartiesEvent event) {
        boolean veto = event instanceof BukkitPartiesPartyPreCreateEvent create && "Vetoed".equals(create.getPartyName());
        if (veto) ((BukkitPartiesPartyPreCreateEvent) event).setCancelled(true);
        getLogger().info("SERVICE " + event.getClass().getSimpleName() + " veto=" + veto
                + " async=" + event.isAsynchronous() + " primary=" + Bukkit.isPrimaryThread()
                + " global=" + Bukkit.isGlobalTickThread());
    }
}
