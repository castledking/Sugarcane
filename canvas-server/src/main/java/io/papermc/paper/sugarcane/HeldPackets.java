package io.papermc.paper.sugarcane;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;

/**
 * The connections for which the entity tracker keeps {@link SharedPackets} back while it goes through all entities, see
 * {@link Connection#hold}. Belongs to one region for that time.
 */
public final class HeldPackets implements AutoCloseable {
    private final List<Connection> connections = new ArrayList<>();
    private final boolean everyoneKeepsUp;

    public HeldPackets(final List<ServerPlayer> players) {
        boolean everyoneKeepsUp = true;
        for (final ServerPlayer player : players) {
            everyoneKeepsUp &= player.connection.lagShield.pace() == 1;
        }
        this.everyoneKeepsUp = everyoneKeepsUp;
    }

    /** Whether the lag shield does not have to look at each player for now. */
    public boolean everyoneKeepsUp() {
        return this.everyoneKeepsUp;
    }

    public void hold(final Connection connection, final SharedPackets packets) {
        if (connection.hold(packets)) {
            this.connections.add(connection);
        }
    }

    @Override
    public void close() {
        this.connections.forEach(Connection::releaseHeld);
    }
}
