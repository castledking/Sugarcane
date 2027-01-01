package io.papermc.paper.sugarcane;

import io.canvasmc.canvas.GlobalConfiguration;
import io.canvasmc.canvas.profiler.CanvasNetwork;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandler;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.flush.FlushConsolidationHandler;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketBundleUnpacker;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.util.profiling.jfr.JvmProfiler;
import org.jspecify.annotations.Nullable;

/**
 * Packets that several players get in the same order, for example everything that one entity did in a tick.
 *
 * <p>The first network thread that needs them turns them into the bytes that go over the wire, and every other player
 * gets a copy of those bytes. Without this, each player's connection encodes each packet again and allocates three
 * buffers for it, which is most of what the network threads do in a crowd.
 *
 * <p>ProtocolLib observes packet objects. PacketEvents observes uncompressed packet bodies. Share only as
 * far as the first interested handler, and use the normal path for unrecognized pipelines.
 */
public final class SharedPackets {
    /** Packets with the same bytes for every player. Text in them is noticed while encoding, see {@link #encode}. */
    private static final Set<Class<?>> SAME_FOR_ALL = Set.of(
        ClientboundMoveEntityPacket.Pos.class, ClientboundMoveEntityPacket.PosRot.class, ClientboundMoveEntityPacket.Rot.class,
        ClientboundEntityPositionSyncPacket.class, ClientboundSetEntityMotionPacket.class, ClientboundRotateHeadPacket.class,
        ClientboundMoveMinecartPacket.class, ClientboundProjectilePowerPacket.class, ClientboundSetPassengersPacket.class,
        ClientboundSetEntityLinkPacket.class, ClientboundSetEntityDataPacket.class, ClientboundSetEquipmentPacket.class,
        ClientboundUpdateAttributesPacket.class, ClientboundAnimatePacket.class, ClientboundHurtAnimationPacket.class,
        ClientboundDamageEventPacket.class, ClientboundEntityEventPacket.class, ClientboundTakeItemEntityPacket.class,
        ClientboundSoundPacket.class, ClientboundSoundEntityPacket.class, ClientboundLevelEventPacket.class,
        ClientboundBlockUpdatePacket.class, ClientboundSectionBlocksUpdatePacket.class, ClientboundBlockEventPacket.class,
        ClientboundBlockDestructionPacket.class, ClientboundSwingAnimationPacket.class, ClientboundTrackedWaypointPacket.class
    );

    private final Packet<?>[] packets;
    private volatile @Nullable Encoded encoded;
    private volatile byte @Nullable [] @Nullable [] bodies;
    private @Nullable SharedPackets unskippable;
    private int skippable;
    /** What {@link Connection} puts into its queue. It belongs to the thread that sends these packets. */
    public @Nullable Object sendAction;

    /** @param parts what to write in this order: the bytes of one or more packets, or a packet to send on its own */
    private record Encoded(int threshold, Object[] parts) {
    }

    private SharedPackets(final Packet<?>... packets) {
        this.packets = packets;
    }

    /** Whether this packet can be shared. Other packets have to be sent on their own. */
    public static boolean canShare(final Packet<?> packet) {
        return SAME_FOR_ALL.contains(packet.getClass()) && GlobalConfiguration.getInstance().networking.encodeSharedPacketsOnce;
    }

    /** All of them must be {@link #canShare shareable}. */
    public static SharedPackets of(final List<Packet<?>> packets) {
        return new SharedPackets(packets.toArray(new Packet<?>[0]));
    }

    public static SharedPackets of(final Packet<?> packet) {
        return new SharedPackets(packet);
    }

    /**
     * The same without what a player with a slow connection can do without for now. This one if there is nothing like that.
     * Only for the thread that sends these packets.
     */
    public SharedPackets unskippable() {
        SharedPackets rest = this.unskippable;
        if (rest == null) {
            for (final Packet<?> packet : this.packets) {
                this.skippable |= LagShield.skippable(packet);
            }
            this.unskippable = rest = this.skippable == 0 ? this
                : new SharedPackets(Arrays.stream(this.packets).filter(packet -> LagShield.skippable(packet) == 0).toArray(Packet<?>[]::new));
        }
        return rest;
    }

    /** What is missing in {@link #unskippable}, see {@link LagShield#skippable}. */
    public int skipped() {
        this.unskippable();
        return this.skippable;
    }

