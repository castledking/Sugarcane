package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** One viewer, on the owning tick thread. Never request a chunk or look through another region's data. */
public final class SightLine implements VoxelRay.Occlusion {
    private final ServerLevel level;
    private final Vec3 eye;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private @Nullable LevelChunk chunk;
    private final @Nullable SightGrid grid;
    private final LevelChunk @Nullable [] loaded;

    SightLine(final ServerPlayer player) {
        this(player.level(), player.getEyePosition(), null);
    }

    SightLine(final ServerLevel level, final Vec3 eye, final @Nullable SightGrid grid) {
        this.level = level;
        this.eye = eye;
        this.grid = grid;
        this.loaded = grid == null ? null : new LevelChunk[64];
    }

    // A SightLine lives for a single synchronous scan. Never keep chunk references across ticks.
    @Nullable LevelChunk loadedChunk(final int cx, final int cz) {
        final int slot = (cx & 7) | ((cz & 7) << 3);
        if (this.loaded != null) {
            final LevelChunk known = this.loaded[slot];
            if (known != null && known.getPos().x() == cx && known.getPos().z() == cz) return known;
        }
        if (!TickThread.isTickThreadFor(this.level, cx, cz)) return null;
        final LevelChunk result = this.level.getChunkIfLoaded(cx, cz);
        if (this.loaded != null) this.loaded[slot] = result;
        return result;
    }

    public static boolean tracks(final Entity target) {
        return target instanceof LivingEntity || target instanceof ItemEntity
            || target instanceof HangingEntity || target instanceof AbstractMinecartContainer;
    }

    public static boolean visible(final ServerPlayer viewer, final Entity target) {
        // Keep normal gameplay for glowing effects, passenger graphs and spectator cameras.
        if (!tracks(target) || viewer.isSpectator() || target.isCurrentlyGlowing()
            || target.isPassenger() || target.isVehicle() || viewer.getCamera() == target) {
            return true;
        }
        if (!TickThread.isTickThreadFor(viewer) || !TickThread.isTickThreadFor(target)) {
            return true;
        }
        final AABB b = target.getBoundingBox();
        return new SightLine(viewer).box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ);
    }

    boolean block(final BlockPos pos) {
        final int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        return this.box(x, y, z, x + 1, y + 1, z + 1);
    }

    private boolean box(final double x0, final double y0, final double z0, final double x1, final double y1, final double z1) {
        if (this.clear((x0 + x1) * .5, (y0 + y1) * .5, (z0 + z1) * .5)) {
            return true;
        }
        // Inset the corners so a ray to an ore face ends in that ore's own voxel.
        final double dx = (x1 - x0) * .01, dy = (y1 - y0) * .01, dz = (z1 - z0) * .01;
        for (int corner = 0; corner < 8; ++corner) {
            if (this.clear((corner & 1) == 0 ? x0 + dx : x1 - dx, (corner & 2) == 0 ? y0 + dy : y1 - dy,
                (corner & 4) == 0 ? z0 + dz : z1 - dz)) {
                return true;
            }
        }
        return false;
    }

    private boolean clear(final double x, final double y, final double z) {
        if (this.grid != null) {
            final byte result = this.grid.trace(this.eye.x, this.eye.y, this.eye.z, x, y, z);
            if (result != SightGrid.UNKNOWN) return result != SightGrid.BLOCKED;
        }
        return VoxelRay.clear(this.eye.x, this.eye.y, this.eye.z, x, y, z, this);
    }

    boolean block(final BlockPos pos, final boolean opaque) {
        return (this.grid != null && this.grid.visit(pos.getX(), pos.getY(), pos.getZ(), opaque)) || this.block(pos);
    }

    static boolean opaque(final BlockState state) {
        return state.isSolidRender()
            || (state.getBlock() instanceof DoorBlock && !state.getValue(DoorBlock.OPEN))
            || (state.getBlock() instanceof TrapDoorBlock && !state.getValue(TrapDoorBlock.OPEN));
    }

    @Override
    public boolean opaque(final int x, final int y, final int z) {
        if (this.grid != null) {
            final byte known = this.grid.get(x, y, z);
            if (known != SightGrid.UNKNOWN) return known == SightGrid.BLOCKED;
        }
        final int cx = x >> 4, cz = z >> 4;
        LevelChunk current = this.chunk;
        if (current == null || current.getPos().x() != cx || current.getPos().z() != cz) {
            this.chunk = current = this.loadedChunk(cx, cz);
        }
        if (current == null) return false;
        final boolean blocked = opaque(current.getBlockState(this.cursor.set(x, y, z)));
        if (this.grid != null) this.grid.record(x, y, z, blocked);
        return blocked;
    }
}
