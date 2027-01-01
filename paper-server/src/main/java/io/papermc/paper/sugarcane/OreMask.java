package io.papermc.paper.sugarcane;

import io.netty.buffer.Unpooled;
import io.papermc.paper.antixray.ChunkPacketInfoAntiXray;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.jspecify.annotations.Nullable;

/** One chunk, from Paper's mode 1 worker to the viewer. The worker has no player reference. */
public final class OreMask {
    private static final Strategy<BlockState> STATES = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);

    public static final class Policy {
        final int minY;
        final int ceiling;
        final int underground;
        final boolean blockEntities;
        final boolean hideEffects;
        private final boolean[] targets = new boolean[Block.BLOCK_STATE_REGISTRY.size()];
        private final BlockState above;
        private final BlockState below;

        public Policy(final Level level, final int ceiling, final List<Block> hidden) {
            final var config = level.paperConfig().sugarcane.visibility;
            this.minY = level.getMinY();
            this.hideEffects = config.hideUndergroundEffects;
            this.ceiling = Math.min(ceiling, this.minY + level.getHeight());
            this.underground = config.hideUnderground
                ? Math.max(this.minY, Math.min(this.ceiling, config.undergroundMaxHeight & ~15)) : this.minY;
            this.above = switch (level.getWorld().getEnvironment()) {
                case NETHER -> Blocks.NETHERRACK.defaultBlockState();
                case THE_END -> Blocks.END_STONE.defaultBlockState();
                default -> Blocks.STONE.defaultBlockState();
            };
            this.below = this.above.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : this.above;
            // A block entity can send updates independently of its block. Protect both together.
            this.blockEntities = config.hideBlockEntities || config.hideStructures || config.additionalHiddenBlocks.stream()
                .anyMatch(block -> block != null && block.defaultBlockState().hasBlockEntity());
            for (final Block block : BuiltInRegistries.BLOCK) {
                final String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                final boolean ore = config.hideOres && hidden.contains(block) && (name.endsWith("_ore")
                    || block == Blocks.ANCIENT_DEBRIS || block == Blocks.RAW_IRON_BLOCK
                    || block == Blocks.RAW_COPPER_BLOCK || block == Blocks.RAW_GOLD_BLOCK);
                if (ore || (this.blockEntities && block.defaultBlockState().hasBlockEntity())
                    || (config.hideStructures && BuildingBlocks.matches(name)) || config.additionalHiddenBlocks.contains(block)) {
                    for (final BlockState state : block.getStateDefinition().getPossibleStates()) {
                        // Never turn a selectively hidden air block or the cover itself into a candidate.
                        if (!state.isAir() && state != this.above && state != this.below) {
                            this.targets[Block.getId(state)] = true;
                        }
                    }
                }
            }
        }

        boolean target(final BlockState state, final int y) {
            return y < this.ceiling && this.targets[Block.getId(state)];
        }

        BlockState cover(final int y) {
            return y < 0 ? this.below : this.above;
        }
    }

    final Policy policy;
    volatile long @Nullable [] positions;
    private final int[] starts;

    public OreMask(final Policy policy, final int sections) {
        this.policy = policy;
        this.starts = new int[sections];
    }

    public void section(final int section, final int offset) {
        this.starts[section] = offset;
    }

    /**
     * Called before serializing tags, including Paper's oversized-chunk overflow packets.
     *
     * @param entity the block entity in this snapshot
     * @return whether to omit the block entity tag
     */
    public boolean hideTag(final BlockEntity entity) {
        final int y = entity.getBlockPos().getY();
        return y < this.policy.underground || (this.policy.blockEntities && y < this.policy.ceiling);
    }

    /**
     * Repack only the protected part of Paper's snapshot, preserving the serialized biomes verbatim.
     *
     * @param info the chunk packet and its section offsets
     */
    public void finish(final ChunkPacketInfoAntiXray info) {
        final var packet = info.getChunkPacket();
        final int x = packet.x() << 4, z = packet.z() << 4;
        final LongArrayList found = new LongArrayList();
        final byte[] original = info.getBuffer();
        final FriendlyByteBuf input = new FriendlyByteBuf(Unpooled.wrappedBuffer(original));
        final FriendlyByteBuf output = new FriendlyByteBuf(Unpooled.buffer(original.length));
        try {
            int copied = 0;
            for (int i = 0; i < this.starts.length; ++i) {
                final int y = this.policy.minY + (i << 4);
                if (y >= this.policy.ceiling) break;
                final BlockState cover = this.policy.cover(y);
                final int start = this.starts[i];
                final int bits = info.getBits(i);
                final int biome = info.getIndex(i) + (bits == 0 ? 0 : 8 * Math.ceilDiv(4096, 64 / bits));
                if (y < this.policy.underground) {
                    // A fresh single-value palette removes air pockets, counts and even unused IDs.
                    output.writeBytes(original, copied, start - copied);
                    output.writeShort(4096).writeShort(0).writeByte(0);
                    output.writeVarInt(Block.getId(cover));
                } else {
                    // Read the immutable packet bytes, never a live world's palette from the worker.
                    input.readerIndex(start + 4);
                    final var blocks = new PalettedContainer<>(cover, STATES, null);
                    blocks.read(input);
                    if (!blocks.maybeHas(state -> this.policy.target(state, y))) continue;
                    final var filtered = new PalettedContainer<>(cover, STATES, null);
                    int nonAir = 0, fluid = 0;
                    for (int j = 0; j < 4096; ++j) {
                        BlockState state = blocks.get(j);
                        if (this.policy.target(state, y)) {
                            found.add(BlockPos.asLong(x + (j & 15), y + (j >> 8), z + ((j >> 4) & 15)));
                            state = cover;
                        }
                        if (state != cover) filtered.getAndSetUnchecked(j & 15, j >> 8, (j >> 4) & 15, state);
                        if (!state.isAir()) ++nonAir;
                        if (!state.getFluidState().isEmpty()) ++fluid;
                    }
                    output.writeBytes(original, copied, start - copied);
                    output.writeShort(nonAir).writeShort(fluid);
                    filtered.write(output, null, i);
                }
                copied = biome;
            }
            if (copied != 0) {
                output.writeBytes(original, copied, original.length - copied);
                final byte[] replacement = new byte[output.readableBytes()];
                output.readBytes(replacement);
                packet.chunkData().sugarcane$replaceBlocks(replacement);
            }
            if (this.policy.underground > this.policy.minY) {
                UndergroundLight.initial(packet.lightData(), this.policy);
            }
            this.positions = found.toLongArray();
        } finally {
            output.release();
            input.release();
        }
    }
}