    public int size() {
        return this.packets.length;
    }

    public void forEach(final Consumer<? super Packet<?>> action) {
        for (final Packet<?> packet : this.packets) {
            action.accept(packet);
        }
    }

    public void sendTo(final ServerPlayerConnection connection) {
        this.sendTo(connection, null);
    }

    /** @param held see {@link ServerGamePacketListenerImpl#sendShared} */
    public void sendTo(final ServerPlayerConnection connection, final @Nullable HeldPackets held) {
        if (this.packets.length == 0) {
            return;
        }
        if (connection instanceof final ServerGamePacketListenerImpl listener) {
            listener.sendShared(this, held);
        } else {
            this.forEach(connection::send);
        }
    }

    /** PacketEvents may change the bytes for just one recipient. Never hand it the cached array itself. */
    private byte[][] bodies(final Writer writer, final int first) {
        final byte[][] cached = this.bodies;
        if (cached != null) {
            return cached;
        }
        final byte[][] result = new byte[this.packets.length][];
        final ByteBuf body = writer.prepender.alloc().ioBuffer(256);
        try {
            for (int i = first; i < this.packets.length; i++) {
                // Leave a hole for an object listener. Its packet may change before encoding.
                if (i > first && writer.protocol != null && writer.protocol.observes(this.packets[i])) {
                    continue;
                }
                try {
                    writer.encoder.encodeForEveryone(this.packets[i], body.clear());
                } catch (final RuntimeException individual) {
                    continue; // player-specific text or an error for the normal encoder to report
                }
                result[i] = new byte[body.readableBytes()];
                body.readBytes(result[i]);
            }
        } finally {
            body.release();
        }
        return this.bodies = result;
    }

    private Encoded encode(final Writer writer) {
        final List<Object> parts = new ArrayList<>(1);
        final ByteBuf bytes = writer.prepender.alloc().heapBuffer(64 * this.packets.length);
        final ByteBuf body = writer.prepender.alloc().ioBuffer(256);
        try {
            for (final Packet<?> packet : this.packets) {
                final int start = bytes.writerIndex();
                try {
                    writer.encoder.encodeForEveryone(packet, body.clear());
                    writer.frame(body, bytes);
                } catch (final Throwable t) {
                    // It has text that depends on the player's language, or it is broken and the usual way reports that
                    bytes.writerIndex(start);
                    addBytes(bytes, parts);
                    parts.add(packet);
                }
            }
            addBytes(bytes, parts);
        } finally {
            bytes.release();
            body.release();
        }
        return new Encoded(writer.threshold, parts.toArray());
    }

    private static void addBytes(final ByteBuf bytes, final List<Object> parts) {
        if (bytes.isReadable()) {
            final byte[] part = new byte[bytes.readableBytes()];
            bytes.readBytes(part);
            parts.add(part);
        }
    }

    /**
     * Collects the bytes for one player and writes them in one piece. Only for the network thread of that player, and
     * only until something else is written.
     */
    public static final class Writer {
        /** What the server itself puts between a packet and the network. Everything else could be a plugin's. */
        private static final Set<Class<?>> OWN_HANDLERS = Set.of(
            FlushConsolidationHandler.class, ReadTimeoutHandler.class, FlowControlHandler.class, CipherEncoder.class,
            Varint21LengthFieldPrepender.class, CompressionEncoder.class, PacketEncoder.class, PacketBundleUnpacker.class
        );
        private static final int MAX_BUFFER = 1 << 16;

        private final ChannelHandlerContext prepender;
        private final PacketEncoder<?> encoder;
        private final @Nullable CompressionEncoder compression;
        private final int threshold;
        private final Consumer<Packet<?>> single;
        private final CanvasNetwork.@Nullable Counter counter;
        private final PacketHooks.@Nullable Protocol protocol;
        private final PacketHooks.@Nullable ByteHook events;
        private @Nullable ByteBuf buffer;
        private @Nullable List<ChannelPromise> promises;

        private Writer(
            final ChannelHandlerContext prepender, final PacketEncoder<?> encoder, final @Nullable CompressionEncoder compression,
            final Consumer<Packet<?>> single, final PacketHooks.@Nullable Protocol protocol, final PacketHooks.@Nullable ByteHook events,
            final CanvasNetwork.@Nullable Counter counter
        ) {
            this.prepender = prepender;
            this.encoder = encoder;
            this.compression = compression;
            this.threshold = compression == null ? -1 : compression.getThreshold();
            this.single = single;
            this.protocol = protocol;
            this.events = events;
            this.counter = counter;
        }

