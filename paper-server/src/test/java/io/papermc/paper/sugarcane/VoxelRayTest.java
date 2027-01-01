package io.papermc.paper.sugarcane;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@Normal
public class VoxelRayTest {
    @Test
    public void skipsBothEndpoints() {
        final VoxelRay.Occlusion unexpected = (x, y, z) -> fail("Unexpected cell " + x + "," + y + "," + z);
        assertTrue(VoxelRay.clear(.5, .5, .5, .1, .7, .9, unexpected));
        assertTrue(VoxelRay.clear(.5, .5, .5, 1.5, .5, .5, unexpected));
        assertTrue(VoxelRay.clear(3, 0, 0, 2, 0, 0, unexpected));
    }

    @Test
    public void negativeChunksAndVerticalWalls() {
        assertFalse(VoxelRay.clear(-14.5, -3.2, 0, -17.5, -3.2, 0, (x, y, z) -> x == -16 && y == -4 && z == 0));
        assertFalse(VoxelRay.clear(0, 12, 0, 0, -4, 0, (x, y, z) -> y == 11));
        assertTrue(VoxelRay.clear(0, -4, 0, 0, 12, 0, (x, y, z) -> y == 12));
        assertFalse(VoxelRay.clear(0, 0, -17, 0, 0, 17, (x, y, z) -> z == 0));
    }

    @Test
    public void exactCornersDoNotClipAdjacentBlocks() {
        final List<Integer> hits = new ArrayList<>();
        assertTrue(VoxelRay.clear(0, 0, 0, 4, 4, 4, (x, y, z) -> {
            hits.add(x);
            return x != y || y != z;
        }));
        assertEquals(List.of(1, 2, 3), hits);
    }

    @Test
    public void endsAtFirstSolidCell() {
        assertFalse(VoxelRay.clear(.5, .5, .5, 42.5, .5, .5, (x, y, z) -> {
            assertTrue(x <= 3);
            return x == 3;
        }));
    }

    @Test
    public void randomRaysVisitTheSameCellsInReverse() {
        final SplittableRandom random = new SplittableRandom(26216);
        for (int i = 0; i < 2000; ++i) {
            final double x = random.nextDouble(-60, 60), y = random.nextDouble(-60, 60), z = random.nextDouble(-60, 60);
            final double tx = random.nextDouble(-60, 60), ty = random.nextDouble(-60, 60), tz = random.nextDouble(-60, 60);
            final List<Integer> forward = new ArrayList<>(), reverse = new ArrayList<>();
            VoxelRay.clear(x, y, z, tx, ty, tz, (a, b, c) -> !forward.add(a * 65536 + b * 256 + c));
            VoxelRay.clear(tx, ty, tz, x, y, z, (a, b, c) -> !reverse.add(a * 65536 + b * 256 + c));
            assertEquals(forward, reverse.reversed());
        }
    }
}
