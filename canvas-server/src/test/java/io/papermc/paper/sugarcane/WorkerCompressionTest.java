package io.papermc.paper.sugarcane;

import io.canvasmc.canvas.GlobalConfiguration;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.papermc.paper.sugarcane.SharedPacketsTest.Player;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** No matter when a worker is done, players have to receive exactly the same bytes in the same order. */
@Normal
public class WorkerCompressionTest {
    private static final Executor WORKERS = WorkerCompression.workers;
    /** Never does anything. */
    private static final Executor STUCK = task -> {
    };

    @AfterEach
    public void reset() {
        WorkerCompression.workers = WORKERS;
        GlobalConfiguration.getInstance().networking.compressOnWorkers = true;
    }

    /** About as large and as random as a chunk. */
    private static Packet<?> large(final Random random) {
        final StringBuilder text = new StringBuilder();
        final int length = random.nextInt(9_000, 30_000);
        while (text.length() < length) {
            text.append((char) random.nextInt('a', 'a' + 26)).repeat("stone", random.nextInt(4));
        }
        return new ClientboundSetEntityDataPacket(7, List.of(new SynchedEntityData.DataValue<>(4, EntityDataSerializers.STRING, text.toString())));
    }

    /** Large and small packets, shared ones, and flushes at any time. */
    private static byte[] play(final int threshold, final boolean encrypted) throws Exception {
        final Random random = new Random(264115);
        try (final Player player = new Player(threshold, Locale.ENGLISH, encrypted)) {
            for (int i = 0; i < 400; i++) {
                final List<Packet<?>> small = SharedPacketsTest.packets(i);
                switch (random.nextInt(4)) {
                    case 0 -> player.connection.send(large(random), null, random.nextBoolean(), random.nextBoolean());
                    case 1 -> player.connection.sendShared(SharedPackets.of(small), random.nextBoolean(), random.nextBoolean());
                    case 2 -> small.forEach(packet -> player.connection.send(packet, null, random.nextBoolean(), random.nextBoolean()));
                    default -> player.connection.flushChannel();
                }
            }
            final CountDownLatch written = new CountDownLatch(1);
            player.connection.send(new ClientboundLevelEventPacket(1000, BlockPos.ZERO, 0, true), future -> written.countDown());
            Assertions.assertTrue(written.await(20, TimeUnit.SECONDS), "Not everything was written");
            return player.received();
        }
    }

    @Test
    public void sameBytes() throws Exception {
        for (final int threshold : new int[]{0, 256, 20_000}) {
            for (final boolean encrypted : new boolean[]{false, true}) {
                GlobalConfiguration.getInstance().networking.compressOnWorkers = false;
                final byte[] expected = play(threshold, encrypted);
                Assertions.assertTrue(expected.length > 100_000);
                GlobalConfiguration.getInstance().networking.compressOnWorkers = true;
                Assertions.assertArrayEquals(expected, play(threshold, encrypted), "threshold " + threshold + ", encrypted " + encrypted);
                // Workers that are busy with something else for a while
                WorkerCompression.workers = task -> WORKERS.execute(() -> {
                    LockSupport.parkNanos(ThreadLocalRandom.current().nextInt(2_000_000));
                    task.run();
                });
                Assertions.assertArrayEquals(expected, play(threshold, encrypted), "late, threshold " + threshold + ", encrypted " + encrypted);
                WorkerCompression.workers = WORKERS;
            }
        }
    }

    /** Everybody who comes to the same place gets the same chunks. */
    @Test
    public void repeatedPackets() throws Exception {
        final List<Packet<?>> packets = new ArrayList<>();
        final Random random = new Random(5);
        for (int i = 0; i < 40; i++) {
            packets.add(large(random));
        }
        GlobalConfiguration.getInstance().networking.compressOnWorkers = false;
        byte[] expected = null;
        for (int player = 0; player < 5; player++) {
            try (final Player next = new Player(256, Locale.ENGLISH, player % 2 == 1)) {
                final CountDownLatch written = new CountDownLatch(1);
                packets.forEach(packet -> next.connection.send(packet, null, false, true));
                next.connection.send(new ClientboundLevelEventPacket(1000, BlockPos.ZERO, 0, true), future -> written.countDown());
                Assertions.assertTrue(written.await(20, TimeUnit.SECONDS));
                final byte[] received = next.received();
                if (expected == null) {
                    expected = received;
                } else if (player % 2 == 0) {
                    Assertions.assertArrayEquals(expected, received, "player " + player);
                } else {
                    Assertions.assertEquals(expected.length, received.length, "encrypted, player " + player);
                }
            }
            GlobalConfiguration.getInstance().networking.compressOnWorkers = true;
        }
    }