        /**
         * @param single sends one packet the usual way
         * @return null unless every outbound handler is understood and the player is in the game
         */
        public static @Nullable Writer open(final Channel channel, final Consumer<Packet<?>> single) {
            if (!channel.pipeline().channel().getClass().getName().startsWith("io.netty.channel.")
                || PacketEncoder.isWatched() || JvmProfiler.INSTANCE.isRunning()) {
                return null;
            }

            ChannelHandler wire = null;
            ChannelHandler eventsHandler = null;
            ChannelHandler prepender = null;
            PacketEncoder<?> encoder = null;
            CompressionEncoder compression = null;
            CanvasNetwork.Counter counter = null;
            for (final Map.Entry<String, ChannelHandler> entry : channel.pipeline()) {
                final ChannelHandler handler = entry.getValue();
                if (!(handler instanceof ChannelOutboundHandler)) {
                    continue; // only sees what the player sends
                }
                if (handler instanceof final CanvasNetwork.Counter profiler) {
                    if (profiler.countsPackets()) {
                        counter = profiler;
                    }
                    continue;
                }
                if (handler.getClass().getName().equals(PacketHooks.WIRE)) {
                    if (wire != null || encoder == null) return null;
                    wire = handler;
                    continue;
                }
                if (handler.getClass().getName().equals(PacketHooks.EVENTS)) {
                    if (eventsHandler != null || encoder != null || prepender == null) return null;
                    eventsHandler = handler;
                    continue;
                }
                if (!OWN_HANDLERS.contains(handler.getClass()) && !handler.getClass().getName().startsWith("net.minecraft.network.Connection$")) {
                    return null;
                }
                if (handler instanceof final PacketEncoder<?> packetEncoder) {
                    if (encoder != null || prepender == null) return null;
                    encoder = packetEncoder;
                } else if (handler instanceof final CompressionEncoder compressionEncoder) {
                    if (compression != null || prepender == null || eventsHandler != null || encoder != null) return null;
                    compression = compressionEncoder;
                } else if (handler instanceof Varint21LengthFieldPrepender) {
                    if (prepender != null) return null;
                    prepender = handler;
                }
            }

            // A plugin can send more packets from its callback. Keep nested writes in the outer batch.
            if (prepender == null || encoder == null || encoder.protocol() != ConnectionProtocol.PLAY
                || (compression != null && compression.hasBatch())) {
                return null;
            }
            final PacketHooks.Protocol protocol = wire == null ? null : PacketHooks.protocol(channel, wire);
            if (protocol == null && (wire != null || channel != channel.pipeline().channel())) {
                return null;
            }
            final PacketHooks.ByteHook events = eventsHandler == null ? null : PacketHooks.events(eventsHandler, channel.pipeline().context(encoder));
            if (eventsHandler != null && events == null) {
                return null;
            }
            return new Writer(channel.pipeline().context(prepender), encoder, compression, single, protocol, events, counter);
        }

        public void write(final SharedPackets shared) {
            if (this.events != null && this.events.observes()) {
                this.collectWrites();
                byte[][] bodies = shared.bodies;
                for (int i = 0; i < shared.packets.length; i++) {
                    final Packet<?> packet = shared.packets[i];
                    // An earlier callback can register a listener for the next packet in this same group.
                    if (this.protocol != null && this.protocol.observes(packet)) {
                        this.single.accept(packet);
                        continue;
                    }
                    if (bodies == null) {
                        bodies = shared.bodies(this, i);
                    }
                    final byte[] body = bodies[i];
                    if (body == null) {
                        this.single.accept(packet);
                    } else {
                        this.events.send(body);
                        if (this.counter != null) this.counter.countSent(packet);
                    }
                }
                return;
            }
            if (this.protocol != null && this.protocol.observes(shared.packets)) {
                this.collectWrites();
                shared.forEach(this.single);
                return;
            }

            Encoded encoded = shared.encoded;
            if (encoded == null || encoded.threshold != this.threshold) {
                // Two threads may do this at the same time. That is cheaper than waiting for each other
                shared.encoded = encoded = shared.encode(this);
            }

            for (final Object part : encoded.parts) {
                if (part instanceof final byte[] bytes) {
                    this.reserve(bytes.length).writeBytes(bytes);
                } else {
                    this.finish();
                    this.single.accept((Packet<?>) part);
                }
            }

            if (this.counter != null) {
                for (final Packet<?> packet : shared.packets) {
                    if (Arrays.stream(encoded.parts).noneMatch(part -> part == packet)) { // the others passed it just now
                        this.counter.countSent(packet);
                    }
                }
            }
        }

