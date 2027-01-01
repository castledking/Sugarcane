package io.papermc.paper.sugarcane;

import java.util.BitSet;
import java.util.List;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import org.jspecify.annotations.Nullable;

/** Light section zero is the padding section immediately below the build limit. */
final class UndergroundLight {
    private UndergroundLight() {}

    static void initial(final ClientboundLightUpdatePacketData data, final OreMask.Policy policy) {
        final int end = 1 + ((policy.underground - policy.minY) >> 4);
        strip(data.getSkyYMask(), data.getEmptySkyYMask(), data.getSkyUpdates(), end);
        strip(data.getBlockYMask(), data.getEmptyBlockYMask(), data.getBlockUpdates(), end);
    }

    private static void strip(final BitSet mask, final BitSet empty, final List<byte[]> updates, final int end) {
        updates.subList(0, mask.get(0, end).cardinality()).clear();
        mask.clear(0, end);
        empty.set(0, end);
    }

    /** Outgoing light packets can be shared between viewers. Copy the lists and only changed arrays. */
    static @Nullable ClientboundLightUpdatePacket filter(final ClientboundLightUpdatePacket packet, final OreMask.Policy policy,
                                              final BitSet visible, final boolean refresh) {
        final int end = 1 + ((policy.underground - policy.minY) >> 4);
        final ClientboundLightUpdatePacket result = packet.sugarcane$copy();
        final var data = result.getLightData();
        mask(data.getSkyYMask(), data.getEmptySkyYMask(), data.getSkyUpdates(), end, visible, refresh);
        mask(data.getBlockYMask(), data.getEmptyBlockYMask(), data.getBlockUpdates(), end, visible, refresh);
        if (data.getSkyYMask().isEmpty() && data.getBlockYMask().isEmpty()
            && data.getEmptySkyYMask().isEmpty() && data.getEmptyBlockYMask().isEmpty()) return null;
        return result;
    }

    private static void mask(final BitSet mask, final BitSet empty, final List<byte[]> updates, final int end,
                             final BitSet visible, final boolean refresh) {
        // A change in a fully concealed section should not produce a telltale empty update.
        // During a retraction, however, the client must discard any previously visible light.
        if (!refresh) {
            for (int i = empty.nextSetBit(0); i >= 0 && i < end; i = empty.nextSetBit(i + 1)) {
                if (!hasVisibleCell(visible, i)) empty.clear(i);
            }
        }
        int slot = 0;
        for (int i = mask.nextSetBit(0); i >= 0 && i < end; i = mask.nextSetBit(i + 1)) {
            final byte[] projected = i == 0 ? null : project(updates.get(slot), visible, (i - 1) << 12);
            if (projected == null) {
                mask.clear(i);
                if (refresh || hasVisibleCell(visible, i)) empty.set(i);
                updates.remove(slot);
            } else {
                updates.set(slot++, projected);
            }
        }
    }

    static boolean hasVisibleCell(final BitSet visible, final int lightIndex) {
        if (lightIndex == 0) return false;
        final int bit = visible.nextSetBit((lightIndex - 1) << 12);
        return bit >= 0 && bit < (lightIndex << 12);
    }

    /** The low and high nibbles may belong to different rooms. Never copy a whole byte blindly. */
    static byte @Nullable [] project(final byte[] source, final BitSet visible, final int start) {
        byte[] result = null;
        for (int p = visible.nextSetBit(start); p >= 0 && p < start + 4096; p = visible.nextSetBit(p + 1)) {
            final int index = (p - start) >> 1;
            final int value = source[index] & ((p & 1) == 0 ? 0x0f : 0xf0);
            if (value != 0) {
                if (result == null) result = new byte[2048];
                result[index] |= (byte)value;
            }
        }
        return result;
    }
}
