package io.papermc.paper.sugarcane;

import java.util.Arrays;

/**
 * Scratch for one player's underground walk during one tick. Outside the grid use the ordinary
 * ray test. A ray can use a known cell's opacity even when we have not proved the whole box clear.
 */
final class SightGrid {
    private static final int WIDTH = 64, HEIGHT = 16, LAYER = WIDTH * WIDTH;
    static final byte UNKNOWN = 0, BLOCKED = 1;
    private static final byte CLEAR = 2, OPEN_BOX = 3;

    private final byte[] cells = new byte[LAYER * HEIGHT];
    private int eyeX, eyeY, eyeZ;

    void reset(final int x, final int y, final int z) {
        this.eyeX = x;
        this.eyeY = y;
        this.eyeZ = z;
        Arrays.fill(this.cells, UNKNOWN);
    }

    private int index(final int x, final int y, final int z) {
        final int dx = x - this.eyeX + WIDTH / 2;
        final int dy = y - this.eyeY + HEIGHT / 2;
        final int dz = z - this.eyeZ + WIDTH / 2;
        if (dx < 0 || dx >= WIDTH || dz < 0 || dz >= WIDTH || dy < 0 || dy >= HEIGHT) return -1;
        return dx + dz * WIDTH + dy * LAYER;
    }

    /**
     * Look back from the target until we meet a wall or a box already proved open. The forward
     * traversal is authoritative for unknown cells and near-ties. The grid spans at most 64 cells
     * per axis, so 1e-9 in ray time comfortably covers rounding from adding the crossing times.
     */
    byte trace(final double x, final double y, final double z, final double toX, final double toY, final double toZ) {
        final int bx = (int)Math.floor(toX), by = (int)Math.floor(toY), bz = (int)Math.floor(toZ);
        int index = this.index(bx, by, bz);
        if (index < 0) return UNKNOWN;
        final int sx = Integer.compare(this.eyeX, bx), sy = Integer.compare(this.eyeY, by), sz = Integer.compare(this.eyeZ, bz);
        int nx = Math.abs(this.eyeX - bx), ny = Math.abs(this.eyeY - by), nz = Math.abs(this.eyeZ - bz);
        final double dx = 1.0 / Math.abs(x - toX), dy = 1.0 / Math.abs(y - toY), dz = 1.0 / Math.abs(z - toZ);
        double tx = VoxelRay.first(toX, bx, sx, dx), ty = VoxelRay.first(toY, by, sy, dy), tz = VoxelRay.first(toZ, bz, sz, dz);
        // Both endpoints are in the grid, so intermediate indices need no coordinate lookups.
        for (int remaining = nx + ny + nz; remaining > 1; --remaining) {
            if (tx + 1.0e-9 < ty && tx + 1.0e-9 < tz) {
                index += sx;
                tx = --nx == 0 ? Double.POSITIVE_INFINITY : tx + dx;
            } else if (tz + 1.0e-9 < tx && tz + 1.0e-9 < ty) {
                index += sz * WIDTH;
                tz = --nz == 0 ? Double.POSITIVE_INFINITY : tz + dz;
            } else if (ty + 1.0e-9 < tx && ty + 1.0e-9 < tz) {
                index += sy * LAYER;
                ty = --ny == 0 ? Double.POSITIVE_INFINITY : ty + dy;
            } else {
                return UNKNOWN;
            }
            final byte cell = this.cells[index];
            if (cell != CLEAR) return cell;
        }
        return CLEAR;
    }

    void record(final int x, final int y, final int z, final boolean opaque) {
        final int i = this.index(x, y, z);
        if (i >= 0) this.cells[i] = opaque ? BLOCKED : CLEAR;
    }

    byte get(final int x, final int y, final int z) {
        final int i = this.index(x, y, z);
        return i < 0 ? UNKNOWN : this.cells[i];
    }

    /**
     * Every ray to a block stays inside its axis-aligned box with the eye. The boxes ending one
     * step closer on each differing axis cover that box except for the target itself. If all are
     * known open, even a solid target is visible. Only transparent targets extend the proof.
     */
    boolean visit(final int x, final int y, final int z, final boolean opaque) {
        final int i = this.index(x, y, z);
        if (i < 0) return false;
        final boolean clear = (x == this.eyeX || this.cells[i + Integer.compare(this.eyeX, x)] == OPEN_BOX)
            && (z == this.eyeZ || this.cells[i + Integer.compare(this.eyeZ, z) * WIDTH] == OPEN_BOX)
            && (y == this.eyeY || this.cells[i + Integer.compare(this.eyeY, y) * LAYER] == OPEN_BOX);
        this.cells[i] = opaque ? BLOCKED : clear ? OPEN_BOX : CLEAR;
        return clear;
    }
}
