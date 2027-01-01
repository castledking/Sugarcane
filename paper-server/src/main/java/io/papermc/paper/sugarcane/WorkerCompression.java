package io.papermc.paper.sugarcane;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.EncoderException;
import io.papermc.crumple.CrumpleBuffers;
import io.papermc.crumple.compression.CrumpleCompressor;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32C;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Compresses large packets of one player on worker threads. Nearly all of them are chunks.
 *
 * <p>There are only a few network threads, and each one serves many players. Compressing a chunk takes about as long as
 * everything else a player needs in a tick, so while some players travel or join, everybody's moves and hits had to wait.
 *
 * <p>Whatever is sent after such a packet stays here until it is ready, so that everything arrives in the same order. This
 * is behind everything that plugins put into a connection, so they do not notice any of it. Except for {@link Job#run},
 * everything belongs to the network thread of the player.
 *
 * <p>Many players get the same chunks when they join, or travel to a place such as the spawn. These are only compressed
 * once, see {@link #compress(ByteBuf, Tools, ChannelHandlerContext)}.
 *
 * <p>When there is more to do than the workers can take, the network threads do it themselves again, which slows down only
 * the players they serve. See {@link #mostWaiting}.
 */
public final class WorkerCompression {
    /**
     * This many bytes of packets may wait in the memory outside of Java's, for all players together. It is more than
     * enough to keep all workers busy.
     */
    @VisibleForTesting
    static long mostWaiting = 32 << 20;
    @VisibleForTesting
    static Executor workers = Util.backgroundExecutor();
    /** Smaller packets are done sooner than another thread wakes up. */
    private static final int LARGE = 8 << 10;
    /** What {@link CompressionEncoder} refuses. */
    private static final int TOO_LARGE = 8 << 20;
    /** When no worker has started after this long, the network thread does it. */
    private static final long PATIENCE = 10_000_000L;
    private static final AtomicLong WAITING = new AtomicLong();
    private static final LongAdder BY_WORKERS = new LongAdder(), BY_NETWORK = new LongAdder(), COPIED = new LongAdder();
    /** Each can only do one thing at a time, and they own memory outside of Java's. There are never more than threads. */
    private static final Queue<Tools> TOOLS = new ConcurrentLinkedQueue<>();
    /** Checksums of the last packets, each at its own place, to notice when one is sent again. Two threads may overwrite each other. */
    private static final int[] SEEN = new int[1 << 14];
    /** What was sent at least twice, already compressed. */
    private static final Cache<Digest, byte[]> REPEATED = CacheBuilder.newBuilder().maximumWeight(16 << 20)
        .weigher((final Digest digest, final byte[] bytes) -> bytes.length + 128).expireAfterAccess(5, TimeUnit.MINUTES).build();

    private record Tools(CrumpleCompressor compressor, CRC32C checksum, MessageDigest digest) {
        private static Tools create() {
            try {
                return new Tools(CompressionEncoder.createCompressor(), new CRC32C(), MessageDigest.getInstance("SHA-256"));
            } catch (final NoSuchAlgorithmException e) {
                throw new IllegalStateException(e); // every Java has this one
            }
        }
    }

    // The four words of a compressed-packet cache key.
    private record Digest(long a, long b, long c, long d) {
        private static Digest of(final MessageDigest digest, final ByteBuffer packet) {
            digest.update(packet);
            final ByteBuffer bytes = ByteBuffer.wrap(digest.digest());
            return new Digest(bytes.getLong(), bytes.getLong(), bytes.getLong(), bytes.getLong());
        }
    }

    private final ChannelHandlerContext ctx;
    /** What has to wait for its turn. */
    private final ArrayDeque<Runnable> held = new ArrayDeque<>();
    private boolean flush;

    /**
     * Creates the compression queue for one connection.
     *
     * @param ctx where {@link CompressionEncoder} is
     */
    public WorkerCompression(final ChannelHandlerContext ctx) {
        this.ctx = ctx;
    }

    /**
     * What happened to large packets since the server started, for diagnostics.
     *
     * @return cumulative compression counters
     */
    public static Map<String, Long> counts() {
        return Map.of("compressed by workers", BY_WORKERS.sum(), "compressed by network threads", BY_NETWORK.sum(), "compressed before", COPIED.sum());
    }

    /**
     * The bytes of all packets that are still waiting for their turn.
     *
     * @return the total number of bytes queued across all players
     */
    public static long waitingBytes() {
        return WAITING.get();
    }

    public static boolean canCompress(final Object message, final int threshold) {
        return message instanceof final ByteBuf packet && packet.readableBytes() >= Math.max(LARGE, threshold) && packet.readableBytes() <= TOO_LARGE
            && GlobalConfiguration.get().sugarcaneNetworking.compressOnWorkers;
    }

    /**
     * Whether something is waiting, and everything after it has to wait here as well.
     *
     * @return whether writes are waiting for earlier packets
     */
    public boolean isWaiting() {
        return !this.held.isEmpty();
    }

    /**
     * Queues an outgoing packet for compression.
     *
     * @param packet  belongs to this from now on
     * @param promise the completion promise for this write
     */
    public void compress(final ByteBuf packet, final ChannelPromise promise) {
        final Job job = new Job(packet, promise);
        this.held.add(job);
        if (WAITING.addAndGet(job.bytes) > mostWaiting) {
            this.finish(); // so this thread is only as fast as it can compress, and no more packets come in until then
            return;
        }
        try {
            workers.execute(job);
        } catch (RejectedExecutionException _) {
            job.run(); // the server is stopping
        }
    }

    /**
     * Runs something when everything up to now was written. Only while {@link #isWaiting}.
     *
     * @param action the callback to run after queued writes
     */
    public void whenWritten(final Runnable action) {
        this.held.add(action);
    }

    /**
     * Writes the compressed packet in order.
     *
     * @param compressed has {@link Varint21LengthFieldPrepender#makeRoom room} for the length
     * @param promise    the completion promise for this write
     */
    public void write(final ByteBuf compressed, final ChannelPromise promise) {
        final Varint21LengthFieldPrepender prepender = this.ctx.pipeline().get(Varint21LengthFieldPrepender.class);
        if (prepender != null) {
            prepender.hasRoom(compressed);
        }
        this.ctx.write(compressed, promise);
    }

    /** Has to be called for every flush. What is still waiting is flushed as soon as it can be. */
    public void flush() {
        if (this.isWaiting()) {
            this.flush = true;
            this.release(false);
        }
    }

    // Writes everything that is ready.
    private void release(final boolean all) {
        boolean wrote = false;
        for (Runnable next; (next = this.held.peek()) != null;) {
            if (next instanceof final Job job && !job.isDone(all)) {
                break;
            }
            this.held.poll();
            if (next instanceof final Job job) {
                job.write();
            } else {
                next.run();
            }
            wrote = true;
        }
        if (wrote && this.flush) {
            this.flush = this.isWaiting();
            this.ctx.flush();
        }
    }

    /** Writes everything now. For when the player's packets are no longer compressed, or when the connection is gone. */
    public void finish() {
        this.release(true);
    }

    private final class Job implements Runnable {
        private final ByteBuf packet;
        private final int bytes;
        private final ChannelPromise promise;
        private final long since = System.nanoTime();
        private final AtomicBoolean started = new AtomicBoolean();
        private @Nullable ByteBuf compressed;
        private @Nullable Throwable failure;
        private volatile boolean done;

        private Job(final ByteBuf packet, final ChannelPromise promise) {
            this.packet = packet;
            this.bytes = packet.readableBytes();
            this.promise = promise;
        }

        @Override
        public void run() {
            if (!this.started.compareAndSet(false, true)) {
                return;
            }
            this.work();
            BY_WORKERS.increment();
            try {
                WorkerCompression.this.ctx.executor().execute(() -> WorkerCompression.this.release(false));
            } catch (RejectedExecutionException _) {
                // The server has stopped
            }
        }

        private void work() {
            Tools tools = null;
            try {
                if (!WorkerCompression.this.ctx.channel().isActive()) {
                    this.compressed = Unpooled.EMPTY_BUFFER; // the player left. Writing it reports that
                    return;
                }
                tools = TOOLS.poll();
                if (tools == null) {
                    tools = Tools.create();
                }
                this.compressed = compress(this.packet, tools, WorkerCompression.this.ctx);
            } catch (final Throwable t) {
                this.failure = t;
            } finally {
                this.packet.release();
                if (tools != null) {
                    TOOLS.add(tools);
                }
                this.done = true;
            }
        }

        // When requested, wait for a worker that has already started the job.
        private boolean isDone(final boolean wait) {
            if (!this.done && (wait || System.nanoTime() - this.since > PATIENCE) && this.started.compareAndSet(false, true)) {
                this.work();
                BY_NETWORK.increment();
            }
            for (int spins = 0; wait && !this.done; spins++) {
                if (spins < 1_000) {
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(20_000L); // the worker may have to wait for a processor
                }
            }
            return this.done;
        }

        private void write() {
            WAITING.addAndGet(-this.bytes);
            if (this.compressed != null) {
                WorkerCompression.this.write(this.compressed, this.promise);
            } else {
                this.promise.tryFailure(new EncoderException(this.failure));
            }
        }
    }

    // The same bytes as CompressionEncoder#compress, with room for the length in front of them.
    // Most chunks are only sent once, when somebody explores. So the first time only costs a quick checksum, the second
    // time keeps the result, and from then on it is copied. Finding it takes about a fifth of the time to compress it.
    private static ByteBuf compress(final ByteBuf packet, final Tools tools, final ChannelHandlerContext ctx) throws Exception {
        final ByteBuffer content = packet.nioBuffer();
        tools.checksum.reset();
        tools.checksum.update(content.duplicate());
        final int checksum = (int) tools.checksum.getValue(), place = checksum & SEEN.length - 1;
        if (SEEN[place] != checksum) {
            SEEN[place] = checksum;
            return compress(packet, tools.compressor, ctx);
        }

        final Digest digest = Digest.of(tools.digest, content);
        final byte[] known = REPEATED.getIfPresent(digest);
        if (known != null) {
            COPIED.increment();
            final ByteBuf out = ctx.alloc().ioBuffer(known.length + Varint21LengthFieldPrepender.MAX_VARINT21_BYTES);
            Varint21LengthFieldPrepender.makeRoom(out);
            return out.writeBytes(known);
        }
        final ByteBuf out = compress(packet, tools.compressor, ctx);
        final byte[] bytes = new byte[out.readableBytes()];
        out.getBytes(out.readerIndex(), bytes);
        REPEATED.put(digest, bytes);
        return out;
    }

    private static ByteBuf compress(final ByteBuf packet, final CrumpleCompressor compressor, final ChannelHandlerContext ctx) throws Exception {
        final int length = packet.readableBytes();
        final ByteBuf out = CrumpleBuffers.preferredBuffer(ctx.alloc(), compressor, length + 1 + Varint21LengthFieldPrepender.MAX_VARINT21_BYTES);
        ByteBuf in = null;
        try {
            Varint21LengthFieldPrepender.makeRoom(out);
            VarInt.write(out, length);
            in = CrumpleBuffers.ensureCompatible(ctx.alloc(), compressor, packet);
            compressor.deflate(in, out);
            return out;
        } catch (final Throwable t) {
            out.release();
            throw t;
        } finally {
            if (in != null) {
                in.release();
            }
        }
    }
}
