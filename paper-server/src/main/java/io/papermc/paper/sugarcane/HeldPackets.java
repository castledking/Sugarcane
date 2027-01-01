package io.papermc.paper.sugarcane;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * The connections for which the entity tracker keeps {@link SharedPackets} back while it goes through all entities, see
 * {@link Connection#hold}. Confined to the server thread.
 */
public final class HeldPackets implements AutoCloseable {
    private static final ThreadLocal<HeldPackets> RESPONSES = new ThreadLocal<>();
    private final List<Connection> connections = new ArrayList<>();
    private final boolean everyoneKeepsUp;
    private final boolean responses;
    private long nextFlush;

    private HeldPackets() {
        this.responses = true;
        this.everyoneKeepsUp = false;
    }

    public HeldPackets(final List<ServerPlayer> players) {
        this.responses = false;
        boolean everyoneKeepsUp = true;
        for (final ServerPlayer player : players) {
            everyoneKeepsUp &= player.connection.lagShield.pace() == 1;
        }
        this.everyoneKeepsUp = everyoneKeepsUp;
    }

    /**
     * Paper also handles attacks outside the world tick. Collect their broadcasts only while the
     * server is draining queued packets. Nested task loops leave the outer scope in charge.
     *
     * @return the new batch, or null when already collecting responses
     */
    public static @Nullable HeldPackets beginResponses() {
        if (RESPONSES.get() != null) return null;
        final HeldPackets batch = new HeldPackets();
        RESPONSES.set(batch);
        return batch;
    }

    public static @Nullable HeldPackets responses() {
        return RESPONSES.get();
    }

    /** Check between packets so a long or continuous burst cannot postpone every write until the next tick. */
    public void flushIfDue() {
        if (!this.connections.isEmpty() && System.nanoTime() - this.nextFlush >= 0L) {
            this.release();
        }
    }

    /**
     * Whether the lag shield does not have to look at each player for now.
     *
     * @return whether all players in this batch are receiving every movement update
     */
    public boolean everyoneKeepsUp() {
        return this.everyoneKeepsUp;
    }

    public void hold(final Connection connection, final SharedPackets packets) {
        if (connection.hold(packets)) {
            if (this.responses && this.connections.isEmpty()) this.nextFlush = System.nanoTime() + 2_000_000L;
            this.connections.add(connection);
        }
    }

    private void release() {
        this.connections.forEach(Connection::releaseHeld);
        this.connections.clear();
    }

    @Override
    public void close() {
        if (this.responses) RESPONSES.remove();
        this.release();
    }
}
