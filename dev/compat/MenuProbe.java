package lab;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable two-player test of both synchronous openInventory overloads. */
public final class MenuProbe extends JavaPlugin implements Listener {
    private volatile Player viewer;
    private final AtomicInteger opens = new AtomicInteger();
    private final AtomicInteger closes = new AtomicInteger();

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.menu") || getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires the isolated menu fixture");
        }
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void open(InventoryOpenEvent event) {
        if (event.getPlayer() == viewer) this.opens.incrementAndGet();
    }

    @EventHandler
    public void close(InventoryCloseEvent event) {
        if (event.getPlayer() == viewer) this.closes.incrementAndGet();
    }

    private static void refuse(Runnable action) {
        try {
            action.run();
        } catch (IllegalStateException ex) {
            if (String.valueOf(ex.getMessage()).startsWith("Thread failed main thread check: Cannot open inventory off the viewer's owning region.")) {
                return;
            }
            throw ex;
        }
        throw new AssertionError("Unexpected off-owner open");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || !p.getName().equals("FieldTest") || p.isOp()
                || !Bukkit.isOwnedByCurrentRegion(p) || p.getLocation().getBlockX() != 4104) {
            throw new AssertionError("Expected the synthetic viewer on its owner");
        }
        var world = p.getWorld();
        var original = Bukkit.createInventory(null, 9);
        var replacement = Bukkit.createInventory(null, 18);
        // Ignore inventory cleanup during the two initial fixture teleports.
        this.viewer = p;
        var view = p.openInventory(original);
        if (view == null || opens.get() != 1 || closes.get() != 0) throw new AssertionError("Initial view " + (view != null) + " opens=" + opens + " closes=" + closes);
        Runnable attempt = () -> {
            if (Bukkit.isOwnedByCurrentRegion(p)) throw new AssertionError("Expected a foreign thread");
            refuse(() -> p.openInventory(replacement));
            refuse(() -> p.openInventory(view));
        };
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            if (!Bukkit.isGlobalTickThread()) throw new AssertionError("Expected global tick");
            attempt.run();
            Bukkit.getRegionScheduler().execute(this, world, 12296 >> 4, 8 >> 4, () -> {
                if (!Bukkit.isOwnedByCurrentRegion(world, 12296 >> 4, 8 >> 4)) throw new AssertionError("Remote region");
                attempt.run();
                p.getScheduler().run(this, task -> {
                    if (!Bukkit.isOwnedByCurrentRegion(p) || p.getOpenInventory() != view
                            || opens.get() != 1 || closes.get() != 0) {
                        throw new AssertionError("Off-owner call changed the current view or fired an event");
                    }
                    p.closeInventory();
                    p.openInventory(view);
                    if (opens.get() != 2 || closes.get() != 1 || p.getOpenInventory() != view) {
                        throw new AssertionError("Owner could not reopen its view");
                    }
                    this.viewer = null;
                    getLogger().info("MENU_OK");
                }, null);
            });
        });
        return true;
    }
}
