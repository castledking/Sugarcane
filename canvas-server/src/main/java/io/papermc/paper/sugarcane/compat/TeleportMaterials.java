package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Material-only observations, never a live remote block or authority to change one. */
public final class TeleportMaterials {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    private static final int RADIUS = 1;
    private static final long FRESH_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();
    private static final ScopedValue<Sample> READY = ScopedValue.newInstance();
    private static final ScopedValue<Dispatch> EVENT = ScopedValue.newInstance();
    private static final ScopedValue<Reader> READ = ScopedValue.newInstance();
    private static final Reader HIDDEN = new Reader(null, null, null);
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private TeleportMaterials() {}

    private static Set<Plugin> readers() {
        Set<Plugin> selection = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RegisteredListener entry : PlayerTeleportEvent.getHandlerList().getRegisteredListeners()) {
            Plugin plugin = entry.getPlugin();
            if (plugin.isEnabled() && LegacyProfiles.teleportReader(plugin.getPluginMeta())) selection.add(plugin);
        }
        return selection;
    }

    private static boolean local(ServerLevel world, BlockPos at) {
        return TickThread.isTickThreadFor(world, (at.getX() - RADIUS) >> 4, (at.getZ() - RADIUS) >> 4,
            (at.getX() + RADIUS) >> 4, (at.getZ() + RADIUS) >> 4);
    }

    /** Entry on the source owner, before installing Canvas transfer state. */
    public static boolean defer(CraftEntity wrapper, Entity source, Location to, CompletableFuture<Boolean> result,
                                Consumer<Entity> begin) {
        if (!(wrapper instanceof CraftPlayer player) || !LegacyProfiles.hasTeleportReaders()) return false;
        UUID id = player.getUniqueId();
        if (PENDING.containsKey(id)) {
            LOGGER.warn("Denied competing player teleport while an owner snapshot is pending");
            result.complete(false);
            return true;
        }
        Set<Plugin> selection = readers();
        if (selection.isEmpty()) return false;
        ServerLevel world = ((CraftWorld) to.getWorld()).getHandle();
        BlockPos at = BlockPos.containing(to.getX(), to.getY(), to.getZ());
        if (!ServerLevel.isInSpawnableBounds(at) || local(world, at)) return false;
        if (!Bukkit.isOwnedByCurrentRegion(player) || !player.isConnected() || source.getRegionTransferState() != null) {
            result.complete(false);
            return true;
        }
        Pending pending = new Pending(id, player, source, source.level(), world, at, selection, result, begin);
        if (PENDING.putIfAbsent(id, pending) != null) {
            result.complete(false);
        } else {
            pending.start();
        }
        return true;
    }

    static void retainUntilCaptured(CompletableFuture<?> copy, ChunkHolderManager manager, ChunkPos pos, int level, Long hold) {
        manager.addTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, pos, level, hold);
        // whenComplete also runs if the timeout won the race with addTicketAtLevel.
        copy.whenComplete((ignored, failure) -> {
            if (!manager.removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, pos, level, hold)) {
                LOGGER.error("Missing teleport material ticket at {}", pos);
            }
        });
    }

    private record Pending(UUID id, CraftPlayer player, Entity source, LevelAccessor origin,
                           ServerLevel world, BlockPos at, Set<Plugin> plugins,
                           CompletableFuture<Boolean> result, Consumer<Entity> begin) {
        void start() {
            CompletableFuture<Sample> copy = new CompletableFuture<>();
            copy.orTimeout(10, TimeUnit.SECONDS).whenComplete((sample, error) -> {
                if (error != null) LOGGER.warn("Destination material capture failed, denying teleport", error);
                try {
                    if (player.taskScheduler.schedule(entity -> resume(entity, sample), ignored -> retire(), 1L)) return;
                } catch (RuntimeException ex) {
                    LOGGER.warn("Failed to return teleport to the player owner", ex);
                }
                retire();
            });
            try {
                // FULL can require generation. Its completion thread does not necessarily own the chunks.
                world.moonrise$loadChunksAsync(at, RADIUS, Priority.NORMAL, chunks -> {
                    if (copy.isDone()) return;
                    try {
                        // The load callback releases its tickets on return. Keep these at most four
                        // chunks FULL until the owner samples them, including error and timeout paths.
                        var manager = world.moonrise$getChunkTaskScheduler().chunkHolderManager;
                        Long hold = ChunkTaskScheduler.getNextChunkLoadId();
                        int level = ChunkTaskScheduler.getTicketLevel(ChunkStatus.FULL);
                        for (var chunk : chunks) {
                            retainUntilCaptured(copy, manager, chunk.getPos(), level, hold);
                        }
                        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, at.getX() >> 4, at.getZ() >> 4,
                            () -> capture(copy));
                    } catch (RuntimeException ex) {
                        copy.completeExceptionally(ex);
                    }
                });
            } catch (RuntimeException ex) {
                copy.completeExceptionally(ex);
            }
        }

        void capture(CompletableFuture<Sample> copy) {
            if (copy.isDone()) return;
            try {
                if (result.isDone() || !local(world, at)) {
                    throw new IllegalStateException("Teleport target no longer owned as one area");
                }
                Map<BlockPos, Material> values = new HashMap<>();
                for (BlockPos pos : BlockPos.betweenClosed(at.offset(-RADIUS, -RADIUS, -RADIUS), at.offset(RADIUS, 2, RADIUS))) {
                    var state = world.getBlockStateIfLoaded(pos);
                    if (state == null) throw new IllegalStateException("Destination chunk unavailable");
                    values.put(pos.immutable(), state.getBukkitMaterial());
                }
                copy.complete(new Sample(this, Map.copyOf(values), System.nanoTime()));
            } catch (RuntimeException ex) {
                copy.completeExceptionally(ex);
            }
        }

        void retire() {
            if (PENDING.remove(id, this)) result.complete(false);
        }

        void resume(Entity current, @Nullable Sample sample) {
            if (!PENDING.remove(id, this) || result.isDone()) return;
            try {
                if (sample == null || current != source || !Bukkit.isOwnedByCurrentRegion(player)
                        || current.level() != origin || current.isRemoved() || !player.isConnected()
                        || current.getRegionTransferState() != null || !sample.valid()) {
                    LOGGER.warn("Denied stale destination snapshot or retired player transfer");
                    result.complete(false);
                    return;
                }
                ScopedValue.where(READY, sample).run(() -> begin.accept(current));
            } catch (RuntimeException ex) {
                LOGGER.error("Could not resume player transfer", ex);
                result.completeExceptionally(ex);
            }
        }
    }

    private record Sample(Pending pending, Map<BlockPos, Material> materials, long captured) {
        boolean valid() {
            return System.nanoTime() - captured <= FRESH_NANOS && pending.plugins.equals(readers())
                && Bukkit.getWorld(pending.world.getWorld().getUID()) == pending.world.getWorld();
        }

        boolean matches(PlayerTeleportEvent event) {
            Location to = event.getTo();
            return event.getPlayer() == pending.player && to != null && to.isWorldLoaded()
                && to.getWorld() == pending.world.getWorld()
                && pending.at.equals(BlockPos.containing(to.getX(), to.getY(), to.getZ()));
        }
    }

    private static final class Dispatch {
        final Sample sample;
        final PlayerTeleportEvent event;
        final Thread owner = Thread.currentThread();
        int reads;
        boolean failed;

        Dispatch(Sample sample, PlayerTeleportEvent event) {
            this.sample = sample;
            this.event = event;
        }
    }

    static boolean call(PlayerTeleportEvent event) {
        Sample sample = READY.isBound() ? READY.get() : null;
        if (sample == null) {
            if (LegacyProfiles.hasTeleportReaders() && !readers().isEmpty()) {
                Location to = event.getTo();
                if (to == null || !to.isWorldLoaded() || !local(((CraftWorld) to.getWorld()).getHandle(),
                        BlockPos.containing(to.getX(), to.getY(), to.getZ()))) {
                    LOGGER.warn("Denied unprepared remote destination after Canvas redirect");
                    return false;
                }
            }
            return event.callEvent();
        }
        if (!sample.matches(event) || !sample.valid()) {
            LOGGER.warn("Denied redirected or expired destination material snapshot");
            return false;
        }
        Dispatch scope = new Dispatch(sample, event);
        boolean allowed = ScopedValue.where(EVENT, scope).call(event::callEvent);
        boolean success = allowed && !scope.failed && sample.valid();
        if (Boolean.getBoolean("sugarcane.traceTeleportMaterials")) {
            LOGGER.info("Teleport material dispatch reads={} failed={} allowed={}", scope.reads, scope.failed, success);
        }
        return success;
    }

    private record Reader(@Nullable Dispatch dispatch, @Nullable ClassLoader loader, @Nullable Thread owner) {}

    // Hide the outer listener's view for every nested dispatch, including non-teleport events.
    static boolean dispatch(RegisteredListener listener, Event event) throws EventException {
        if (!EVENT.isBound()) return false;
        Dispatch scope = EVENT.get();
        if (scope.owner != Thread.currentThread()) return false;
        Plugin plugin = listener.getPlugin();
        boolean pinned = scope.event == event && scope.sample.pending.plugins.contains(plugin);
        if (!pinned && !READ.isBound()) return false;
        Reader reader = pinned ? new Reader(scope, plugin.getClass().getClassLoader(), scope.owner) : HIDDEN;
        try {
            ScopedValue.where(READ, reader).call(() -> {
                LegacyCompat.deliver(listener, event);
                return null;
            });
        } catch (EventException | RuntimeException | Error ex) {
            // Paper logs a listener failure and continues. Do not mistake that for approval.
            if (pinned) {
                scope.failed = true;
                scope.event.setCancelled(true);
            }
            throw ex;
        }
        return true;
    }

    /** A null miss always takes CraftBlock's original checked path. */
    public static @Nullable Material lookup(LevelAccessor level, BlockPos position) {
        if (!READ.isBound()) return null;
        Reader reader = READ.get();
        if (reader.owner != Thread.currentThread() || reader.dispatch == null) return null;
        Dispatch scope = reader.dispatch;
        Sample sample = scope.sample;
        if (level != sample.pending.world || TickThread.isTickThreadFor(sample.pending.world, position)
                || !sample.matches(scope.event)) return null;
        Material value = sample.materials.get(position);
        if (value == null || !WALKER.walk(frames -> frames.skip(2).findFirst()
                .map(frame -> frame.getDeclaringClass().getClassLoader() == reader.loader).orElse(false))) return null;
        ++scope.reads;
        return value;
    }
}
