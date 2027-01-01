package io.papermc.paper.sugarcane;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.epoll.EpollChannelOption;
import io.netty.channel.epoll.EpollSocketChannel;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.entity.EquipmentSlot;
import org.jspecify.annotations.Nullable;

/**
 * Keeps data from piling up for a player whose connection cannot keep up. Without this, everything the server sends waits
 * in its memory in order, so the player sees an ever older world and times out in the end.
 *
 * <p>These give way, and the player still ends up with the right world:
 * <ul>
 * <li>Chunks stay in the server's list until the connection has room for them. Everything that has not left yet counts,
 * so this is also the most that one player can fill of the server's memory when the network threads are busy.
 * <li>Moves and equipment of entities are sent less often. What is skipped is replaced by the entity's position and the
 * latest equipment, see {@code ChunkMap.TrackedEntity}. Entities next to the player are the last to be slowed down.
 * <li>The locator bar is updated less often.
 * <li>Arm swings, and with a very slow connection also sounds and particles from further away, are left out. They would
 * come too late to mean anything.
 * </ul>
 * Everything else is sent as always.
 *
 * <p>To find out how long data waits, an empty message goes the same way as the packets, from the server thread to the
 * network. So this also notices when the network threads cannot keep up, although the player's connection could. Behind a
 * proxy or a tunnel, which takes everything at once, only the player's answers to keep-alive packets tell. That is slower.
 *
 * <p>Except for {@link Probe}, everything belongs to the thread that ticks the player.
 */
public final class LagShield {
    /** What an entity's viewer missed, see {@link #skippable}. Bits below these are equipment slots. */
    public static final int MISSED_MOVE = 1 << 30, MISSED_SWING = 1 << 29;
    /** A position is much larger than a move, so sending one every other tick would save nothing. */
    public static final int FIRST_PACE = 4;
    static final int SLOWEST_PACE = 32;
    /** About what a chunk needs on the way to the player, until the first ones were sent. */
    static final int CHUNK_BYTES = 16 << 10;
    static final int FIRST_ROOM = 8 * CHUNK_BYTES, MOST_ROOM = 64 * CHUNK_BYTES;
    /** Moves of entities. A position sync replaces all of them. */
    private static final Set<Class<?>> MOVES = Set.of(
        ClientboundMoveEntityPacket.Pos.class, ClientboundMoveEntityPacket.PosRot.class, ClientboundMoveEntityPacket.Rot.class,
        ClientboundEntityPositionSyncPacket.class, ClientboundRotateHeadPacket.class, ClientboundSetEntityMotionPacket.class
    );
    private static final long MILLIS = 1_000_000L;
    /** When data waits longer than this, moves get fewer. When it waits less than the second one for a while, they get more. */
    static final long LONG_WAIT = 250 * MILLIS, SHORT_WAIT = 100 * MILLIS;
    /** When data waits longer than this, new moves would come too late anyway, and there are none until it is less. */
    private static final long TOO_LONG = 1_000 * MILLIS;
    /** Players far away need some time to answer, and a game that is loading does not answer for a while either. */
    private static final long LATE_ANSWER = 1_500 * MILLIS, VERY_LATE_ANSWER = 5_000 * MILLIS;
    private static final long SLOWER_AFTER = 500 * MILLIS, FASTER_AFTER = 2_000 * MILLIS, MOST_PATIENCE = 32_000 * MILLIS;
    private static final int PROBE_TICKS = 5;
    /** The operating system gets this many bytes ahead of what it can send. */
    private static final long AHEAD_BYTES = 16 << 10;
    private static final Set<SoundSource> SHORT_SOUNDS = Set.of(
        SoundSource.WEATHER, SoundSource.BLOCKS, SoundSource.HOSTILE, SoundSource.NEUTRAL, SoundSource.PLAYERS, SoundSource.AMBIENT
    );
    /** From this pace on, sounds and particles are left out. */
    private static final int NO_EFFECTS_PACE = 8;
    /** Longer than any player stays that far behind. */
    private static final int NO_MOVES_PACE = 1 << 20;
    private static final double NEAR = 8.0;
    /** Compression makes chunks smaller by about this much. */
    private static final int COMPRESSION = 4;
    /** Less than this says nothing about how fast the connection is. */
    private static final int ENOUGH_BYTES = CHUNK_BYTES / 2;
    /** Chunks may fill the connection for this long. At least a tick, and well below {@link #LONG_WAIT} so moves stay as they are. */
    private static final double CHUNK_SECONDS = 0.1;

