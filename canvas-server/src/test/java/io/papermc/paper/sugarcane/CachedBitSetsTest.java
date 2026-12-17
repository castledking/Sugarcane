package io.papermc.paper.sugarcane;

import java.util.BitSet;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class CachedBitSetsTest {
    @Test
    void nestedPlacementCannotClearOuterMask() {
        CachedBitSets.release(new BitSet(100));
        final BitSet outer = CachedBitSets.borrow(100);
        outer.set(77);
        final BitSet inner = CachedBitSets.borrow(100);
        assertNotSame(outer, inner);
        inner.set(99);
        CachedBitSets.release(inner);
        assertTrue(outer.get(77));
        assertFalse(outer.get(99));
        CachedBitSets.release(outer);
        final BitSet next = CachedBitSets.borrow(100);
        assertSame(outer, next);
        assertTrue(next.isEmpty());
        CachedBitSets.release(next);
    }

    @Test
    void oversizedBuffersAreDiscarded() {
        final BitSet large = new BitSet(1 << 22);
        CachedBitSets.release(large);
        assertNotSame(large, CachedBitSets.borrow(64));
    }
}
