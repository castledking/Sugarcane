package lab;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.Field;
import java.util.Map;
import me.ryanhamshire.GriefPrevention.GriefPrevention;
import me.ryanhamshire.GriefPrevention.events.AccrueClaimBlocksEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class AccrualProbe extends JavaPlugin implements Listener {
    private volatile int round;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void grant(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Wrong join owner");
        if (player.getName().equals("FieldTest")) {
            var grant = player.addAttachment(this);
            for (String key : new String[]{"increment.faster","increment.fastest","maxcap.more","maxcap.most"}) {
                grant.setPermission("griefprevention.accruals." + key, true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void cancelLast(AccrueClaimBlocksEvent event) {
        if (round == 3) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void observe(AccrueClaimBlocksEvent event) {
        Player player = event.getPlayer();
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Wrong award owner");
        getLogger().info("AWARD " + player.getName() + " " + event.getBlocksToAccrue()
                + " idle=" + event.isIdle() + " cancelled=" + event.isCancelled());
    }

    private static Object field(Class<?> cls, Object target, String name) throws ReflectiveOperationException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    // Invoke the actual registered global parent early, preserving its frame and all child scheduling.
    private static void pulse() throws ReflectiveOperationException {
        if (!Bukkit.isGlobalTickThread()) throw new IllegalStateException("Missing global owner");
        Class<?> compat = Class.forName("io.papermc.paper.sugarcane.compat.LegacyCompat");
        var tasks = (Map<?, ?>) field(compat, null, "TASKS");
        int hits = 0;
        for (Object t : tasks.values()) {
            Object callback = field(t.getClass(), t, "callback");
            if (!callback.getClass().getName().equals("me.ryanhamshire.GriefPrevention.DeliverClaimBlocksTask")
                    || !field(t.getClass(), t, "period").equals(12000L)) continue;
            var method = t.getClass().getDeclaredMethod("run", ScheduledTask.class);
            method.setAccessible(true);
            method.invoke(t, field(t.getClass(), t, "delegate"));
            hits++;
        }
        if (hits != 1) throw new IllegalStateException("Unexpected GP parent count " + hits);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        if (sender instanceof ConsoleCommandSender && args[0].equals("pulse")) {
            try {
                round++;
                pulse();
                getLogger().info("PULSE actual-parent");
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
            return true;
        }
        if (!(sender instanceof Player p) || !Bukkit.isOwnedByCurrentRegion(p)) return false;
        var pd = GriefPrevention.instance.dataStore.getPlayerData(p.getUniqueId());
        getLogger().info("BALANCE " + p.getName() + " " + args[0] + " " + pd.getAccruedClaimBlocks()
                + " cap=" + pd.getAccruedClaimBlocksLimit());
        return true;
    }
}
