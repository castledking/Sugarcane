package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.common.util.TickThread;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Connection-local. All mutations, including reveal packets, run on the player's owning thread. */
public final class OreView {
    private static final class Chunk {
        final long key;
        final OreMask mask;
        final LongArrayList changes = new LongArrayList();
        final LongOpenHashSet shown = new LongOpenHashSet(0);
        int cursor;
        boolean queued = true;

        Chunk(final long key, final OreMask mask) {
            this.key = key;
            this.mask = mask;
        }
    }

    private final Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<Chunk> rotation = new ArrayDeque<>();
    private @Nullable ServerLevel level;
    private @Nullable UndergroundView underground;
    private final LongLinkedOpenHashSet priority = new LongLinkedOpenHashSet();
    private Vec3 lastEye = Vec3.ZERO;
    private boolean dirty;

    private void reset(final ServerLevel level) {
        this.level = level;
        this.chunks.clear();
        this.rotation.clear();
        this.underground = null;
        this.priority.clear();
        this.dirty = false;
    }

    public static boolean perViewer(final Packet<?> packet) {
        return packet instanceof ClientboundBlockUpdatePacket || packet instanceof ClientboundSectionBlocksUpdatePacket
            || packet instanceof ClientboundLightUpdatePacket || packet instanceof ClientboundBlockEntityDataPacket
            || packet instanceof ClientboundBlockEventPacket || packet instanceof ClientboundBlockDestructionPacket
            || packet instanceof ClientboundLevelEventPacket || packet instanceof ClientboundLevelParticlesPacket
            || (packet instanceof ClientboundSoundPacket sound
                && (sound.getSource() == SoundSource.BLOCKS || sound.getSource() == SoundSource.RECORDS));
    }

    @SuppressWarnings("unchecked")
    private @Nullable Packet<?> bundle(final ServerPlayer player, final ClientboundBundlePacket bundle) {
        final ArrayList<Packet<? super ClientGamePacketListener>> result = new ArrayList<>();
        boolean changed = false;
        for (final var next : bundle.subPackets()) {
            final Packet<?> filtered = this.filter(player, next);
            changed |= next != filtered;
            if (filtered != null) result.add((Packet<? super ClientGamePacketListener>) filtered);
        }
        return !changed ? bundle : result.isEmpty() ? null : new ClientboundBundlePacket(result);
    }

    private boolean hidden(final BlockPos pos, final boolean tag) {
        final Chunk chunk = this.chunks.get(ChunkPos.pack(pos));
        if (chunk == null) return false;
        final OreMask.Policy policy = chunk.mask.policy;
        if (pos.getY() < policy.underground) return this.underground == null || !this.underground.visible(pos);
        return tag && policy.blockEntities && pos.getY() < policy.ceiling && !chunk.shown.contains(pos.asLong());
    }

