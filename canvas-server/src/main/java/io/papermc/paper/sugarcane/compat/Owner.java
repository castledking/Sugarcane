package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.commands.FeedbackForwardingSender;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryInteractEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.world.ChunkEvent;
import org.bukkit.plugin.Plugin;

/** Scheduling addresses only. Never retain an event or a tick thread. */
sealed interface Owner {
    boolean current();

    ScheduledTask submit(Plugin plugin, Consumer<ScheduledTask> work, Runnable retired, long delay, long period);

    static Owner from(Event event) {
        if (event.isAsynchronous()) return null;
        if (event instanceof PlayerEvent player) return new Following(player.getPlayer());
        if (event instanceof EntityEvent entity) return new Following(entity.getEntity());
        // Schedule against the acting player. Containers and other viewers keep their own owners.
        // Never infer a player from a holder or the viewers of an automated transfer.
        if (event instanceof InventoryInteractEvent interaction && interaction.getWhoClicked() instanceof Player player) {
            return new Following(player);
        }
        if (event instanceof InventoryOpenEvent open && open.getPlayer() instanceof Player player) {
            return new Following(player);
        }
        if (event instanceof InventoryCloseEvent close && close.getPlayer() instanceof Player player) {
            return new Following(player);
        }
        if (event instanceof BlockEvent block) {
            var pos = block.getBlock();
            return new At(pos.getWorld(), pos.getX() >> 4, pos.getZ() >> 4);
        }
        if (event instanceof ChunkEvent changed) {
            var chunk = changed.getChunk();
            return new At(chunk.getWorld(), chunk.getX(), chunk.getZ());
        }
        return null;
    }

    /** Null means nothing is known to own the sender, so its command may not schedule synchronous work. */
    static Owner from(CommandSender sender) {
        if (sender instanceof Entity entity) return new Following(entity);
        // Canvas disables command blocks, but anything that revives one still runs on the block's region.
        if (sender instanceof BlockCommandSender source) {
            var pos = source.getBlock();
            return new At(pos.getWorld(), pos.getX() >> 4, pos.getZ() >> 4);
        }
        // The server dispatches these three on the global tick only.
        boolean global = sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender
            || sender instanceof FeedbackForwardingSender;
        return global && Bukkit.isGlobalTickThread() ? Global.INSTANCE : null;
    }

    // A scheduling target only. Never expose it as a synchronous ownership address.
    enum Async implements Owner {
        INSTANCE;

        @Override public boolean current() { return !Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(); }
        @Override public String toString() { return "async"; }

        @Override
        public ScheduledTask submit(Plugin plugin, Consumer<ScheduledTask> work, Runnable retired, long delay, long period) {
            var scheduler = Bukkit.getAsyncScheduler();
            long millis = Math.multiplyExact(delay, 50L);
            if (period > 0) {
                return scheduler.runAtFixedRate(plugin, work, millis, Math.multiplyExact(period, 50L), TimeUnit.MILLISECONDS);
            }
            return millis == 0 ? scheduler.runNow(plugin, work)
                : scheduler.runDelayed(plugin, work, millis, TimeUnit.MILLISECONDS);
        }
    }

    enum Global implements Owner {
        INSTANCE;

        @Override public boolean current() { return Bukkit.isGlobalTickThread(); }
        @Override public String toString() { return "global"; }

        @Override
        public ScheduledTask submit(Plugin plugin, Consumer<ScheduledTask> work, Runnable retired, long delay, long period) {
            var scheduler = Bukkit.getGlobalRegionScheduler();
            return period > 0 ? scheduler.runAtFixedRate(plugin, work, delay, period)
                : scheduler.runDelayed(plugin, work, delay);
        }
    }

    record Following(Entity entity) implements Owner {
        @Override public boolean current() { return Bukkit.isOwnedByCurrentRegion(this.entity); }
        @Override public String toString() { return "entity/" + this.entity.getUniqueId(); }

        @Override
        public ScheduledTask submit(Plugin plugin, Consumer<ScheduledTask> work, Runnable retired, long delay, long period) {
            var scheduler = this.entity.getScheduler();
            return period > 0 ? scheduler.runAtFixedRate(plugin, work, retired, delay, period)
                : scheduler.runDelayed(plugin, work, retired, delay);
        }
    }

    record At(World world, int x, int z) implements Owner {
        @Override public boolean current() { return Bukkit.isOwnedByCurrentRegion(this.world, this.x, this.z); }
        @Override public String toString() { return "chunk/" + this.world.getUID() + "/" + this.x + "/" + this.z; }

        @Override
        public ScheduledTask submit(Plugin plugin, Consumer<ScheduledTask> work, Runnable retired, long delay, long period) {
            var scheduler = Bukkit.getRegionScheduler();
            return period > 0 ? scheduler.runAtFixedRate(plugin, this.world, this.x, this.z, work, delay, period)
                : scheduler.runDelayed(plugin, this.world, this.x, this.z, work, delay);
        }
    }
}
