package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import net.minecraft.server.level.ServerPlayer;

/**
 * The players around a chunk as the entity tracker needs them, in the order of their list, looked up once per tick for
 * all entities in the chunk. See {@link Viewer} for how that may be used.
 */
public final class ChunkViewers {
    /** The only state in which nothing but the distance and the entity itself matters. */
    public static final byte HAS_CHUNK = 1;
    /** See {@link Viewer#spectator} and {@link Viewer#special}. */
    public static final byte SPECTATOR = 2, SPECIAL = 4;
    /** Nothing is known about this player. */
    public static final byte UNKNOWN = 8;

    private static final double[] NONE = new double[0];

    public double[] x = NONE;
    public double[] z = NONE;
    public double[] range = NONE;
    public byte[] state = new byte[0];
    private long tick, updates;

    /**
     * Updates the cached viewer list when the chunk or its viewers change.
     *
     * @param players the players whose state is being recorded
     * @param updates how often the list changed so far
     * @param chunk   the packed chunk coordinates
     * @param tick    the current viewer snapshot identifier
     */
    public void look(final ReferenceList<ServerPlayer> players, final long updates, final long chunk, final long tick) {
        if (this.tick == tick && this.updates == updates) {
            return;
        }
        this.tick = tick;
        this.updates = updates;

        final int size = players.size();
        if (this.state.length < size) {
            final int capacity = size + (size >> 2) + 2;
            this.x = new double[capacity];
            this.z = new double[capacity];
            this.range = new double[capacity];
            this.state = new byte[capacity];
        }
        final ServerPlayer[] raw = players.getRawDataUnchecked();
        for (int i = 0; i < size; ++i) {
            final Viewer viewer = raw[i].sugarcane$viewer;
            this.x[i] = viewer.x;
            this.z[i] = viewer.z;
            this.range[i] = viewer.range;
            this.state[i] = !viewer.isFrom(tick) ? UNKNOWN : (byte) ((viewer.sentChunks.contains(chunk) ? HAS_CHUNK : 0)
                | (viewer.spectator ? SPECTATOR : 0) | (viewer.special ? SPECIAL : 0));
        }
    }
}