    /** For all players since the server started. */
    private static final LongAdder UPDATES = new LongAdder(), CATCH_UPS = new LongAdder(), EFFECTS = new LongAdder(), CHUNK_WAITS = new LongAdder();

    private final Connection connection;
    private @Nullable Probe probe;
    private int ticksSinceProbe;
    private long lastTick, wait, unsent, unanswered;
    private int pace = 1;
    private long paceChanged, lastBusy, patience = FASTER_AFTER;
    private int room = FIRST_ROOM;
    private long chunksSent, updatesLeftOut;
    /** Bytes of all chunks so far, and of those that have left. The second one belongs to the network thread. */
    private long allChunks;
    private volatile long chunksLeft;
    private double chunkBytes = CHUNK_BYTES;
    private boolean roomUsed;
    private final boolean compressed;

    public LagShield(final Connection connection, final boolean compressed) {
        this.connection = connection;
        this.compressed = compressed;
    }

    /**
     * Linux takes up to 4 MB from the server before the connection has sent any of it, and nobody could tell that it is
     * waiting there. This leaves it with the server. For new connections, before anything is sent.
     *
     * @param channel the outbound network channel
     */
    public static void keepDataVisible(final Channel channel) {
        if (channel instanceof EpollSocketChannel && GlobalConfiguration.get().sugarcaneNetworking.lagShield) {
            try {
                channel.config().setOption(EpollChannelOption.TCP_NOTSENT_LOWAT, AHEAD_BYTES);
            } catch (ChannelException _) {
                // Not every system has this. Late answers still tell
            }
        }
    }

    /**
     * What a viewer of an entity misses without this packet, or 0 if every viewer has to get it.
     *
     * @param packet the packet being considered
     * @return the missed update mask, or zero for a required packet
     */
    public static int skippable(final Packet<?> packet) {
        if (MOVES.contains(packet.getClass())) {
            return MISSED_MOVE;
        } else if (packet instanceof final ClientboundSetEquipmentPacket equipment) {
            int slots = 0;
            for (final var slot : equipment.getSlots()) {
                slots |= 1 << slot.getFirst().ordinal();
            }
            return slots;
        } else if (packet instanceof final ClientboundEntityEventPacket event && event.getEventId() == EntityEvent.SWAP_HANDS) {
            return 1 << EquipmentSlot.MAINHAND.ordinal() | 1 << EquipmentSlot.OFFHAND.ordinal(); // only right for viewers who know both items
        }
        return packet instanceof ClientboundSwingAnimationPacket ? MISSED_SWING : 0;
    }

    /**
     * Whether this is a sound that means nothing when it comes late.
     *
     * @param packet the packet being considered
     * @return whether a late sound would no longer be useful
     */
    public static boolean isShortSound(final Packet<?> packet) {
        return packet instanceof final ClientboundSoundPacket sound ? SHORT_SOUNDS.contains(sound.getSource())
            : packet instanceof final ClientboundSoundEntityPacket entitySound && SHORT_SOUNDS.contains(entitySound.getSource());
    }

    /**
     * Whether something is so close that the player should get to know everything about it for as long as possible.
     *
     * @param distanceSquared squared distance from the player in blocks
     * @return whether the update is within the nearby range
     */
    public static boolean isNear(final double distanceSquared) {
        return distanceSquared < NEAR * NEAR;
    }

