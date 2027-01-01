package io.papermc.paper.sugarcane;

import com.google.common.annotations.VisibleForTesting;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Fills the packets of chunks on several threads. When many players explore or join, the server sends hundreds of chunks in
 * one tick. It collects them first, and then copies the blocks and the light into the packets together with the worker
 * threads.
 *
 * <p>The server thread does nothing else until all of them are full. So everything that the workers read still belongs to a
 * thread that cannot change it meanwhile, and the packets say the same as if the server had filled them itself. Whatever
 * else belongs to sending a chunk stays on the server thread and in the same order, also block entities and events.
 *
 * <p>The server thread never waits for a worker to begin. It takes one packet after the other like everybody else, so when the
 * workers are busy, it is just as fast as it would be alone.
 */
public final class ParallelChunks implements AutoCloseable {
    @VisibleForTesting
    static Executor workers = Util.backgroundExecutor();
    /** Waking up another thread is not worth it for fewer packets than this. */
    private static final int PACKETS_PER_WORKER = 8;
    private static final int MOST_WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 4);
    private static final ThreadLocal<@Nullable ParallelChunks> OPEN = new ThreadLocal<>();
    private static final LongAdder BY_WORKERS = new LongAdder(), BY_REGIONS = new LongAdder();

    /** A packet that is not full yet. Can be called by any thread and more than once, and returns when it is full. */
    @FunctionalInterface
    public interface Unfilled {
        void fill();
    }

    private final List<Unfilled> packets = new ArrayList<>();

    private ParallelChunks() {
    }

    /**
     * From now on until {@link #close}, the packets of chunks that this thread makes are collected.
     *
     * @return the collection scope, or null when disabled or already collecting
     */
    public static @Nullable ParallelChunks open() {
        if (!GlobalConfiguration.get().sugarcaneNetworking.fillChunksOnWorkers || OPEN.get() != null) {
            return null;
        }
        final ParallelChunks chunks = new ParallelChunks();
        OPEN.set(chunks);
        return chunks;
    }

    public static boolean isOpen() {
        return OPEN.get() != null;
    }

    /**
     * Only while {@link #isOpen}.
     *
     * @param packet the packet being considered
     */
    public static void add(final Unfilled packet) {
        OPEN.get().packets.add(packet);
    }

    /**
     * What happened to the packets of chunks that were collected since the server started, for diagnostics.
     *
     * @return cumulative chunk preparation counters
     */
    public static Map<String, Long> counts() {
        return Map.of("filled by workers", BY_WORKERS.sum(), "filled by regions", BY_REGIONS.sum());
    }

    @Override
    public void close() {
        OPEN.remove();
        fill(this.packets);
    }

    @VisibleForTesting
    static void fill(final List<Unfilled> packets) {
        if (packets.isEmpty()) {
            return;
        }
        final Work work = new Work(packets);
        for (int i = Math.min(MOST_WORKERS, packets.size() / PACKETS_PER_WORKER); i > 0; i--) {
            try {
                workers.execute(() -> BY_WORKERS.add(work.help()));
            } catch (RejectedExecutionException _) {
                break; // the server is stopping
            }
        }
        BY_REGIONS.add(work.help());
        work.await();
        for (final Unfilled packet : packets) {
            packet.fill(); // if that failed, it fails here again, where the region can report it
        }
    }

    private static final class Work {
        private final List<Unfilled> packets;
        private final AtomicInteger next = new AtomicInteger(), done = new AtomicInteger();

        private Work(final List<Unfilled> packets) {
            this.packets = packets;
        }

        // Fills packets until there are none left. Whoever comes too late does nothing, and touches no chunk.
        private int help() {
            int filled = 0;
            for (int index; (index = this.next.getAndIncrement()) < this.packets.size(); filled++) {
                try {
                    this.packets.get(index).fill();
                } catch (Throwable _) {
                    // The server thread tries again
                } finally {
                    this.done.incrementAndGet();
                }
            }
            return filled;
        }

        /** For packets that others are still busy with, which takes some microseconds. */
        private void await() {
            for (int spins = 0; this.done.get() < this.packets.size(); spins++) {
                if (spins < 5_000) {
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(20_000L); // the worker may have to wait for a processor
                }
            }
        }
    }
}
