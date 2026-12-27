package io.papermc.paper.sugarcane;

import io.canvasmc.canvas.GlobalConfiguration;
import io.canvasmc.canvas.profiler.CanvasNetwork;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandler;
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
 * <p>Plugins that look at or change packets do so in the player's {@link io.netty.channel.ChannelPipeline}. As soon as
 * there is anything in it that the server did not put there, that player gets every packet on its own as before. The
 * counters of Canvas's profiler do not change anything, so they stay in it and are told about shared packets.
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
        private @Nullable ByteBuf buffer;

        private Writer(
            final ChannelHandlerContext prepender, final PacketEncoder<?> encoder, final @Nullable CompressionEncoder compression,
            final Consumer<Packet<?>> single, final CanvasNetwork.@Nullable Counter counter
        ) {
            this.prepender = prepender;
            this.encoder = encoder;
            this.compression = compression;
            this.threshold = compression == null ? -1 : compression.getThreshold();
            this.single = single;
            this.counter = counter;
        }

        /**
         * @param single sends one packet the usual way
         * @return null if a plugin may want to see this player's packets, or if the player is not in the game
         */
        public static @Nullable Writer open(final Channel channel, final Consumer<Packet<?>> single) {
            if (!channel.getClass().getName().startsWith("io.netty.channel.") || PacketEncoder.isWatched() || JvmProfiler.INSTANCE.isRunning()) {
                return null;
            }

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
                if (!OWN_HANDLERS.contains(handler.getClass()) && !handler.getClass().getName().startsWith("net.minecraft.network.Connection$")) {
                    return null;
                }
                if (handler instanceof final PacketEncoder<?> packetEncoder) {
                    encoder = packetEncoder;
                } else if (handler instanceof final CompressionEncoder compressionEncoder) {
                    compression = compressionEncoder;
                } else if (handler instanceof Varint21LengthFieldPrepender) {
                    prepender = handler;
                }
            }

            if (prepender == null || encoder == null || encoder.protocol() != ConnectionProtocol.PLAY) {
                return null;
            }
            return new Writer(channel.pipeline().context(prepender), encoder, compression, single, counter);
        }

        public void write(final SharedPackets shared) {
            Encoded encoded = shared.encoded;
            if (encoded == null || encoded.threshold != this.threshold) {
                // Two threads may do this at the same time. That is cheaper than waiting for each other
                shared.encoded = encoded = shared.encode(this);
            }

            for (final Object part : encoded.parts) {
                if (part instanceof final byte[] bytes) {
                    if (this.buffer != null && this.buffer.readableBytes() + bytes.length > MAX_BUFFER) {
                        this.finish();
                    }
                    if (this.buffer == null) {
                        this.buffer = this.prepender.alloc().ioBuffer(Math.max(1024, bytes.length));
                    }
                    this.buffer.writeBytes(bytes);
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

        /** Hands the collected bytes on, without flushing. */
        public void finish() {
            final ByteBuf buffer = this.buffer;
            if (buffer != null) {
                this.buffer = null;
                // This starts behind the prepender, which leaves only encryption
                if (this.compression != null) {
                    this.compression.writeCompressed(this.prepender, buffer);
                } else {
                    this.prepender.write(buffer, this.prepender.voidPromise());
                }
            }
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