    /**
     * Has to run once per tick, before anything is sent.
     *
     * @param unanswered how long the player has not answered the oldest keep-alive packet
     */
    public void tick(final long unanswered) {
        final Channel channel = this.connection.channel;
        // Players that plugins make up have connections without a network
        final Channel.Unsafe unsafe = channel == null || channel instanceof EmbeddedChannel ? null : channel.unsafe();
        final ChannelOutboundBuffer buffer = unsafe == null ? null : unsafe.outboundBuffer();
        if (buffer == null || !GlobalConfiguration.get().sugarcaneNetworking.lagShield) {
            this.lastTick = 0;
            this.wait = this.unsent = this.unanswered = 0;
            this.pace = 1;
            return;
        }

        final long now = System.nanoTime();
        final long unsent = buffer.totalPendingWriteBytes();
        Probe probe = this.probe;
        if (probe != null && probe.took >= 0) {
            this.arrived(probe.took, probe.ahead, probe.roomWasUsed);
            this.probe = probe = null;
        }
        this.tick(now, unsent, probe == null ? 0 : now - probe.sent, probe == null ? 0 : probe.ahead, unanswered);
        if (probe == null && (unsent > 0 || this.roomUsed || ++this.ticksSinceProbe >= PROBE_TICKS)) {
            this.ticksSinceProbe = 0;
            this.probe = probe = new Probe(channel, now, this.takeRoomUsed(), this.allChunks);
            channel.eventLoop().execute(probe);
        }
    }

    // Whether chunks used all the room since the last time.
    boolean takeRoomUsed() {
        final boolean used = this.roomUsed;
        this.roomUsed = false;
        return used;
    }

    // The delay includes the bytes queued ahead of the probe. Only grow the allowance if the last one was used.
    void arrived(final long took, final long ahead, final boolean roomWasUsed) {
        this.wait = took;
        if (took <= SHORT_WAIT / 2) {
            if (roomWasUsed) {
                this.room = Math.min(MOST_ROOM, this.room * 2);
            }
        } else if (ahead >= ENOUGH_BYTES) {
            this.room = roomFor(took, ahead);
        }
    }

    private static int roomFor(final long took, final long ahead) {
        return (int) Math.clamp((long) (ahead / (took / 1e9) * CHUNK_SECONDS), CHUNK_BYTES, MOST_ROOM);
    }

    // Age is the time spent waiting for the probe. Ahead counts bytes still queued before it.
    void tick(final long now, final long unsent, final long age, final long ahead, final long unanswered) {
        if (age > SHORT_WAIT / 2 && ahead >= ENOUGH_BYTES) {
            this.room = Math.min(this.room, roomFor(age, ahead)); // it is this slow at best
        }
        this.lastTick = now;
        this.unsent = unsent;
        this.chunksSent = 0;
        this.wait = Math.max(this.wait, unanswered > LATE_ANSWER ? Math.max(age, unanswered) : age);
        this.unanswered = unanswered;
        if (this.wait > SHORT_WAIT) {
            this.lastBusy = now;
        }

        if (this.wait > LONG_WAIT) {
            if (this.pace < SLOWEST_PACE && now - this.paceChanged >= SLOWER_AFTER) {
                if (this.pace == 1) {
                    // It just went back to normal and that was too much. Try it again later each time
                    final boolean tooEarly = this.paceChanged != 0 && now - this.paceChanged < 2 * FASTER_AFTER;
                    this.patience = tooEarly ? Math.min(MOST_PATIENCE, 2 * this.patience) : FASTER_AFTER;
                }
                this.pace = this.pace == 1 ? FIRST_PACE : 2 * this.pace;
                this.paceChanged = now;
            }
        } else if (this.pace > 1 && now - Math.max(this.lastBusy, this.paceChanged) >= (this.pace == FIRST_PACE ? this.patience : FASTER_AFTER)) {
            this.pace = this.pace == FIRST_PACE ? 1 : this.pace / 2;
            this.paceChanged = now;
        }
    }

    /**
     * Moves of an entity are sent every so many ticks. 1 is the normal way, without any position syncs.
     *
     * @return ticks between movement updates
     */
    public int pace() {
        return this.pace > 1 && this.wait > TOO_LONG ? NO_MOVES_PACE : this.pace;
    }

    /**
     * Whether to leave out a sound or particle at this distance. Other regions may ask, and get an old answer.
     *
     * @param distanceSquared squared distance from the player in blocks
     * @return whether this effect should be skipped
     */
    public boolean leavesOutEffect(final double distanceSquared) {
        if (this.pace < NO_EFFECTS_PACE || isNear(distanceSquared)) {
            return false;
        }
        EFFECTS.increment();
        return true;
    }