    /** The network thread helps itself, but only after a while. */
    @Test
    public void doesNotNeedWorkers() throws Exception {
        final Random random = new Random(1);
        try (final Player player = new Player(256, Locale.ENGLISH, false)) {
            WorkerCompression.workers = STUCK;
            player.connection.send(large(random));
            Assertions.assertEquals(0, player.received().length);
            Thread.sleep(20);
            Assertions.assertTrue(player.received().length > 1000);

            WorkerCompression.workers = task -> {
                throw new RejectedExecutionException("stopping");
            };
            player.connection.send(large(random));
            Assertions.assertTrue(player.received().length > 1000);
        }
    }

    /** A packet that is sent later must not look finished before the ones in front of it. Kicks close the connection then. */
    @Test
    public void finishesInOrder() throws Exception {
        final Random random = new Random(2);
        final List<Runnable> tasks = new CopyOnWriteArrayList<>();
        final List<Integer> finished = new CopyOnWriteArrayList<>();
        try (final Player player = new Player(256, Locale.ENGLISH, false)) {
            WorkerCompression.workers = tasks::add;
            for (int i = 0; i < 6; i++) {
                final int number = i;
                player.connection.send(i % 2 == 0 ? large(random) : new ClientboundLevelEventPacket(1000, BlockPos.ZERO, i, true), future -> finished.add(number));
            }
            player.connection.channel.eventLoop().submit(() -> {
            }).sync();
            Assertions.assertEquals(3, tasks.size());
            Assertions.assertEquals(List.of(), finished);
            tasks.get(2).run();
            player.connection.channel.eventLoop().submit(() -> {
            }).sync();
            Assertions.assertEquals(List.of(), finished);
            tasks.get(0).run();
            tasks.get(1).run();
            player.received();
            Assertions.assertEquals(List.of(0, 1, 2, 3, 4, 5), finished);
        }
    }

    /** Nothing may stay in memory, whether the worker is early, late or never there. */
    @Test
    public void playerLeaves() throws Exception {
        final Random random = new Random(3);
        final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        final Player player = new Player(256, Locale.ENGLISH, false);
        final Channel channel = player.connection.channel;
        final List<ByteBuf> buffers = new ArrayList<>();
        WorkerCompression.workers = tasks::add;
        for (int i = 0; i < 8; i++) {
            final byte[] bytes = new byte[i % 2 == 0 ? 20_000 : 100];
            random.nextBytes(bytes);
            final ByteBuf buffer = Unpooled.directBuffer().writeBytes(bytes);
            buffers.add(buffer);
            channel.write(buffer);
        }
        channel.eventLoop().submit(() -> {
        }).sync();
        tasks.remove().run();
        player.close();
        channel.eventLoop().submit(() -> {
        }).sync();
        tasks.forEach(Runnable::run);
        channel.eventLoop().submit(() -> {
        }).sync();
        for (final ByteBuf buffer : buffers) {
            Assertions.assertEquals(0, buffer.refCnt());
        }
    }

    /** What was sent before is still compressed, and nothing overtakes it. */
    @Test
    public void compressionEnds() throws Exception {
        final byte[][] received = new byte[2][];
        for (int run = 0; run < 2; run++) {
            GlobalConfiguration.getInstance().networking.compressOnWorkers = run == 1;
            WorkerCompression.workers = STUCK;
            final Random random = new Random(4);
            try (final Player player = new Player(256, Locale.ENGLISH, false)) {
                for (int i = 0; i < 5; i++) {
                    player.connection.send(large(random));
                    SharedPacketsTest.packets(i).forEach(player.connection::send);
                }
                player.connection.channel.eventLoop().submit(() -> player.connection.setupCompression(-1, true)).sync();
                Assertions.assertNull(player.connection.channel.pipeline().get(CompressionEncoder.class));
                player.connection.send(large(random));
                received[run] = player.received();
            }
        }
        Assertions.assertArrayEquals(received[0], received[1]);
    }
}
