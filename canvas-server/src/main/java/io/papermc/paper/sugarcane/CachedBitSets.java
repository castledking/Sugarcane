package io.papermc.paper.sugarcane;

import java.util.BitSet;

/** One spare ore placement buffer per worker, adapted from Leaf's C2ME port. */
public final class CachedBitSets {
    private static final ThreadLocal<BitSet> SPARE = new ThreadLocal<>();
    private static final int MAX_RETAINED_BITS = 1 << 20;

    private CachedBitSets() {}

    public static BitSet borrow(final int bits) {
        final BitSet spare = SPARE.get();
        if (spare == null) {
            return new BitSet(bits);
        }
        // Nested generation on this worker must never clear a live placement's mask.
        SPARE.remove();
        spare.clear();
        return spare;
    }

    public static void release(final BitSet buffer) {
        if (buffer.size() <= MAX_RETAINED_BITS) {
            SPARE.set(buffer);
        }
    }
}