    /** This player does not get some packets about an entity. */
    public void leftOutUpdate() {
        this.updatesLeftOut++;
        UPDATES.increment();
    }

    /** This player gets an entity's position or equipment instead of everything that was left out before. */
    public void caughtUp() {
        CATCH_UPS.increment();
    }

    /** There are chunks for this player, but no {@link #chunkRoom}. */
    public void chunksHaveToWait() {
        CHUNK_WAITS.increment();
    }

    /**
     * How often this player did not get something about an entity, see {@link #counts}.
     *
     * @return the number of updates skipped for this player
     */
    public long updatesLeftOut() {
        return this.updatesLeftOut;
    }

    /**
     * What the shield did for all players since the server started, for diagnostics and benchmarks.
     *
     * @return cumulative counters for all players
     */
    public static Map<String, Long> counts() {
        return Map.of("updates left out", UPDATES.sum(), "catch-ups", CATCH_UPS.sum(), "effects left out", EFFECTS.sum(), "ticks chunks waited", CHUNK_WAITS.sum());
    }

    /**
     * How long data waited lately before it left, in milliseconds.
     *
     * @return the last observed delay in milliseconds
     */
    public long waitMillis() {
        return this.wait / MILLIS;
    }

    /**
     * How many chunks may be sent now.
     *
     * @return the current chunk allowance
     */
    public long chunkRoom() {
        if (this.lastTick == 0) {
            return Long.MAX_VALUE; // off, or not a real player
        }
        final long room = this.unanswered > VERY_LATE_ANSWER ? 0 : this.unanswered > LATE_ANSWER ? CHUNK_BYTES : this.room;
        // Most of it is counted twice, first as a chunk and then as bytes that wait for the connection
        final long left = room - Math.max(this.unsent + this.chunksSent, this.allChunks - this.chunksLeft);
        return left <= 0 ? 0 : (long) Math.ceil(left / this.chunkBytes);
    }

    /**
     * Records a chunk write and reserves room until it leaves the connection.
     *
     * @param bytes the size of the chunk before compression
     * @return has to be told when the chunk has left
     */
    public ChannelFutureListener chunkSent(final int bytes) {
        final int size = this.compressed ? bytes / COMPRESSION : bytes;
        this.chunksSent += size;
        final long all = this.allChunks += size;
        this.chunkBytes = Math.max(1_024, this.chunkBytes * 0.75 + size * 0.25);
        this.roomUsed |= this.chunkRoom() == 0;
        return future -> this.left(all);
    }

    // On the network thread, record the cumulative byte count after the last completed chunk.
    void left(final long chunks) {
        this.chunksLeft = Math.max(this.chunksLeft, chunks);
    }

    long allChunks() {
        return this.allChunks;
    }

    /** An empty message that measures how long it takes to get through. */
    private final class Probe implements Runnable, ChannelFutureListener {
        private final Channel channel;
        private final long sent;
        private final boolean roomWasUsed;
        private final long chunks;
        private volatile long ahead;
        private volatile long took = -1;

        private Probe(final Channel channel, final long sent, final boolean roomWasUsed, final long chunks) {
            this.channel = channel;
            this.sent = sent;
            this.roomWasUsed = roomWasUsed;
            this.chunks = chunks;
        }

        @Override
        public void run() {
            final CompressionEncoder compression = this.channel.pipeline().get(CompressionEncoder.class);
            if (compression != null) {
                compression.whenWritten(this::send); // chunks may still be on a worker thread
            } else {
                this.send();
            }
        }

        private void send() {
            final ChannelOutboundBuffer buffer = this.channel.unsafe().outboundBuffer();
            if (buffer == null) {
                this.took = 0; // closed
                return;
            }
            this.ahead = buffer.totalPendingWriteBytes();
            // Goes past everything that changes packets, straight behind the bytes that are waiting
            this.channel.unsafe().write(Unpooled.EMPTY_BUFFER, this.channel.newPromise().addListener(this));
            this.channel.unsafe().flush();
        }

        @Override
        public void operationComplete(final ChannelFuture future) {
            LagShield.this.left(this.chunks); // also when a plugin took some of them, which nobody tells
            this.took = System.nanoTime() - this.sent;
        }
    }
}
