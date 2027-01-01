package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.common.util.TickThread;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Underground sections start entirely covered. Walk outwards from the eye through visible open
 * cells to the first wall, without enumerating the rooms behind it. Once the walk completes,
 * retract last pass's cells which no longer have a sight line. Only the player's tick owns this.
 */
final class UndergroundView {
    private static final class Column {
        final long key;
        final BitSet shown = new BitSet(0);
        final BitSet reached = new BitSet(0);
        final BitSet visited = new BitSet(0);
        final BitSet relight = new BitSet(0);
        boolean active;

        Column(final long key) {
            this.key = key;
        }
    }

    private final OreMask.Policy policy;
    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
    private final LongArrayFIFOQueue frontier = new LongArrayFIFOQueue();
    private final ArrayDeque<Column> active = new ArrayDeque<>();
    private final Long2ObjectOpenHashMap<Short2ObjectOpenHashMap<BlockState>> batches = new Long2ObjectOpenHashMap<>();
    private final ArrayList<ClientboundBlockEntityDataPacket> tags = new ArrayList<>();
    private final ArrayList<Column> lighting = new ArrayList<>();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private @Nullable SightGrid grid;
    private Vec3 origin = Vec3.ZERO;
    private int radius;
    private int seamX, seamZ, stepX, stepZ, seamRemaining;
    private int retiring;
    private boolean walking;
    private boolean dirty = true;
    private int idle;

    UndergroundView(final OreMask.Policy policy) {
        this.policy = policy;
    }

    void add(final long key) {
        this.columns.put(key, new Column(key));
        this.dirty = true;
    }

    void remove(final long key) {
        this.columns.remove(key);
        this.dirty = true;
    }

    private int index(final int x, final int y, final int z) {
        return ((y - this.policy.minY) << 8) | ((z & 15) << 4) | (x & 15);
    }

    boolean visible(final BlockPos position) {
        final Column column = this.columns.get(ChunkPos.asLong(position));
        return column != null && position.getY() >= this.policy.minY
            && column.shown.get(this.index(position.getX(), position.getY(), position.getZ()));
    }

    boolean hideEffect(final ServerPlayer viewer, final BlockPos position) {
        return position.getY() < this.policy.underground && this.columns.containsKey(ChunkPos.asLong(position))
            && this.policy.hideEffects && !this.visible(position) && !new SightLine(viewer).block(position);
    }

    void changed(final BlockPos position) {
        if (position.distToCenterSqr(this.origin) < (this.radius + 2) * (this.radius + 2)) this.dirty = true;
    }

    @Nullable ClientboundLightUpdatePacket light(final ClientboundLightUpdatePacket packet) {
        final Column column = this.columns.get(ChunkPos.asLong(packet.getX(), packet.getZ()));
        return column == null ? packet : UndergroundLight.filter(packet, this.policy, column.shown, false);
    }

    private void enqueue(final int x, final int y, final int z) {
        if (y < this.policy.minY || y >= this.policy.underground) return;
        final double dx = x + .5 - this.origin.x, dy = y + .5 - this.origin.y, dz = z + .5 - this.origin.z;
        if (dx * dx + dy * dy + dz * dz > this.radius * this.radius) return;
        final Column column = this.columns.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (column == null) return;
        final int index = this.index(x, y, z);
        if (column.visited.get(index)) return;
        if (!column.active) {
            this.active.addLast(column);
            column.active = true;
        }
        column.visited.set(index);
        this.frontier.enqueue(BlockPos.asLong(x, y, z));
    }

    private void begin(final Vec3 eye, final int range) {
        this.origin = eye;
        this.radius = range;
        this.idle = 0;
        this.walking = true;
        this.dirty = false;
        this.retiring = 0;
        this.frontier.clear();
        for (final Column column : this.active) {
            column.reached.clear();
            column.visited.clear();
        }
        final int x = (int)Math.floor(eye.x), y = (int)Math.floor(eye.y), z = (int)Math.floor(eye.z);
        // Above the ceiling, enter at holes in the top plane, nearest first. A sealed roof is cheap.
        this.seamRemaining = 0;
        if (y >= this.policy.underground) {
            if (eye.y - this.policy.underground >= range) return;
            this.seamX = this.seamZ = this.stepZ = 0;
            this.stepX = 1;
            this.seamRemaining = (range * 2 + 1) * (range * 2 + 1);
        } else {
            this.enqueue(x, y, z);
            this.enqueue(x, y - 1, z);
        }
    }

    private void entrance(final SightLine sight) {
        final int x = (int)Math.floor(this.origin.x) + this.seamX;
        final int z = (int)Math.floor(this.origin.z) + this.seamZ;
        this.seamX += this.stepX;
        this.seamZ += this.stepZ;
        if (this.seamX == this.seamZ || (this.seamX < 0 && this.seamX == -this.seamZ)
            || (this.seamX > 0 && this.seamX == 1 - this.seamZ)) {
            final int oldX = this.stepX;
            this.stepX = -this.stepZ;
            this.stepZ = oldX;
        }
        --this.seamRemaining;
        if (!this.columns.containsKey(ChunkPos.asLong(x >> 4, z >> 4))) return;
        final LevelChunk chunk = sight.loadedChunk(x >> 4, z >> 4);
        if (chunk != null && !SightLine.opaque(chunk.getBlockState(this.pos.set(x, this.policy.underground, z)))) {
            this.enqueue(x, this.policy.underground - 1, z);
        }
    }