        private ByteBuf reserve(final int bytes) {
            if (this.buffer != null && this.buffer.readableBytes() + bytes > MAX_BUFFER) {
                this.drain();
            }
            if (this.buffer == null) {
                this.buffer = this.prepender.alloc().ioBuffer(Math.max(1024, bytes));
            }
            return this.buffer;
        }

        private void collectWrites() {
            if (this.compression == null) {
                this.drain();
            } else {
                this.encoder.collectWrites(true);
                this.compression.collect(this);
            }
        }

        /**
         * Called by the compressor after the last packet listener. Only combine packets that need a zero
         * compression prefix. Leave larger writes, special promises and changes of compression to Netty.
         */
        public boolean append(final Object message, final ChannelPromise promise, final int threshold) {
            if (!(message instanceof final ByteBuf body) || threshold != this.threshold
                || (!promise.isVoid() && promise.getClass() != DefaultChannelPromise.class)) {
                return false;
            }
            final int length = body.readableBytes();
            if (length == 0 || length >= threshold || length > MAX_BUFFER - 4) {
                return false;
            }
            try {
                if (!promise.isVoid() && !promise.setUncancellable()) {
                    return true;
                }
                final ByteBuf out = this.reserve(length + 4);
                writeLength(out, length + 1);
                out.writeByte(0);
                out.writeBytes(body, body.readerIndex(), length);
                if (!promise.isVoid()) {
                    if (this.promises == null) {
                        this.promises = new ArrayList<>();
                    }
                    this.promises.add(promise);
                }
                return true;
            } finally {
                body.release();
            }
        }

        /** End collection even if the next action in this tick does not use a shared writer. */
        public void finish() {
            if (this.compression != null) {
                this.encoder.collectWrites(false);
                this.compression.collect(null);
            }
            this.drain();
        }

        /** A flush, a large packet or the end of the batch. Complete the plugin promises in wire order. */
        public void drain() {
            final ByteBuf buffer = this.buffer;
            if (buffer == null) {
                return;
            }
            this.buffer = null;
            final List<ChannelPromise> pending = this.promises;
            this.promises = null;
            if (this.compression == null) {
                this.prepender.write(buffer, this.prepender.voidPromise());
                return;
            }
            final ChannelPromise aggregate;
            if (pending == null) {
                aggregate = this.prepender.voidPromise();
            } else {
                aggregate = this.prepender.newPromise();
                aggregate.addListener((ChannelFutureListener) result -> {
                    for (final ChannelPromise promise : pending) {
                        if (result.isSuccess()) {
                            promise.trySuccess();
                        } else {
                            promise.tryFailure(result.cause());
                        }
                    }
                });
            }
            this.compression.writeCompressed(this.prepender, buffer, aggregate);
        }

        /** Adds the length, and compresses the packet if it is large enough. */
        private void frame(final ByteBuf body, final ByteBuf out) throws Exception {
            final int length = body.readableBytes();
            if (this.compression == null) {
                writeLength(out, length);
                out.writeBytes(body);
            } else if (length < this.threshold) {
                writeLength(out, length + 1);
                out.writeByte(0);
                out.writeBytes(body);
            } else {
                final ByteBuf compressed = this.compression.allocateBuffer(this.prepender, body, true);
                try {
                    this.compression.compress(this.prepender, body, compressed);
                    writeLength(out, compressed.readableBytes());
                    out.writeBytes(compressed);
                } finally {
                    compressed.release();
                }
            }
        }

        private static void writeLength(final ByteBuf out, final int length) {
            if (VarInt.getByteSize(length) > Varint21LengthFieldPrepender.MAX_VARINT21_BYTES) {
                throw new IllegalArgumentException("Packet too large: " + length);
            }
            VarInt.write(out, length);
        }
    }
}
