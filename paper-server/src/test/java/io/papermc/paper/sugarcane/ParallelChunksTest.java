package io.papermc.paper.sugarcane;

import io.papermc.paper.sugarcane.ParallelChunks.Unfilled;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** When the region goes on, every packet has to be full, and no worker may touch a chunk anymore. */
@Normal
public class ParallelChunksTest {
    private static final Executor WORKERS = ParallelChunks.workers;

    @AfterEach
    public void reset() {
        ParallelChunks.workers = WORKERS;
    }

    /** Fills itself once, like the packets of chunks do. */
    private static class Packet implements Unfilled {
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean full;

        @Override
        public synchronized void fill() {
            this.calls.incrementAndGet();
            if (!this.full) {
                this.work();
                this.full = true;
            }
        }

        void work() {
        }
    }

    private static List<Unfilled> packets(final int count) {
        final List<Unfilled> packets = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            packets.add(new Packet());
        }
        return packets;
    }

    private static void check(final List<Unfilled> packets) {
        ParallelChunks.fill(packets);
        for (final Unfilled packet : packets) {
            Assertions.assertTrue(((Packet) packet).full);
        }
    }

    @Test
    public void everythingIsFullAfterwards() {
        for (int count = 0; count < 300; count++) {
            check(packets(count));
        }
    }

    @Test
    public void waitsForSlowWorkers() {
        ParallelChunks.workers = task -> new Thread(task).start();
        final Thread region = Thread.currentThread();
        final AtomicInteger byWorkers = new AtomicInteger();
        final List<Unfilled> packets = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            packets.add(new Packet() {
                @Override
                void work() {
                    LockSupport.parkNanos(Thread.currentThread() == region ? 100_000L : 5_000_000L);
                    if (Thread.currentThread() != region) byWorkers.incrementAndGet();
                }
            });
        }
        check(packets);
        Assertions.assertNotEquals(0, byWorkers.get());
    }

    @Test
    public void busyWorkersAreNotNeeded() {
        final List<Runnable> late = new ArrayList<>();
        ParallelChunks.workers = late::add;
        final List<Unfilled> packets = packets(100);
        check(packets);
        final List<Integer> before = packets.stream().map(packet -> ((Packet) packet).calls.get()).toList();
        Assertions.assertFalse(late.isEmpty());
        late.forEach(Runnable::run);
        Assertions.assertEquals(before, packets.stream().map(packet -> ((Packet) packet).calls.get()).toList(), "The region has gone on already");

        ParallelChunks.workers = task -> {
            throw new RejectedExecutionException();
        };
        check(packets(100));
    }

    @Test
    public void theRegionReportsWhatFails() {
        final Thread region = Thread.currentThread();
        ParallelChunks.workers = task -> new Thread(task).start();
        final List<Unfilled> packets = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            packets.add(new Packet() {
                @Override
                void work() {
                    if (Thread.currentThread() != region) throw new IllegalStateException("only on this worker");
                    LockSupport.parkNanos(100_000L);
                }
            });
        }
        check(packets);

        packets.set(50, new Packet() {
            @Override
            void work() {
                throw new IllegalStateException("always");
            }
        });
        Assertions.assertEquals("always", Assertions.assertThrows(IllegalStateException.class, () -> ParallelChunks.fill(packets)).getMessage());
    }
}
