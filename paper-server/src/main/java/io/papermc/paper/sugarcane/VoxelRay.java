package io.papermc.paper.sugarcane;

/** Traverse whole voxels between two points, excluding the eye and target cells. */
final class VoxelRay {
    private VoxelRay() {
    }

    interface Occlusion {
        boolean opaque(int x, int y, int z);
    }

    static boolean clear(final double x, final double y, final double z, final double toX, final double toY, final double toZ,
                         final Occlusion cells) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
        final int ex = (int) Math.floor(toX), ey = (int) Math.floor(toY), ez = (int) Math.floor(toZ);
        final int sx = Integer.compare(ex, ix), sy = Integer.compare(ey, iy), sz = Integer.compare(ez, iz);
        final double dx = 1.0 / Math.abs(toX - x), dy = 1.0 / Math.abs(toY - y), dz = 1.0 / Math.abs(toZ - z);
        double tx = first(x, ix, sx, dx), ty = first(y, iy, sy, dy), tz = first(z, iz, sz, dz);
        while (ix != ex || iy != ey || iz != ez) {
            // At an edge or corner, cross all tied boundaries together.
            final double next = tx < ty ? tx : ty;
            final double t = next < tz ? next : tz;
            if (tx == t) {
                ix += sx;
                tx = ix == ex ? Double.POSITIVE_INFINITY : tx + dx;
            }
            if (ty == t) {
                iy += sy;
                ty = iy == ey ? Double.POSITIVE_INFINITY : ty + dy;
            }
            if (tz == t) {
                iz += sz;
                tz = iz == ez ? Double.POSITIVE_INFINITY : tz + dz;
            }
            if ((ix != ex || iy != ey || iz != ez) && cells.opaque(ix, iy, iz)) {
                return false;
            }
        }
        return true;
    }

    static double first(final double p, final int cell, final int step, final double delta) {
        return step == 0 ? Double.POSITIVE_INFINITY : (step > 0 ? cell + 1.0 - p : p - cell) * delta;
    }
}
