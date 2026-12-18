package probe;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.ChunkPopulateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** Intentionally has no folia-supported marker. All scheduling in this jar goes through Bukkit. */
public final class LegacyProbe extends JavaPlugin implements Listener {
    private final AtomicInteger ticks = new AtomicInteger();
    private volatile boolean dispatched;
    private volatile ChunkPopulateEvent injected;

    private void log(String s) { getLogger().info("LAB " + s); }

    private void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private void deny(Runnable request, String why) {
        try {
            request.run();
            throw new AssertionError("accepted " + why);
        } catch (UnsupportedOperationException expected) {
            String message = expected.getMessage();
            check(message.contains("[SugarcaneLegacy]") && message.contains("owner=")
                && message.contains("thread=") && message.contains(why), message);
            log("DENIED " + why);
        }
    }

    @Override public void onEnable() {
        check(!getPluginMeta().isFoliaSupported(), "descriptor rewritten");
        Bukkit.getPluginManager().registerEvents(this, this);
        var scheduler = Bukkit.getScheduler();
        deny(() -> scheduler.callSyncMethod(this, () -> 42), "callSyncMethod");
        deny(() -> scheduler.runTaskAsynchronously(this, () -> {}), "async task");
        int id = scheduler.scheduleSyncDelayedTask(this, () -> log("FAIL cancelled by id"), 4);
        check(scheduler.isQueued(id), "missing task");
        scheduler.cancelTask(id);
        scheduler.cancelTask(id);
        check(!scheduler.isQueued(id), "still queued");
        var old = scheduler.runTaskTimer(this, () -> {
            check(Bukkit.isGlobalTickThread(), "expected global owner");
            ticks.incrementAndGet();
        }, 0, 1);
        scheduler.runTaskLater(this, () -> log("FAIL stale generation"), 10);
        scheduler.runTaskLater(this, () -> {
            check(ticks.get() > 0 && old.getOwner() == this && old.isSync(), "first timer");
            getConfig().set("period", 2);
            saveConfig();
            reloadConfig();
            scheduler.cancelTasks(this);
            check(old.isCancelled(), "cancelTasks did not cancel old timer");
            scheduler.runTaskTimer(this, task -> {
                check(Bukkit.isGlobalTickThread() && scheduler.isCurrentlyRunning(task.getTaskId()), "running");
                task.cancel();
                check(task.isCancelled(), "consumer cancellation");
                log("ROTATED");
            }, 1, getConfig().getLong("period"));
            scheduler.runTaskTimer(this, () -> {
                if (!isEnabled()) log("FAIL disabled callback");
            }, 1, 2);
        }, 5);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        var scheduler = Bukkit.getScheduler();
        if (p.getName().equals("Retire")) {
            scheduler.runTaskLater(this, () -> log("FAIL retired callback"), 40);
            log("JOIN Retire");
            return;
        }
        log("JOIN " + p.getName());
        if (!p.getName().equals("Travel")) return;

        scheduler.runTask(this, () -> {
            check(Bukkit.isOwnedByCurrentRegion(p), "player owner");
            p.addAttachment(this, "worldedit.wand", true);
            var swap = new PlayerSwapHandItemsEvent(p, new ItemStack(Material.AIR), new ItemStack(Material.WOODEN_AXE));
            Bukkit.getPluginManager().callEvent(swap);
            check(swap.isCancelled() && this.dispatched, "WorldEditHotKey dispatch + cancellation");
            log("HOTKEY");
            var menu = Bukkit.createInventory(null, 9);
            var view = p.openInventory(menu);
            check(view != null, "test view");
            var manager = Bukkit.getPluginManager();
            manager.callEvent(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 1,
                ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY));
            manager.callEvent(new InventoryDragEvent(view, null, new ItemStack(Material.WHEAT), false,
                java.util.Map.of(0, new ItemStack(Material.WHEAT))));
            manager.callEvent(new InventoryMoveItemEvent(menu, new ItemStack(Material.WHEAT), p.getInventory(), true));
            p.closeInventory();
            var block = p.getLocation().getBlock().getRelative(1, 4, 1);
            block.setType(Material.STONE);
            Bukkit.getPluginManager().callEvent(new BlockRedstoneEvent(block, 0, 1));
            this.injected = new ChunkPopulateEvent(block.getChunk());
            try {
                Bukkit.getPluginManager().callEvent(this.injected);
            } finally {
                this.injected = null;
            }
            deny(() -> scheduler.runTask(Bukkit.getPluginManager().getPlugin("tps-hud"), () -> {}),
                "foreign callback");
            Location dest = new Location(p.getWorld(), 4096.5, -60, 4096.5);
            p.teleportAsync(dest).thenAccept(ok -> {
                if (!ok) log("FAIL teleport");
            });
        });
        new BukkitRunnable() {
            int attempts;
            @Override public void run() {
                check(Bukkit.isOwnedByCurrentRegion(p), "player owner after move");
                if (p.getLocation().getX() >= 4096) {
                    log("ARRIVED " + p.getLocation().getBlockX());
                    cancel();
                } else if (++attempts > 200) {
                    cancel();
                    log("FAIL no arrival");
                }
            }
        }.runTaskTimer(this, 2, 2);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player p) {
            this.dispatched = true;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                check(Bukkit.isOwnedByCurrentRegion(p), "command lost sender");
                log("COMMAND");
            }, 5);
        }
        return true;
    }

    @EventHandler public void block(BlockRedstoneEvent event) {
        var block = event.getBlock();
        if (block.getType() != Material.STONE) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            check(Bukkit.isOwnedByCurrentRegion(block.getLocation()) && block.getType() == Material.STONE, "block");
            block.setType(Material.AIR);
            log("BLOCK");
        }, 6);
    }

    private void afterInventory(org.bukkit.entity.HumanEntity actor, String kind) {
        if (!(actor instanceof Player player) || !player.getName().equals("Travel")) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            check(Bukkit.isOwnedByCurrentRegion(player), kind + " player owner");
            check(player.getLocation().getBlockX() == 4096, kind + " did not follow player");
            log("INVENTORY " + kind);
        }, 20L);
    }

    @EventHandler public void open(InventoryOpenEvent event) {
        if (event.getInventory().getType() == InventoryType.CHEST) afterInventory(event.getPlayer(), "open");
    }

    @EventHandler public void click(InventoryClickEvent event) {
        afterInventory(event.getWhoClicked(), "click");
    }

    @EventHandler public void drag(InventoryDragEvent event) {
        afterInventory(event.getWhoClicked(), "drag");
    }

    @EventHandler public void close(InventoryCloseEvent event) {
        if (event.getInventory().getType() == InventoryType.CHEST) afterInventory(event.getPlayer(), "close");
    }

    @EventHandler public void transfer(InventoryMoveItemEvent event) {
        deny(() -> Bukkit.getScheduler().runTask(this, () -> log("FAIL ownerless inventory")), "missing owner");
    }

    @EventHandler public void chunk(ChunkPopulateEvent event) {
        if (event != this.injected) return;
        var chunk = event.getChunk();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            check(Bukkit.isOwnedByCurrentRegion(chunk.getWorld(), chunk.getX(), chunk.getZ()), "chunk");
            log("CHUNK");
        }, 3);
    }
}
