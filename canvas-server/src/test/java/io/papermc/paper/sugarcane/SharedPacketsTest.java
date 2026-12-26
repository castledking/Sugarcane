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
import io.papermc.paper.adventure.PaperAdventure;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.PacketEncoder;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Players have to receive exactly the same bytes from shared packets as from single ones. */
@Normal
public class SharedPacketsTest {
    private static MultiThreadIoEventLoopGroup group;

    @BeforeAll
    public static void start() {
        group = new MultiThreadIoEventLoopGroup(3, LocalIoHandler.newFactory());
    }

    @AfterAll
    public static void stop() {
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
    }

    /** A player: the server's connection, and everything that arrived on the other side. */
    private static final class Player {
        private final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private final Channel client;

        private Player(final int threshold, final Locale locale, final boolean encrypted) throws Exception {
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

        private byte[] received() throws Exception {
            this.connection.flushChannel();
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

    private static List<Packet<?>> packets(final int entity) {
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
        packets.forEach(packet -> player.connection.send(packet, null, false, true));
    }

    private static void sendToAll(final Packet<?> packet, final Player... players) {
        for (final Player player : players) {
            player.connection.send(packet, null, false, true);
        }
    }

    private static void sendShared(final SharedPackets packets, final Player... players) {
        for (final Player player : players) {
            player.connection.sendShared(packets, false, true);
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
                    flushing.connection.sendShared(once, entity % 7 == 0, entity % 5 != 0);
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
