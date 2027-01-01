package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import org.jspecify.annotations.Nullable;

/**
 * What the entity tracker wants to know about a player, looked up once per tick instead of once for every entity around.
 *
 * <p>The tracker uses it to find the pairs of an entity and a player for which nothing changes, which are nearly all of
 * them. It only reads here. As soon as something seems to change, it looks at everything again the usual way, and only
 * that decides. So a viewer who changes while the tracker runs, for example in an event, is noticed a tick later at worst.
 */
public final class Viewer {
    private static final AtomicLong TICKS = new AtomicLong();
    private static final LongOpenHashSet NOTHING = new LongOpenHashSet(0);

    public double x;
    public double y;
    public double z;
    /** How far this player sees, in blocks. */
    public double range;
    public LongOpenHashSet sentChunks = NOTHING;
    public boolean spectator;
    /** A plugin hides entities from this player, or shows some that others do not see. */
    public boolean special;
    public @Nullable ServerPlayerConnection connection;
    private long tick;

    /**
     * Has to be called by the thread that owns these players.
     *
     * @param players the players whose state is being recorded
     * @return what to give to {@link #isFrom}
     */
    public static long look(final List<ServerPlayer> players) {
        final long tick = TICKS.incrementAndGet();
        for (final ServerPlayer player : players) {
            player.sugarcane$viewer.look(player, TickThread.isTickThreadFor(player) ? tick : 0);
        }
        return tick;
    }

    private void look(final ServerPlayer player, final long tick) {
        this.tick = tick;
        this.x = player.getX();
        this.y = player.getY();
        this.z = player.getZ();
        this.range = PlatformHooks.get().getSendViewDistance(player) * 16;
        final RegionizedPlayerChunkLoader.PlayerChunkLoaderData chunkLoader = player.moonrise$getChunkLoader();
        this.sentChunks = chunkLoader == null ? NOTHING : chunkLoader.getSentChunksRaw();
        this.spectator = player.isSpectator();
        this.special = player.getBukkitEntity().sugarcane$hasSpecialVisibility();
        this.connection = player.connection;
    }

    /**
     * Whether all of this was looked up in the given server tick.
     *
     * @param tick the current viewer snapshot identifier
     * @return whether the snapshot belongs to this tick
     */
    public boolean isFrom(final long tick) {
        return this.tick == tick;
    }
}
