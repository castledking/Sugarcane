package lab;

import com.github.sirblobman.combatlogx.api.ICombatLogX;
import com.github.sirblobman.combatlogx.api.event.PlayerPunishEvent;
import com.github.sirblobman.combatlogx.api.event.PlayerTagEvent;
import com.github.sirblobman.combatlogx.api.event.PlayerUntagEvent;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class LogoutProbe extends JavaPlugin implements Listener {
    private ICombatLogX clx;
    // Expiry is announced globally. Remember identity on tag so the global
    // listener can log who expired without reading any live player state.
    private final Map<Player, String> tags = Collections.synchronizedMap(new IdentityHashMap<>());

    @Override public void onEnable() {
        clx = (ICombatLogX) Bukkit.getPluginManager().getPlugin("CombatLogX");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private String owned(Player player) {
        if (!Bukkit.isOwnedByCurrentRegion(player))
            throw new IllegalStateException("Observed player off the owning region");
        return player.getName();
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        owned(player);
        player.addAttachment(this, "combatlogx.command.combat-timer", true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hit(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player victim && event.getDamager() instanceof Player attacker) {
            getLogger().info("HIT " + owned(attacker) + " " + owned(victim) + " " + event.getFinalDamage());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void tag(PlayerTagEvent event) {
        String name = owned(event.getPlayer());
        tags.put(event.getPlayer(), name);
        getLogger().info("TAG " + name + " " + event.getTagReason());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void untag(PlayerUntagEvent event) {
        boolean global = Bukkit.isGlobalTickThread();
        if (!global) owned(event.getPlayer());
        getLogger().info("UNTAG " + tags.remove(event.getPlayer()) + " " + event.getUntagReason() + " global=" + global);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void punish(PlayerPunishEvent event) {
        getLogger().info("PUNISH " + owned(event.getPlayer()) + " " + event.getPunishReason());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(PlayerDeathEvent event) {
        getLogger().info("DEATH " + owned(event.getEntity()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        getLogger().info("QUIT " + owned(player) + " dead=" + player.isDead());
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;
        String name = owned(player);
        getLogger().info("STATE " + name + " " + args[0]
                + " combat=" + clx.getCombatManager().isInCombat(player)
                + " count=" + clx.getPunishManager().getPunishmentCount(player)
                + " dead=" + player.isDead() + " op=" + player.isOp());
        if (args[0].equals("expired")) {
            getLogger().info("HANDLER " + clx.getMultiVersionHandler().getEntityHandler().getClass().getSimpleName());
        }
        return true;
    }
}