    private void visit(final SightLine sight, final long key) {
        this.pos.set(key);
        final int x = this.pos.getX(), y = this.pos.getY(), z = this.pos.getZ();
        final Column column = this.columns.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (column == null) return;
        final LevelChunk chunk = sight.loadedChunk(x >> 4, z >> 4);
        if (chunk == null) return;
        final BlockState state = chunk.getBlockState(this.pos);
        if (state == this.policy.cover(y)) return;
        final boolean opaque = SightLine.opaque(state);
        if (!sight.block(this.pos, opaque)) return;
        final int index = this.index(x, y, z);
        column.reached.set(index);
        if (!column.shown.get(index)) {
            column.shown.set(index);
            this.change(column, index, state);
            if (state.hasBlockEntity()) {
                final var entity = chunk.getBlockEntity(this.pos);
                if (entity != null) this.tags.add(ClientboundBlockEntityDataPacket.create(entity));
            }
        }
        if (!opaque) {
            this.enqueue(x + 1, y, z);
            this.enqueue(x - 1, y, z);
            this.enqueue(x, y + 1, z);
            this.enqueue(x, y - 1, z);
            this.enqueue(x, y, z + 1);
            this.enqueue(x, y, z - 1);
        }
    }

    private void change(final Column column, final int index, final BlockState state) {
        this.batches.computeIfAbsent(SectionPos.asLong(this.pos), ignored -> new Short2ObjectOpenHashMap<>())
            .put(SectionPos.sectionRelativePos(this.pos), state);
        if (column.relight.isEmpty()) this.lighting.add(column);
        column.relight.set((index >> 12) + 1);
    }

    private void retire(final int remaining) {
        int budget = remaining;
        while (this.retiring > 0 && budget > 0) {
            final Column column = this.active.getFirst();
            if (this.columns.get(column.key) == column) {
                // Reuse visited as scratch space. Keep 'shown' accurate even mid-pass.
                column.visited.clear();
                column.visited.or(column.shown);
                column.visited.andNot(column.reached);
                for (int i = column.visited.nextSetBit(0); i >= 0; i = column.visited.nextSetBit(i + 1)) {
                    if (budget == 0) return;
                    --budget;
                    column.shown.clear(i);
                    final int y = (i >> 8) + this.policy.minY;
                    this.pos.set((ChunkPos.getX(column.key) << 4) + (i & 15), y, (ChunkPos.getZ(column.key) << 4) + ((i >> 4) & 15));
                    this.change(column, i, this.policy.cover(y));
                }
            }
            // Inactive columns do not pass through begin() before the next enqueue.
            column.visited.clear();
            --this.retiring;
            this.active.removeFirst();
            column.active = !column.shown.isEmpty() && this.columns.get(column.key) == column;
            if (column.active) this.active.addLast(column);
        }
    }

    void tick(final ServerPlayer player, final Consumer<Packet<?>> send) {
        if (this.columns.isEmpty() && this.active.isEmpty()) return;
        final ServerLevel level = player.level();
        final var config = level.paperConfig().sugarcane.visibility;
        final Vec3 eye = player.getEyePosition();
        final double movement = this.origin.distanceToSqr(eye);
        if (movement > 16.0 || (!this.walking && this.retiring == 0)) {
            if (!this.dirty && movement < .01 && ++this.idle < 40) return;
            this.begin(eye, Math.clamp(config.undergroundRange, 8, 48));
        }
        int budget = Math.clamp(config.undergroundChecksPerTick, 256, 16384);
        if (this.walking) {
            // A pass may span several ticks. Never reuse an earlier tick's view of the blocks.
            if (this.origin.y < this.policy.underground) {
                if (this.grid == null) this.grid = new SightGrid();
                this.grid.reset((int)Math.floor(this.origin.x), (int)Math.floor(this.origin.y), (int)Math.floor(this.origin.z));
            } else {
                this.grid = null;
            }
            final SightLine sight = new SightLine(level, this.origin, this.grid);
            while (budget > 0) {
                if (!this.frontier.isEmpty()) {
                    this.visit(sight, this.frontier.dequeueLong());
                } else if (this.seamRemaining > 0) {
                    this.entrance(sight);
                } else {
                    this.walking = false;
                    this.retiring = this.active.size();
                    break;
                }
                --budget;
            }
        }
        if (this.retiring > 0) this.retire(budget);
        if (this.batches.isEmpty()) return;
        for (final var batch : this.batches.long2ObjectEntrySet()) {
            send.accept(new ClientboundSectionBlocksUpdatePacket(SectionPos.of(batch.getLongKey()), batch.getValue()));
        }
        this.batches.clear();
        this.tags.forEach(send);
        this.tags.clear();
        for (final Column column : this.lighting) {
            final ChunkPos chunk = new ChunkPos(ChunkPos.getX(column.key), ChunkPos.getZ(column.key));
            if (TickThread.isTickThreadFor(level, chunk.x, chunk.z) && level.getChunkIfLoaded(chunk.x, chunk.z) != null) {
                final var light = new ClientboundLightUpdatePacket(chunk, level.getLightEngine(), column.relight, column.relight);
                final var projected = UndergroundLight.filter(light, this.policy, column.shown, true);
                if (projected != null) send.accept(projected);
            }
            column.relight.clear();
        }
        this.lighting.clear();
    }
}