    public @Nullable Packet<?> filter(final ServerPlayer player, final Packet<?> packet) {
        if (!(perViewer(packet) || packet instanceof ClientboundLevelChunkWithLightPacket
            || packet instanceof ClientboundForgetLevelChunkPacket || packet instanceof ClientboundRespawnPacket
            || packet instanceof ClientboundBundlePacket) || !TickThread.isTickThreadFor(player)) return packet;
        if (this.level != player.level() || packet instanceof ClientboundRespawnPacket) {
            this.reset(player.level());
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket full) {
            final long key = ChunkPos.pack(full.x(), full.z());
            if (this.underground != null) this.underground.remove(key);
            // No mask on a bypassed chunk or an ordinary Paper world.
            if (full.chunkData().sugarcane$ores == null) {
                this.chunks.remove(key);
            } else {
                final Chunk chunk = new Chunk(key, full.chunkData().sugarcane$ores);
                this.chunks.put(key, chunk);
                this.rotation.addLast(chunk);
                if (chunk.mask.policy.underground > chunk.mask.policy.minY) {
                    if (this.underground == null) this.underground = new UndergroundView(chunk.mask.policy);
                    this.underground.add(key);
                }
            }
        } else if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
            this.chunks.remove(forget.pos().pack());
            if (this.underground != null) this.underground.remove(forget.pos().pack());
        } else if (packet instanceof ClientboundBundlePacket bundle) {
            return this.bundle(player, bundle);
        } else if (!this.chunks.isEmpty()) {
            if (packet instanceof ClientboundBlockUpdatePacket update) {
                final BlockState state = this.filterBlock(update.getPos(), update.getBlockState());
                if (state == null) return null;
                if (state != update.getBlockState()) {
                    return new ClientboundBlockUpdatePacket(update.getPos(), state);
                }
            } else if (packet instanceof ClientboundSectionBlocksUpdatePacket section) {
                return section.sugarcane$filter(this);
            } else if (packet instanceof ClientboundBlockEntityDataPacket tag && this.hidden(tag.getPos(), true)) {
                return null;
            } else if (packet instanceof ClientboundBlockEventPacket event && this.hidden(event.getPos(), event.getBlock().defaultBlockState().hasBlockEntity())) {
                return null;
            } else if (packet instanceof ClientboundBlockDestructionPacket crack && this.hidden(crack.getPos(), false)) {
                return null;
            } else if (packet instanceof ClientboundLevelEventPacket effect && !effect.isGlobalEvent() && this.hidden(effect.getPos(), false)) {
                return null;
            } else if (packet instanceof ClientboundLightUpdatePacket light && this.underground != null) {
                return this.underground.light(light);
            } else if (this.underground != null && packet instanceof ClientboundSoundPacket sound
                && this.underground.hideEffect(player, BlockPos.containing(sound.getX(), sound.getY(), sound.getZ()))) {
                return null;
            } else if (this.underground != null && packet instanceof ClientboundLevelParticlesPacket particles
                && this.underground.hideEffect(player, BlockPos.containing(particles.x(), particles.y(), particles.z()))) {
                return null;
            }
        }
        return packet;
    }

    public @Nullable BlockState filterBlock(final BlockPos pos, final BlockState state) {
        final Chunk chunk = this.chunks.get(ChunkPos.pack(pos));
        if (chunk == null) {
            return state;
        }
        this.dirty = true;
        if (this.underground != null) {
            this.underground.changed(pos);
            if (pos.getY() < chunk.mask.policy.underground) {
                // A buried change to the same cover should not even give away its coordinates.
                return this.underground.visible(pos) ? state : null;
            }
        }
        final long key = pos.asLong();
        if (!chunk.mask.policy.target(state, pos.getY())) {
            chunk.shown.remove(key);
            chunk.changes.rem(key);
            return state;
        }
        if (chunk.shown.contains(key)) {
            return state;
        }
        // Mining can expose a previously buried ore. Mask its update until a sight test succeeds.
        if (this.priority.size() < 8192) this.priority.addAndMoveToFirst(key);
        if (!chunk.changes.contains(key)) {
            chunk.changes.add(key);
            if (!chunk.queued) {
                chunk.queued = true;
                this.rotation.addLast(chunk);
            }
        }
        return chunk.mask.policy.cover(pos.getY());
    }

    public void tick(final ServerPlayer player, final Consumer<Packet<?>> send) {
        if (!TickThread.isTickThreadFor(player)) {
            return;
        }
        final ServerLevel level = player.level();
        if (this.level != level) {
            this.reset(level);
            return;
        }
        if (this.underground != null) this.underground.tick(player, send);
        if (this.rotation.isEmpty()) return;
        final var config = level.paperConfig().sugarcane.visibility;
        final int radius = Math.clamp(config.oreRange, 8, 128);
        int budget = Math.clamp(config.oreChecksPerTick, 1, 4096);
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final SightLine sight = new SightLine(player);
        final Vec3 eye = player.getEyePosition();
        if (this.dirty || this.lastEye.distanceToSqr(eye) > .25) {
            this.dirty = false;
            this.lastEye = eye;
            // Re-check already visible blocks promptly when a wall changes or the viewer moves.
            // Never let repeated movement or a large build starve the ordinary rotation.
            for (final Chunk chunk : this.rotation) {
                if (this.priority.size() >= 8192) break;
                if (chunk.shown.isEmpty()) continue;
                final var iterator = chunk.shown.iterator();
                while (iterator.hasNext() && this.priority.size() < 8192) this.priority.add(iterator.nextLong());
            }
        }
        for (int n = budget / 2; n > 0 && !this.priority.isEmpty(); --n) {
            --budget;
            final long key = this.priority.removeFirstLong();
            pos.set(key);
            final Chunk chunk = this.chunks.get(ChunkPos.pack(pos));
            if (chunk == null || pos.getY() < chunk.mask.policy.underground) continue;
            final int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
            if (!TickThread.isTickThreadFor(level, cx, cz)) continue;
            final LevelChunk loaded = level.getChunkIfLoaded(cx, cz);
            if (loaded != null) check(chunk, loaded, pos, eye, radius, sight, send);
        }
        for (int remaining = this.rotation.size(); remaining > 0 && budget > 0; --remaining) {
            final Chunk chunk = this.rotation.removeFirst();
            if (this.chunks.get(chunk.key) != chunk) {
                continue; // forgotten or replaced, including while the worker was running
            }
            final long[] original = chunk.mask.positions;
            if (original != null && original.length == 0 && chunk.changes.isEmpty()) {
                chunk.queued = false;
                continue; // Air, solid rock, or a section outside the protected height.
            }
            this.rotation.addLast(chunk);
            if (original == null) {
                continue; // The chunk packet is still being prepared.
            }
            final int size = original.length + chunk.changes.size();
            final int x = ChunkPos.getX(chunk.key), z = ChunkPos.getZ(chunk.key);
            if ((chunk.shown.isEmpty() && (Math.abs(player.getX() - (x * 16 + 8)) > radius + 8
                || Math.abs(player.getZ() - (z * 16 + 8)) > radius + 8)) || !TickThread.isTickThreadFor(level, x, z)) {
                continue;
            }
            final LevelChunk loaded = level.getChunkIfLoaded(x, z);
            if (loaded == null) {
                continue;
            }
            // Rotate across chunks and within each chunk so one large vein cannot starve the rest.
            for (int n = 0; n < Math.min(size, 64) && budget > 0; ++n) {
                if (chunk.cursor >= size) {
                    chunk.cursor = 0;
                }
                final int index = chunk.cursor++;
                final long key = index < original.length ? original[index] : chunk.changes.getLong(index - original.length);
                pos.set(key);
                --budget;
                check(chunk, loaded, pos, eye, radius, sight, send);
            }
        }
    }

    private static void check(final Chunk chunk, final LevelChunk loaded, final BlockPos pos, final Vec3 eye,
                              final int radius, final SightLine sight, final Consumer<Packet<?>> send) {
        final long key = pos.asLong();
        final boolean seen = chunk.shown.contains(key);
        final boolean near = pos.distToCenterSqr(eye) <= radius * radius;
        if (!near && !seen) {
            return;
        }
        final BlockState state = loaded.getBlockState(pos);
        if (!chunk.mask.policy.target(state, pos.getY())) {
            chunk.shown.remove(key);
            return;
        }
        final boolean show = near && sight.block(pos);
        if (seen == show) {
            return;
        }
        if (show) {
            chunk.shown.add(key);
        } else {
            chunk.shown.remove(key);
        }
        send.accept(new ClientboundBlockUpdatePacket(pos.immutable(), show ? state : chunk.mask.policy.cover(pos.getY())));
        if (show && state.hasBlockEntity()) {
            final var entity = loaded.getBlockEntity(pos);
            if (entity != null) send.accept(ClientboundBlockEntityDataPacket.create(entity));
        }
    }
}
