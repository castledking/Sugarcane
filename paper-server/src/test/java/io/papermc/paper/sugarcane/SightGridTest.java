package io.papermc.paper.sugarcane;

import java.util.SplittableRandom;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
public class SightGridTest {
    @Test
    public void wallsAreVisibleButNeverExtendTheProof() {
        final SightGrid grid = new SightGrid();
        grid.reset(-17, -60, 16);
        assertTrue(grid.visit(-17, -60, 16, false));
        assertTrue(grid.visit(-16, -60, 16, true));
        assertEquals(SightGrid.BLOCKED, grid.get(-16, -60, 16));
        assertFalse(grid.visit(-15, -60, 16, false));
        assertTrue(grid.visit(-17, -60, 15, false));
        assertFalse(grid.visit(-16, -60, 15, false));
        // The next tick, even a walk resuming at the very same eye must read the world again.
        grid.reset(-17, -60, 16);
        assertEquals(SightGrid.UNKNOWN, grid.get(-16, -60, 16));
        assertFalse(grid.visit(-17, -60, 15, false));
        assertTrue(grid.visit(-17, -60, 16, false));
        assertTrue(grid.visit(-16, -60, 16, false));
        assertTrue(grid.visit(-15, -60, 16, false));
    }

    @Test
    public void outOfBoundsFallsBackWithoutAliasing() {
        final SightGrid grid = new SightGrid();
        grid.reset(17, 4, -18);
        assertTrue(grid.visit(17, 4, -18, false));
        for (final int n : new int[] {-128, -64, 64, 128}) {
            assertFalse(grid.visit(17 + n, 4, -18, true));
            assertFalse(grid.visit(17, 4 + n, -18, true));
            assertFalse(grid.visit(17, 4, -18 + n, true));
            assertEquals(SightGrid.UNKNOWN, grid.get(17 + n, 4, -18));
            assertEquals(SightGrid.UNKNOWN, grid.get(17, 4 + n, -18));
            assertEquals(SightGrid.UNKNOWN, grid.get(17, 4, -18 + n));
        }
        assertTrue(grid.visit(17, 5, -18, false));
    }

    @Test
    public void reverseTraceDefersTiesAndExcludesEndpoints() {
        final SightGrid grid = new SightGrid();
        grid.reset(0, 0, 0);
        grid.record(0, 0, 0, true);
        grid.record(2, 0, 0, true);
        grid.record(1, 0, 0, false);
        assertTrue(grid.trace(.5, .5, .5, 2.5, .5, .5) > SightGrid.BLOCKED);
        assertEquals(SightGrid.BLOCKED, grid.trace(.5, .5, .5, 3.5, .5, .5));
        assertEquals(SightGrid.UNKNOWN, grid.trace(.5, .5, .5, 2.5, .5, 2.5));
        assertEquals(SightGrid.UNKNOWN, grid.trace(.5, .5, .5, 2.5, .5, 2.5 + 1.0e-12));
        assertEquals(SightGrid.UNKNOWN, grid.trace(.5, .5, .5, 32.5, .5, .5));
        assertEquals(SightGrid.UNKNOWN, grid.trace(.5, .5, .5, .5, 8.5, .5));
    }

    @Test
    public void cachedRaysMatchForwardTraversalIncludingCorners() {
        final SightGrid grid = new SightGrid();
        final SplittableRandom random = new SplittableRandom(264102);
        final boolean[][][] wall = new boolean[64][16][64];
        for (int run = 0; run < 12; run++) {
            final int x = run % 2 == 0 ? 29_000_000 : -17, y = run - 64, z = -29_000_000;
            final double ex = x + (run % 3 == 0 ? .5 : random.nextDouble());
            final double ey = y + (run % 3 == 0 ? .5 : random.nextDouble());
            final double ez = z + (run % 3 == 0 ? .5 : random.nextDouble());
            final VoxelRay.Occlusion world = (a, b, c) -> wall[a - x + 32][b - y + 8][c - z + 32];
            grid.reset(x, y, z);
            for (int i = 0; i < 64; i++) for (int j = 0; j < 16; j++) for (int k = 0; k < 64; k++) {
                wall[i][j][k] = random.nextInt(40) == 0;
                grid.record(x + i - 32, y + j - 8, z + k - 32, wall[i][j][k]);
            }
            for (int i = 0; i < 2000; i++) {
                final double a = x + random.nextInt(-32, 32) + ((i & 1) == 0 ? .01 : .99);
                final double b = y + random.nextInt(-8, 8) + ((i & 2) == 0 ? .01 : .99);
                final double c = z + random.nextInt(-32, 32) + ((i & 4) == 0 ? .01 : .99);
                final byte result = grid.trace(ex, ey, ez, a, b, c);
                if (result != SightGrid.UNKNOWN) {
                    assertEquals(VoxelRay.clear(ex, ey, ez, a, b, c, world), result != SightGrid.BLOCKED);
                }
            }
        }
    }

    @Test
    public void shortcutAgreesWithRaysInAllOctants() {
        final SplittableRandom random = new SplittableRandom(264101);
        final SightGrid grid = new SightGrid();
        int skipped = 0, fallback = 0;
        for (int pass = 0; pass < 64; pass++) {
            final int x = random.nextInt(-50, 50), y = random.nextInt(-60, 40), z = random.nextInt(-50, 50);
            final int sx = (pass & 1) == 0 ? 1 : -1, sy = (pass & 2) == 0 ? 1 : -1, sz = (pass & 4) == 0 ? 1 : -1;
            final double eyeX = x + random.nextDouble(), eyeY = y + random.nextDouble(), eyeZ = z + random.nextDouble();
            final boolean[][][] wall = new boolean[12][8][12];
            final VoxelRay.Occlusion world = (a, b, c) -> wall[(a - x) * sx][(b - y) * sy][(c - z) * sz];
            final VoxelRay.Occlusion cached = (a, b, c) -> {
                final byte value = grid.get(a, b, c);
                return value == SightGrid.UNKNOWN ? world.opaque(a, b, c) : value == SightGrid.BLOCKED;
            };
            grid.reset(x, y, z);
            for (int i = 0; i < 12; i++) for (int j = 0; j < 8; j++) for (int k = 0; k < 12; k++) {
                final int a = x + i * sx, b = y + j * sy, c = z + k * sz;
                wall[i][j][k] = pass >= 8 && random.nextInt(12) == 0;
                final boolean proven = grid.visit(a, b, c, wall[i][j][k]);
                if (proven) ++skipped;
                else ++fallback;
                final double tx = a + .5, ty = b + .5, tz = c + .5;
                final byte trace = grid.trace(eyeX, eyeY, eyeZ, tx, ty, tz);
                final boolean visible = trace == SightGrid.UNKNOWN
                    ? VoxelRay.clear(eyeX, eyeY, eyeZ, tx, ty, tz, cached) : trace != SightGrid.BLOCKED;
                assertEquals(VoxelRay.clear(eyeX, eyeY, eyeZ, tx, ty, tz, world), proven || visible);
            }
        }
        assertTrue(skipped >= 8 * 12 * 8 * 12);
        assertTrue(fallback > 0);
    }
}
