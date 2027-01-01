package io.papermc.paper.sugarcane;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.handler.codec.EncoderException;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.papermc.crumple.Crumple;
import io.papermc.crumple.CrumpleOptions;
import io.papermc.paper.adventure.PaperAdventure;
import io.papermc.paper.util.MCUtil;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.phys.Vec3;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** Players have to receive exactly the same bytes from shared packets as from single ones. */
@Normal
public class SharedPacketsTest {
    static {
        Crumple.load(CrumpleOptions.defaults()); // as the server does when it starts
    }

    private static final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(3, new DefaultThreadFactory("players", true), LocalIoHandler.newFactory());

    /** A player: the server's connection, and everything that arrived on the other side. */
    static final class Player implements AutoCloseable {
        final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private final Channel client;

        Player(final int threshold, final Locale locale, final boolean encrypted) throws Exception {
            final LocalAddress address = new LocalAddress(SharedPacketsTest.class);
            final Channel server = new ServerBootstrap().group(group).channel(LocalServerChannel.class).childHandler(new ChannelInitializer<Channel>() {
                @Override
                protected void initChannel(final Channel channel) {
                    channel.attr(PaperAdventure.LOCALE_ATTRIBUTE).set(locale);
                    Connection.configureSerialization(channel.pipeline(), PacketFlow.SERVERBOUND, false, null);
                    Player.this.connection.configurePacketHandler(channel.pipeline());
                }
            }).bind(address).sync().channel();
            this.client = new Bootstrap().group(group).channel(LocalChannel.class).handler(new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(final ChannelHandlerContext ctx, final Object message) {
                    final ByteBuf buffer = (ByteBuf) message;
                    final byte[] bytes = new byte[buffer.readableBytes()];
                    buffer.readBytes(bytes).release();
                    synchronized (Player.this.received) {
                        Player.this.received.writeBytes(bytes);
                    }
                }
            }).connect(server.localAddress()).sync().channel();
            for (int i = 0; i < 500 && (this.connection.channel == null || !this.connection.isConnected()); i++) {
                Thread.sleep(10);
            }
            this.connection.setupOutboundProtocol(GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY)));
            this.connection.setupCompression(threshold, true);
            if (encrypted) {
                final SecretKeySpec key = new SecretKeySpec(new byte[16], "AES");
                final IvParameterSpec iv = new IvParameterSpec(new byte[16]);
                this.connection.setEncryptionKey(key, iv, key, iv);
            }
        }

        @Override
        public void close() throws Exception {
            this.client.close().sync();
            this.connection.channel.closeFuture().sync();
        }

        byte[] received() throws Exception {
            this.connection.flushChannel();
            return this.receivedWithoutFlushing();
        }

        byte[] receivedWithoutFlushing() throws Exception {
            for (int i = 0; i < 3; i++) { // The queue, the channel and the other side are different tasks
                this.connection.channel.eventLoop().submit(() -> {
                }).sync();
                this.client.eventLoop().submit(() -> {
                }).sync();
            }
            synchronized (this.received) {
                final byte[] bytes = this.received.toByteArray();
                this.received.reset();
                return bytes;
            }
        }
    }

    static List<Packet<?>> packets(final int entity) {
        final List<Packet<?>> packets = new ArrayList<>();
        packets.add(new ClientboundSetEntityMotionPacket(entity, new Vec3(.25, -.5, 1)));
        packets.add(new ClientboundMoveEntityPacket.Rot(entity, (byte) 3, (byte) 4, true));
        packets.add(new ClientboundSetEntityDataPacket(entity, List.of(
            new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BYTE, (byte) 2),
            new SynchedEntityData.DataValue<>(4, EntityDataSerializers.STRING, "long enough to be compressed ".repeat(entity % 3 * 10 + 1)))));
        packets.add(new ClientboundLevelEventPacket(2001, new BlockPos(entity, 64, -entity), 9, false));
        return packets;
    }

    private static void sendSingle(final Player player, final List<Packet<?>> packets) {
        packets.forEach(packet -> player.connection.send(packet, null, false));
    }

    private static void sendToAll(final Packet<?> packet, final Player... players) {
        for (final Player player : players) {
            player.connection.send(packet, null, false);
        }
    }

    private static void sendShared(final SharedPackets packets, final Player... players) {
        for (final Player player : players) {
            player.connection.sendShared(packets, false);
        }
    }

    private static byte[] readBurst(final Player player, final int minimum) throws Exception {
        // LocalChannel can split a single flush across several read tasks on the client.
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < 100 && bytes.size() < minimum; i++) {
            bytes.writeBytes(player.received());
        }
        Assertions.assertTrue(bytes.size() >= minimum, "Only received " + bytes.size() + " bytes");
        return bytes.toByteArray();
    }

    /** PacketEvents gives each write its own future. The final bytes and the completion order must both survive batching. */
    @Test
    public void collectAfterListeners() throws Exception {
        for (final boolean encryption : new boolean[]{false, true}) {
            try (final Player normal = new Player(256, Locale.ENGLISH, encryption);
                 final Player watched = new Player(256, Locale.ENGLISH, encryption)) {
                final List<Integer> expected = new ArrayList<>(), completed = new CopyOnWriteArrayList<>();
                for (final Player player : List.of(normal, watched)) {
                    final Channel channel = player.connection.channel;
                    channel.eventLoop().submit(() -> {
                        final CompressionEncoder compression = channel.pipeline().get(CompressionEncoder.class);
                        final ChannelHandlerContext encoder = channel.pipeline().context(PacketEncoder.class);
                        final SharedPackets.Writer writer = SharedPackets.Writer.open(channel, packet -> Assertions.fail());
                        Assertions.assertNotNull(writer);
                        if (player == watched) {
                            compression.collect(writer);
                            Assertions.assertNull(SharedPackets.Writer.open(channel, packet -> Assertions.fail()));
                        }
                        try {
                            for (int i = 0; i < 500; i++) {
                                final int id = i;
                                final int length = i == 410 ? 256 : 193;
                                final ByteBuf bytes = Unpooled.buffer(length).writeInt(id).writeZero(length - 4);
                                final ChannelPromise sent = channel.newPromise();
                                sent.addListener(result -> (player == watched ? completed : expected).add(result.isSuccess() ? id : -1));
                                encoder.write(bytes, sent);
                                if (i == 4) {
                                    Assertions.assertFalse(sent.isDone());
                                    channel.flush();
                                }
                            }
                        } finally {
                            writer.finish();
                        }
                        Assertions.assertFalse(compression.hasBatch());
                    }).sync();
                }
                // 499 small frames, each with a two-byte length and a zero compression prefix, plus one compressed frame.
                final byte[] bytes = readBurst(normal, 499 * (193 + 3) + 1);
                Assertions.assertArrayEquals(bytes, readBurst(watched, bytes.length));
                Assertions.assertEquals(500, expected.size());
                Assertions.assertFalse(expected.contains(-1));
                Assertions.assertEquals(expected, completed);
            }
        }
    }

    @Test
    public void failedWriteFailsAllCollectedPromises() throws Exception {
        try (final Player player = new Player(256, Locale.ENGLISH, false)) {
            final Channel channel = player.connection.channel;
            channel.eventLoop().submit(() -> {
                final SharedPackets.Writer writer = SharedPackets.Writer.open(channel, packet -> Assertions.fail());
                Assertions.assertNotNull(writer);
                final ChannelPromise first = channel.newPromise(), second = channel.newPromise();
                final Exception failure = new Exception("Write failed");
                final List<Integer> sizes = new ArrayList<>();
                channel.pipeline().addFirst(new ChannelOutboundHandlerAdapter() {
                    @Override
                    public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
                        final ByteBuf bytes = (ByteBuf) message;
                        sizes.add(bytes.readableBytes());
                        bytes.release();
                        promise.setFailure(failure);
                    }
                });
                final ChannelHandlerContext encoder = channel.pipeline().context(PacketEncoder.class);
                channel.pipeline().get(CompressionEncoder.class).collect(writer);
                encoder.write(Unpooled.buffer(1).writeByte(1), first);
                encoder.write(Unpooled.buffer(1).writeByte(2), second);
                Assertions.assertTrue(sizes.isEmpty());
                writer.finish();
                Assertions.assertEquals(List.of(6), sizes);
                Assertions.assertSame(failure, first.cause());
                Assertions.assertSame(failure, second.cause());
            }).sync();
        }
    }

    @Test
    public void sameBytes() throws Exception {
        for (final int threshold : new int[]{-1, 0, 1, 64, 256}) {
            for (final boolean encrypted : new boolean[]{false, true}) {
                final Player single = new Player(threshold, Locale.ENGLISH, encrypted), shared = new Player(threshold, Locale.ENGLISH, encrypted),
                    flushing = new Player(threshold, Locale.ENGLISH, encrypted);
                for (int entity = 0; entity < 90; entity++) {
                    final List<Packet<?>> packets = packets(entity);
                    final SharedPackets once = SharedPackets.of(packets);
                    sendSingle(single, packets);
                    sendShared(once, shared);
                    flushing.connection.sendShared(once, entity % 7 == 0);
                    if (entity % 9 == 0) { // Something else comes in between
                        sendToAll(new ClientboundLevelEventPacket(1000 + entity, BlockPos.ZERO, 0, true), single, shared, flushing);
                    }
                }
                final byte[] expected = single.received();
                Assertions.assertTrue(expected.length > 2000);
                Assertions.assertArrayEquals(expected, shared.received(), "threshold " + threshold + ", encrypted " + encrypted);
                Assertions.assertArrayEquals(expected, flushing.received(), "flushing, threshold " + threshold + ", encrypted " + encrypted);
            }
        }
    }

    /** The entity tracker keeps packets back until it is done, unless the same thread sends something else first. */
    @Test
    public void heldPacketsStayInOrder() throws Exception {
        final Player single = new Player(256, Locale.ENGLISH, false), holding = new Player(256, Locale.ENGLISH, false), elsewhere = new Player(256, Locale.ENGLISH, false);
        for (int tick = 0; tick < 30; tick++) {
            boolean first = true;
            for (int entity = 0; entity < 40; entity++) {
                final List<Packet<?>> packets = packets(entity);
                final SharedPackets once = SharedPackets.of(packets);
                sendSingle(single, packets);
                Assertions.assertEquals(first, holding.connection.hold(once));
                first = false;
                // Other threads do not have to wait, and do not touch what this one keeps back
                if (entity == 20) {
                    final Thread thread = new Thread(() -> elsewhere.connection.send(packets.getFirst(), null, true));
                    thread.start();
                    thread.join();
                }
                if (entity % 11 == 3) {
                    final Packet<?> other = new ClientboundLevelEventPacket(1000 + entity, BlockPos.ZERO, tick, true);
                    sendToAll(other, single);
                    switch (entity % 3) {
                        case 0 -> holding.connection.send(other, null, false);
                        case 1 -> holding.connection.send(other);
                        default -> holding.connection.sendShared(SharedPackets.of(other), false);
                    }
                    first = entity % 3 != 2; // adjacent shared groups stay together on Paper
                }
            }
            if (tick % 2 == 0) {
                holding.connection.releaseHeld();
                holding.connection.releaseHeld(); // there is nothing left
            } // otherwise received() flushes
            final byte[] expected = single.received();
            Assertions.assertTrue(expected.length > 2000);
            Assertions.assertArrayEquals(expected, holding.received(), "tick " + tick);
        }
        Assertions.assertTrue(elsewhere.received().length > 0);

        // Nothing is kept for a player who left
        holding.close();
        Assertions.assertTrue(holding.connection.hold(SharedPackets.of(packets(1))));
        holding.connection.releaseHeld();
        Assertions.assertTrue(holding.connection.hold(SharedPackets.of(packets(1))));
        holding.connection.releaseHeld();
    }

    @Test
    public void responseBatchFlushesBeforeSleepAndDuringLongBursts() throws Exception {
        try (final Player expected = new Player(256, Locale.ENGLISH, false);
             final Player actual = new Player(256, Locale.ENGLISH, false)) {
            final List<Packet<?>> first = packets(1);
            final List<Packet<?>> second = packets(2);
            try (final HeldPackets responses = HeldPackets.beginResponses()) {
                Assertions.assertNotNull(responses);
                Assertions.assertNull(HeldPackets.beginResponses());
                actual.connection.sendShared(SharedPackets.of(first), true);
                actual.connection.sendShared(SharedPackets.of(second), true);
                Assertions.assertEquals(0, actual.receivedWithoutFlushing().length);
                Thread.sleep(5);
                responses.flushIfDue();
                sendSingle(expected, first);
                sendSingle(expected, second);
                Assertions.assertArrayEquals(expected.received(), actual.receivedWithoutFlushing());

                actual.connection.sendShared(SharedPackets.of(second), true);
                actual.connection.send(first.getFirst());
                actual.connection.sendShared(SharedPackets.of(first), true);
            }
            Assertions.assertNull(HeldPackets.responses());
            sendSingle(expected, second);
            expected.connection.send(first.getFirst());
            sendSingle(expected, first);
            Assertions.assertArrayEquals(expected.received(), actual.receivedWithoutFlushing());
        }
    }

    /** A chunk may still be waiting for worker filling or Anti-Xray when tracker updates arrive. */
    @Test
    public void sharedPacketsWaitForUnreadyPacket() throws Exception {
        try (final Player expected = new Player(256, Locale.ENGLISH, false);
             final Player actual = new Player(256, Locale.ENGLISH, false);
             final var mainThread = Mockito.mockStatic(MCUtil.class)) {
            mainThread.when(MCUtil::isMainThread).thenReturn(true);
            final PacketListener listener = Mockito.mock(PacketListener.class);
            Mockito.when(listener.flow()).thenReturn(PacketFlow.SERVERBOUND);
            Mockito.when(listener.protocol()).thenReturn(ConnectionProtocol.HANDSHAKING, ConnectionProtocol.PLAY);
            actual.connection.setListenerForServerboundHandshake(listener);
            actual.connection.isPending = false;

            final AtomicBoolean ready = new AtomicBoolean();
            final Packet<?> waiting = new ClientboundLevelEventPacket(1032, BlockPos.ZERO, 0, false) {
                @Override
                public boolean isReady() {
                    return ready.get();
                }
            };
            final List<Packet<?>> first = packets(1);
            final List<Packet<?>> second = packets(2);
            actual.connection.send(waiting);
            actual.connection.sendShared(SharedPackets.of(first), false);
            actual.connection.sendShared(SharedPackets.of(second), true);
            Assertions.assertEquals(0, actual.received().length);

            ready.set(true);
            actual.connection.tick();
            expected.connection.send(waiting);
            sendSingle(expected, first);
            sendSingle(expected, second);
            final byte[] bytes = expected.received();
            Assertions.assertTrue(bytes.length > 0);
            Assertions.assertArrayEquals(bytes, actual.received());
        }
    }

    /** Plugins can translate text for each player, so it is never shared. The packets around it are. */
    @Test
    public void textIsNotShared() throws Exception {
        final Player single = new Player(256, Locale.ENGLISH, false), shared = new Player(256, Locale.ENGLISH, false);
        final Packet<?> name = new ClientboundSetEntityDataPacket(1, List.of(
            new SynchedEntityData.DataValue<>(2, EntityDataSerializers.OPTIONAL_COMPONENT, Optional.of(Component.literal("Guard")))));
        final List<Packet<?>> packets = packets(1);
        packets.add(1, name);
        packets.add(name);
        sendSingle(single, packets);
        sendShared(SharedPackets.of(packets), shared);
        final byte[] expected = single.received();
        Assertions.assertTrue(new String(expected, StandardCharsets.ISO_8859_1).contains("Guard"));
        Assertions.assertArrayEquals(expected, shared.received());

        final PacketEncoder<?> encoder = shared.connection.channel.pipeline().get(PacketEncoder.class);
        final ByteBuf buffer = Unpooled.buffer();
        Assertions.assertThrows(EncoderException.class, () -> encoder.encodeForEveryone(name, buffer));
        encoder.encodeForEveryone(packets.getFirst(), buffer.clear());
        Assertions.assertTrue(buffer.isReadable());
    }

    /** Such as ProtocolLib and PacketEvents. They have to see each packet, and may drop or replace it. */
    @Test
    public void pluginsSeeEveryPacket() throws Exception {
        final Player single = new Player(256, Locale.ENGLISH, false), shared = new Player(256, Locale.ENGLISH, false),
            untouched = new Player(256, Locale.ENGLISH, false), plain = new Player(256, Locale.ENGLISH, false);
        final Packet<?> replacement = new ClientboundLevelEventPacket(1032, BlockPos.ZERO, 0, false);
        final List<List<Object>> seen = new ArrayList<>();
        for (final Player player : List.of(single, shared)) {
            final List<Object> packets = new CopyOnWriteArrayList<>();
            seen.add(packets);
            player.connection.channel.pipeline().addBefore(HandlerNames.PACKET_HANDLER, "plugin", new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
                    packets.add(message);
                    if (!(message instanceof ClientboundSetEntityMotionPacket)) {
                        ctx.write(message instanceof ClientboundMoveEntityPacket.Rot ? replacement : message, promise);
                    }
                }
            });
        }

        final List<Packet<?>> all = new ArrayList<>();
        for (int entity = 0; entity < 60; entity++) {
            final List<Packet<?>> packets = packets(entity);
            all.addAll(packets);
            sendSingle(single, packets);
            sendSingle(plain, packets);
            sendShared(SharedPackets.of(packets), shared, untouched);
        }
        final byte[] expected = single.received();
        Assertions.assertArrayEquals(expected, shared.received());
        Assertions.assertEquals(all, seen.get(0));
        Assertions.assertEquals(all, seen.get(1));
        Assertions.assertArrayEquals(plain.received(), untouched.received());
    }
}
