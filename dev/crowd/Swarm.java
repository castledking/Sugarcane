import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A crowd of bots for the crowd benchmark, in one process that uses little CPU itself. Two armies join, stand in rows and
 * fight, stand or walk about in one crowd, or everyone flies across the world. Reads commands from standard input and answers with one line of JSON per {@code stats}.
 *
 * <p>Loopback and offline mode only. Packet numbers come from Mojang's own reports for protocols 777 to 779.
 */
public final class Swarm {
    private static final double SPEED = 0.2, REACH = 2.6;
    private static final int COOLDOWN = 13;
    private static final int IO_THREADS = Integer.getInteger("swarm.io", 4);
    /** This many bots have a slow connection, and how much they can receive. */
    private static final int SLOW = Integer.getInteger("swarm.slow", 0), SLOW_KBIT = Integer.getInteger("swarm.kbit", 500);

    private static int protocol, port;
    /** Every play packet from the server after the first two moved up by one in 26.4. */
    private static int shift;
    private static final List<Bot> BOTS = new ArrayList<>();
    /** How far from the middle travelling bots turn around, how fast they fly, and how many chunks ahead they look. */
    private static final int TURN = 600, AHEAD = 7;
    private static final double FLIGHT = 1.5;
    private static volatile boolean fighting, travelling, walking, storming;
    private static volatile boolean completing;
    private static volatile long requests, expired;
    private static volatile long rejoins;
    private static volatile long chunksInTime, chunksLate;
    private static final Reader[] READERS = new Reader[IO_THREADS];
    private static Reader slowReader;
    private static volatile long moves, attacks, slowestTick, lateTicks, brainTicks;

    public static void main(String[] args) throws Exception {
        protocol = Integer.parseInt(args[0]);
        port = Integer.parseInt(args[1]);
        shift = switch (protocol) {
            case 777 -> 0;
            case 778, 779 -> 1;
            default -> throw new IllegalArgumentException("Unknown protocol " + protocol);
        };
        for (int i = 0; i < IO_THREADS; i++) {
            READERS[i] = new Reader(i);
            READERS[i].start();
        }
        slowReader = new Reader(IO_THREADS);
        if (SLOW > 0) slowReader.start();
        Thread brain = new Thread(Swarm::think, "brain");
        brain.setDaemon(true);
        brain.start();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        long last = System.nanoTime();
        Totals before = new Totals();
        for (String line; (line = in.readLine()) != null; ) {
            String[] word = line.split(" ");
            switch (word[0]) {
                case "join" -> join(Integer.parseInt(word[1]), Integer.parseInt(word[2]));
                case "fight" -> fighting = true;
                case "travel" -> travelling = true;
                case "walk" -> walking = true;
                case "storm" -> travelling = storming = true;
                case "complete" -> completing = true;
                case "hold" -> completing = fighting = travelling = walking = storming = false;
                case "leave" -> bots().forEach(bot -> bot.leave("told to"));
                case "stats" -> {
                    long now = System.nanoTime();
                    Totals totals = new Totals();
                    System.out.println("SWARM " + totals.since(before, (now - last) / 1e9));
                    before = totals;
                    last = now;
                }
                case "quit" -> System.exit(0);
                default -> System.out.println("SWARM unknown command");
            }
        }
        System.exit(0);
    }

    private static void join(int total, int perSecond) {
        Thread.ofPlatform().daemon().start(() -> {
            long next = System.nanoTime();
            while (true) {
                synchronized (BOTS) {
                    if (BOTS.size() >= total) return;
                    Bot bot = new Bot(BOTS.size());
                    BOTS.add(bot);
                    (bot.slow() ? slowReader : READERS[bot.index % IO_THREADS]).add(bot);
                }
                next += 1_000_000_000L / perSecond;
                LockSupport.parkNanos(next - System.nanoTime());
            }
        });
    }

    /** The connection just ends, often in the middle of the first chunks, and the player is back at once. */
    private static void rejoin(Bot bot) {
        bot.leave("storm");
        Bot next = new Bot(bot.index);
        synchronized (BOTS) {
            BOTS.set(bot.index, next);
        }
        (next.slow() ? slowReader : READERS[next.index % IO_THREADS]).add(next);
        rejoins++;
    }

    private static List<Bot> bots() {
        synchronized (BOTS) {
            return new ArrayList<>(BOTS);
        }
    }

    /** Moves every bot at 20 ticks per second, like a game client does, no matter how the server is doing. */
    private static void think() {
        long next = System.nanoTime();
        Random random = new Random(264115);
        for (int tick = 0; ; tick++) {
            long start = System.nanoTime();
            if (start - next > 25_000_000L) lateTicks++;
            List<Bot> all = bots();
            for (Bot bot : all) {
                if (!bot.playing || bot.gone) continue;
                if (fighting && bot.wait == 0) {
                    if (bot.target == null || bot.target.gone || (tick + bot.index) % 10 == 0) bot.target = nearestEnemy(bot, all);
                    bot.fight(tick, random);
                }
                if (travelling && bot.wait == 0) bot.travel();
                if (walking && bot.wait == 0) bot.walk(random, all.size());
                bot.tick(tick);
                if (storming && random.nextInt(30) == 0) rejoin(bot);
            }
            brainTicks++;
            slowestTick = Math.max(slowestTick, System.nanoTime() - start);
            next += 50_000_000L;
            LockSupport.parkNanos(next - System.nanoTime());
        }
    }

    private static Bot nearestEnemy(Bot bot, List<Bot> all) {
        Bot best = null;
        double least = Double.MAX_VALUE;
        for (Bot other : all) {
            if (((other.index ^ bot.index) & 1) == 0 || !other.playing || other.gone) continue;
            double x = other.x - bot.x, z = other.z - bot.z, distance = x * x + z * z;
            if (distance < least) {
                least = distance;
                best = other;
            }
        }
        return best;
    }

    private static final class Bot {
        final int index;
        final String name;
        private final ByteBuffer out = ByteBuffer.allocate(1 << 16);
        ByteBuffer in = ByteBuffer.allocate(1 << 15);
        SocketChannel channel;
        boolean compression, compressed, loaded;
        /** 0 login, 1 configuration, 2 play. */
        int state;
        volatile boolean playing, gone;
        volatile String reason;
        volatile int entity;
        volatile double x, y, z;
        float yaw;
        /** Bytes that a slow bot may still receive. */
        double allowance;
        Bot target;
        /** Where a walking bot goes. */
        private double toX, toZ;
        /** When the bot last used its item. The answer comes from the region, so it takes as long as the region does. */
        private volatile long used;
        private int uses;
        /** What the bot knows of the world, and what it had to wait for. */
        private final Set<Long> chunks = ConcurrentHashMap.newKeySet();
        private int swing, side, wait = 20;
        private boolean moved;

        private volatile boolean greeted, tree;
        private volatile long askedAt;
        private volatile int request;

        // Protocol 779, serverbound custom payload 22 and clientbound 25.
        private void complete() {
            ByteBuffer payload = ByteBuffer.allocate(64);
            putString(payload, "sugartab:v1");
            if (!this.greeted) {
                payload.put(new byte[] {1, 1, 1});
                putString(payload, "crowd");
                payload.putLong(0);
                this.greeted = true;
            } else if (this.tree) {
                if (this.askedAt != 0 && System.nanoTime() - this.askedAt < 2_000_000_000L) return;
                if (this.askedAt != 0) expired++;
                payload.put((byte) 2);
                putVar(payload, ++this.request);
                putString(payload, switch ((this.request + this.index) % 4) {
                    case 0 -> "/he";
                    case 1 -> "/msg Bot0";
                    case 2 -> "/li";
                    default -> "/tell Bot0";
                });
                this.askedAt = System.nanoTime();
                requests++;
            } else return;
            this.send(22, Arrays.copyOf(payload.array(), payload.position()));
        }

        private void completion(ByteBuffer body, Reader reader) {
            if (!this.greeted || body.remaining() < 13 || getVar(body) != 11) return;
            byte[] channel = new byte[11];
            body.get(channel);
            if (!"sugartab:v1".equals(new String(channel, StandardCharsets.UTF_8))) return;
            int type = getVar(body);
            if (type == 2) {
                body.getLong();
                this.tree = getVar(body) + 1 == getVar(body);
            } else if (type == 3 && getVar(body) == this.request && this.askedAt != 0) {
                getVar(body);
                getVar(body);
                if (getVar(body) > 0) reader.nonempty++;
                reader.completions[(int) Math.min(9999, (System.nanoTime() - this.askedAt) / 1_000_000)]++;
                this.askedAt = 0;
            }
        }

        Bot(int index) {
            this.index = index;
            this.name = "Bot%04d".formatted(index);
            this.swing = index % COOLDOWN;
            this.side = (index >> 1 & 1) * 2 - 1;
        }

        boolean slow() {
            return this.index < SLOW;
        }

        void fight(int tick, Random random) {
            Bot enemy = this.target;
            if (enemy == null) return;
            double dx = enemy.x - this.x, dz = enemy.z - this.z, distance = Math.sqrt(dx * dx + dz * dz);
            if (distance < 1e-6) {
                dx = distance = 1;
            }
            dx /= distance;
            dz /= distance;
            this.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            if (random.nextInt(30) == 0) this.side = -this.side;
            if (distance > REACH - 0.3) {
                this.x += dx * SPEED;
                this.z += dz * SPEED;
            } else { // Circle the enemy and keep some distance
                double back = distance < 1.6 ? -0.08 : 0;
                this.x += -dz * this.side * SPEED * 0.7 + dx * back;
                this.z += dx * this.side * SPEED * 0.7 + dz * back;
            }
            this.moved = true;
            if (++this.swing >= COOLDOWN && distance <= REACH + 0.2) {
                this.swing = 0;
                byte[] hit = new byte[6];
                ByteBuffer body = ByteBuffer.wrap(hit);
                body.put((byte) 1);
                putVar(body, enemy.entity);
                this.send(Arrays.copyOf(hit, body.position()));
                this.send(new byte[] {46});
                attacks++;
            }
        }

        /** Walks about in the crowd, which always is equally dense: each bot has four square meters. */
        void walk(Random random, int bots) {
            double dx = this.toX - this.x, dz = this.toZ - this.z, distance = Math.sqrt(dx * dx + dz * dz);
            if (distance < 1 || random.nextInt(60) == 0) {
                double radius = Math.sqrt(4 * bots / Math.PI * random.nextDouble()), angle = 2 * Math.PI * random.nextDouble();
                this.toX = radius * Math.cos(angle);
                this.toZ = radius * Math.sin(angle);
                return;
            }
            this.x += dx / distance * SPEED;
            this.z += dz / distance * SPEED;
            this.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            this.moved = true;
        }

        /** Flies back and forth, and checks for each new chunk whether the world ahead is there. */
        void travel() {
            int before = (int) Math.floor(this.x / 16);
            if (Math.abs(this.x) > TURN) this.side = this.x < 0 ? 1 : -1;
            this.x += this.side * FLIGHT;
            this.yaw = this.side * -90;
            this.moved = true;
            int now = (int) Math.floor(this.x / 16);
            if (now == before) return;
            if (this.chunks.contains(key(now + this.side * AHEAD, (int) Math.floor(this.z / 16)))) chunksInTime++;
            else chunksLate++;
        }

        void tick(int tick) {
            if (this.wait > 0) { // A real client is still loading
                this.wait--;
                return;
            }
            if (this.moved || (tick + this.index) % 20 == 0) {
                ByteBuffer body = ByteBuffer.allocate(34);
                body.put((byte) 31).putDouble(this.x).putDouble(this.y).putDouble(this.z).putFloat(this.yaw).putFloat(0).put((byte) 1);
                this.send(body.array());
                this.moved = false;
                moves++;
            }
            if (completing && (tick + this.index) % 4 == 0) this.complete();
            this.send(new byte[] {13});
            if ((tick + this.index) % 20 == 13 && this.used == 0) {
                ByteBuffer body = ByteBuffer.allocate(16);
                body.put((byte) 0);
                putVar(body, ++this.uses);
                body.putFloat(this.yaw).putFloat(0);
                this.used = System.nanoTime();
                this.send(67, Arrays.copyOf(body.array(), body.position()));
            }
            if ((tick + this.index) % 20 == 7) this.send(38, ByteBuffer.allocate(8).putLong(System.nanoTime()).array());
            this.flush();
        }

        void connect(Selector selector) throws IOException {
            this.channel = SocketChannel.open();
            this.channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            // What the system takes in for the bot has already left the server, so keep that small
            if (this.slow()) this.channel.setOption(StandardSocketOptions.SO_RCVBUF, 8192);
            this.channel.connect(new InetSocketAddress("127.0.0.1", port));
            this.channel.configureBlocking(false);
            if (!this.slow()) this.channel.register(selector, SelectionKey.OP_READ, this);
            ByteBuffer hello = ByteBuffer.allocate(64);
            hello.put((byte) 0);
            putVar(hello, protocol);
            putString(hello, "127.0.0.1");
            hello.putShort((short) port).put((byte) 2);
            this.send(Arrays.copyOf(hello.array(), hello.position()));
            hello.clear();
            hello.put((byte) 0);
            putString(hello, this.name);
            UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + this.name).getBytes(StandardCharsets.UTF_8));
            hello.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
            this.send(Arrays.copyOf(hello.array(), hello.position()));
            this.flush();
        }

        void send(byte[] body) {
            synchronized (this.out) {
                if (this.out.remaining() < body.length + 8) return; // The server stopped reading. Do not pile up.
                putVar(this.out, body.length + (this.compressed ? 1 : 0));
                if (this.compressed) this.out.put((byte) 0);
                this.out.put(body);
            }
        }

        void send(int id, byte[] rest) {
            byte[] body = new byte[rest.length + 1];
            body[0] = (byte) id;
            System.arraycopy(rest, 0, body, 1, rest.length);
            this.send(body);
        }

        void flush() {
            synchronized (this.out) {
                try {
                    this.out.flip();
                    this.channel.write(this.out);
                } catch (IOException e) {
                    this.leave("write: " + e.getMessage());
                } finally {
                    this.out.compact();
                }
            }
        }

        void leave(String why) {
            if (this.gone) return;
            this.reason = why;
            this.gone = true;
            this.playing = false;
            try {
                this.channel.close();
            } catch (IOException ignored) {
            }
        }

        /** Only packets that a client must answer are read. The rest is counted and skipped. */
        void receive(int id, ByteBuffer body, Reader reader) {
            if (this.state == 0) {
                switch (id) {
                    case 0 -> this.leave("login: " + text(body));
                    case 2 -> {
                        this.send(new byte[] {3});
                        this.compressed = this.compression;
                        this.state = 1;
                        ByteBuffer info = ByteBuffer.allocate(32);
                        putString(info, "en_us");
                        info.put(new byte[] {8, 0, 1, 127, 1, 0, 1, 0});
                        this.send(0, Arrays.copyOf(info.array(), info.position()));
                    }
                    case 3 -> { // 26.3 compresses from here on, 26.4 from the packet after the login is accepted
                        this.compression = true;
                        this.compressed = shift == 0;
                    }
                    default -> this.leave("unexpected login packet " + id);
                }
            } else if (this.state == 1) {
                switch (id) {
                    case 2 -> this.leave("configuration: " + text(body));
                    case 3 -> {
                        this.send(new byte[] {3});
                        this.state = 2;
                    }
                    case 4, 5, 15 -> this.send(id == 15 ? 7 : id, bytes(body)); // Keepalive, ping, and the same data packs
                    default -> { }
                }
            } else if (id >= 2) {
                switch (id - shift) {
                    case 4 -> {
                        if (this.used != 0) reader.answers[(int) Math.min(9999, (System.nanoTime() - this.used) / 1_000_000)]++;
                        this.used = 0;
                    }
                    case 11 -> this.send(11, ByteBuffer.allocate(4).putFloat(25).array());
                    case 24 -> this.completion(body, reader);
                    case 32 -> this.leave("play: " + text(body));
                    case 38 -> this.chunks.remove(body.getLong());
                    case 45 -> this.send(28, bytes(body));
                    case 46 -> this.chunks.add(key(body.getInt(), body.getInt()));
                    case 50 -> this.entity = body.getInt();
                    case 62 -> this.send(45, bytes(body));
                    case 63 -> reader.pings[(int) Math.min(9999, (System.nanoTime() - body.getLong()) / 1_000_000)]++;
                    case 73 -> {
                        int start = body.position();
                        getVar(body);
                        int length = body.position() - start;
                        this.x = body.getDouble();
                        this.y = body.getDouble();
                        this.z = body.getDouble();
                        body.position(body.position() + 24);
                        ByteBuffer accept = ByteBuffer.allocate(length + 32);
                        accept.put(body.slice(start, length)).putDouble(this.x).putDouble(this.y).putDouble(this.z);
                        this.yaw = body.getFloat();
                        accept.putFloat(this.yaw).putFloat(body.getFloat());
                        this.send(0, accept.array());
                        if (!this.loaded) {
                            this.loaded = true;
                            this.send(new byte[] {44});
                        }
                        this.playing = true;
                    }
                    default -> { }
                }
            }
        }
    }

    private static final class Reader extends Thread {
        private final Selector selector = Selector.open();
        private final ConcurrentLinkedQueue<Bot> joining = new ConcurrentLinkedQueue<>();
        private final Inflater inflater = new Inflater();
        /** Round trips through the server's network threads, counted per millisecond. */
        final long[] completions = new long[10_000];
        long nonempty;
        final long[] pings = new long[10_000];
        /** Round trips through the region. */
        final long[] answers = new long[10_000];
        final long[] packets = new long[256], sizes = new long[256];
        volatile long reads, bytes, busy;

        Reader(int number) throws IOException {
            super("reader-" + number);
            this.setDaemon(true);
        }

        void add(Bot bot) {
            this.joining.add(bot);
            this.selector.wakeup();
        }

        /** Every slow bot takes only as many bytes as its connection could have delivered. */
        private void runSlowly() {
            List<Bot> bots = new ArrayList<>();
            for (long last = System.nanoTime(), now; ; last = now) {
                LockSupport.parkNanos(10_000_000L);
                now = System.nanoTime();
                for (Bot bot; (bot = this.joining.poll()) != null; ) {
                    try {
                        bot.connect(this.selector);
                        bots.add(bot);
                    } catch (IOException e) {
                        bot.leave("connect: " + e.getMessage());
                    }
                }
                double bytes = SLOW_KBIT * 125.0 * (now - last) / 1e9;
                for (Bot bot : bots) {
                    bot.allowance = Math.min(bot.allowance + bytes, 4 * bytes + 1);
                    if (bot.gone || bot.allowance < 1) continue;
                    try {
                        bot.in.limit((int) Math.min(bot.in.capacity(), bot.in.position() + bot.allowance));
                        this.read(bot);
                    } catch (IOException | RuntimeException | DataFormatException e) {
                        bot.leave("read: " + e);
                    }
                }
                bots.removeIf(bot -> bot.gone);
            }
        }

        @Override
        public void run() {
            if (this == slowReader) this.runSlowly();
            while (true) {
                try {
                    this.selector.select();
                    long start = System.nanoTime();
                    for (Bot bot; (bot = this.joining.poll()) != null; ) {
                        try {
                            bot.connect(this.selector);
                        } catch (IOException e) {
                            bot.leave("connect: " + e.getMessage());
                        }
                    }
                    for (SelectionKey key : this.selector.selectedKeys()) {
                        Bot bot = (Bot) key.attachment();
                        if (bot.gone) {
                            key.cancel();
                            continue;
                        }
                        try {
                            this.read(bot);
                        } catch (IOException | RuntimeException | DataFormatException e) {
                            bot.leave("read: " + e);
                        }
                    }
                    this.selector.selectedKeys().clear();
                    this.busy += System.nanoTime() - start;
                } catch (IOException e) {
                    e.printStackTrace();
                    return;
                }
            }
        }

        private void read(Bot bot) throws IOException, DataFormatException {
            int count = bot.channel.read(bot.in);
            if (count < 0) {
                bot.leave("closed by the server");
                return;
            }
            this.reads++;
            this.bytes += count;
            bot.allowance -= count;
            ByteBuffer in = bot.in.flip();
            boolean answered = false;
            while (true) {
                int start = in.position(), length = peekVar(in);
                if (length < 0 || in.remaining() < length) {
                    in.position(start);
                    if (length + 5 > in.capacity()) {
                        ByteBuffer larger = ByteBuffer.allocate(Math.max(length + 5, in.capacity() * 2));
                        bot.in = larger.put(in);
                        if (answered) bot.flush();
                        return;
                    }
                    break;
                }
                int end = in.position() + length;
                ByteBuffer body = in;
                if (bot.compressed && getVar(in) != 0) {
                    // The first bytes are enough: only the login packet and chunks can be both large and interesting.
                    byte[] head = new byte[bot.greeted ? 48 : 16];
                    this.inflater.reset();
                    this.inflater.setInput(in.array(), in.position(), end - in.position());
                    body = ByteBuffer.wrap(head, 0, this.inflater.inflate(head));
                }
                int limit = in.limit();
                if (body == in) in.limit(end);
                int id = getVar(body);
                if (bot.state == 2) {
                    this.packets[id & 255]++;
                    this.sizes[id & 255] += end - start;
                }
                bot.receive(id, body, this);
                in.limit(limit).position(end);
                answered = true;
                if (bot.gone) return;
            }
            in.compact();
            if (answered) bot.flush();
        }
    }

    private static final class Totals {
        final long[] packets = new long[256], sizes = new long[256], pings = new long[10_000], answers = new long[10_000];
        final long[] completions = new long[10_000];
        final long requested = requests, timedOut = expired;
        long nonempty;
        long reads, bytes, busy;
        final long inTime = chunksInTime, late = chunksLate;
        final long moves = Swarm.moves, attacks = Swarm.attacks, lateTicks = Swarm.lateTicks, ticks = brainTicks;
        final long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos();
        final Totals slow;

        Totals() {
            this(READERS, new Totals(new Reader[] {slowReader}, null));
        }

        private Totals(Reader[] readers, Totals slow) {
            this.slow = slow;
            for (Reader reader : readers) {
                if (reader == null) continue;
                for (int i = 0; i < 256; i++) {
                    this.packets[i] += reader.packets[i];
                    this.sizes[i] += reader.sizes[i];
                }
                for (int i = 0; i < this.pings.length; i++) this.pings[i] += reader.pings[i];
                for (int i = 0; i < this.answers.length; i++) this.answers[i] += reader.answers[i];
                for (int i = 0; i < this.completions.length; i++) this.completions[i] += reader.completions[i];
                this.nonempty += reader.nonempty;
                this.reads += reader.reads;
                this.bytes += reader.bytes;
                this.busy = Math.max(this.busy, reader.busy);
            }
        }

        private int ping(Totals old, double share) {
            return percentile(this.pings, old.pings, share);
        }

        private static int percentile(long[] now, long[] old, double share) {
            long all = 0, seen = 0;
            for (int i = 0; i < now.length; i++) all += now[i] - old[i];
            for (int i = 0; i < now.length; i++) {
                seen += now[i] - old[i];
                if (seen > 0 && seen >= all * share) return i;
            }
            return -1; // Nothing came back
        }

        String since(Totals old, double seconds) {
            List<Bot> all = bots();
            Map<String, Integer> reasons = new TreeMap<>();
            int playing = 0;
            double radius = 0;
            for (Bot bot : all) {
                if (bot.playing) {
                    playing++;
                    radius += Math.hypot(bot.x, bot.z);
                }
                if (bot.gone) reasons.merge(String.valueOf(bot.reason).replaceAll("[^ -~]|[\"\\\\]", "?"), 1, Integer::sum);
            }
            StringBuilder json = new StringBuilder("{\"seconds\":%.2f,\"asked\":%d,\"playing\":%d,\"radius\":%.1f".formatted(
                seconds, all.size(), playing, radius / Math.max(1, playing)));
            long packets = 0;
            StringBuilder kinds = new StringBuilder();
            for (int i = 0; i < 256; i++) {
                long count = this.packets[i] - old.packets[i];
                packets += count;
                if (count > 0) kinds.append(kinds.isEmpty() ? "" : ",").append("\"%d\":[%d,%d]".formatted(i, count, this.sizes[i] - old.sizes[i]));
            }
            json.append(",\"bytes\":%d,\"packets\":%d,\"reads\":%d,\"moves\":%d,\"attacks\":%d,\"rejoins\":%d".formatted(
                this.bytes - old.bytes, packets, this.reads - old.reads, this.moves - old.moves, this.attacks - old.attacks, rejoins));
            json.append(",\"bot_ticks\":%d,\"late_ticks\":%d,\"slowest_tick_ms\":%.1f,\"busiest_reader\":%.3f,\"cores\":%.2f".formatted(
                this.ticks - old.ticks, this.lateTicks - old.lateTicks, slowestTick / 1e6, (this.busy - old.busy) / 1e9 / seconds, (this.cpu - old.cpu) / 1e9 / seconds));
            slowestTick = 0;
            json.append(",\"chunks_in_time\":%d,\"chunks_late\":%d".formatted(this.inTime - old.inTime, this.late - old.late));
            json.append(",\"ping_p50\":%d,\"ping_p95\":%d".formatted(this.ping(old, 0.5), this.ping(old, 0.95)));
            json.append(",\"answer_p50\":%d,\"answer_p95\":%d".formatted(percentile(this.answers, old.answers, 0.5), percentile(this.answers, old.answers, 0.95)));
            if (completing) {
                json.append(",\"pending\":%d,\"expired\":%d".formatted(all.stream().filter(bot -> bot.askedAt != 0).count(), this.timedOut - old.timedOut));
                json.append(",\"ready\":%d,\"requests\":%d,\"responses\":%d,\"nonempty\":%d,\"completion_p50\":%d,\"completion_p95\":%d".formatted(
                    all.stream().filter(bot -> bot.playing && bot.tree).count(), this.requested - old.requested,
                    Arrays.stream(this.completions).sum() - Arrays.stream(old.completions).sum(), this.nonempty - old.nonempty,
                    percentile(this.completions, old.completions, .5), percentile(this.completions, old.completions, .95)));
            }
            if (SLOW > 0) {
                int left = 0;
                for (Bot bot : all) if (bot.slow() && bot.playing) left++;
                json.append(",\"slow\":{\"playing\":%d,\"bytes\":%d,\"ping_p50\":%d,\"ping_p95\":%d,\"kinds\":{".formatted(
                    left, this.slow.bytes - old.slow.bytes, this.slow.ping(old.slow, 0.5), this.slow.ping(old.slow, 0.95)));
                String next = "";
                for (int i = 0; i < 256; i++) {
                    long count = this.slow.packets[i] - old.slow.packets[i];
                    if (count == 0) continue;
                    json.append(next).append("\"%d\":[%d,%d]".formatted(i, count, this.slow.sizes[i] - old.slow.sizes[i]));
                    next = ",";
                }
                json.append("}}");
            }
            json.append(",\"kinds\":{").append(kinds).append("},\"left\":{");
            String comma = "";
            for (Map.Entry<String, Integer> row : reasons.entrySet()) {
                json.append(comma).append('"').append(row.getKey()).append("\":").append(row.getValue());
                comma = ",";
            }
            return json.append("}}").toString();
        }
    }

    /** The way the game packs the position of a chunk. */
    private static long key(int x, int z) {
        return x & 0xFFFFFFFFL | (long) z << 32;
    }

    private static byte[] bytes(ByteBuffer body) {
        byte[] rest = new byte[body.remaining()];
        body.get(rest);
        return rest;
    }

    private static String text(ByteBuffer body) {
        String raw = new String(bytes(body), StandardCharsets.UTF_8);
        return raw.substring(0, Math.min(120, raw.length()));
    }

    private static void putVar(ByteBuffer out, int value) {
        while ((value & ~127) != 0) {
            out.put((byte) (value & 127 | 128));
            value >>>= 7;
        }
        out.put((byte) value);
    }

    private static void putString(ByteBuffer out, String value) {
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        putVar(out, raw.length);
        out.put(raw);
    }

    private static int getVar(ByteBuffer in) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            byte b = in.get();
            value |= (b & 127) << shift;
            if (b >= 0) return value;
        }
        throw new IllegalArgumentException("bad number");
    }

    /** A frame length, or -1 when it has not arrived completely. */
    private static int peekVar(ByteBuffer in) {
        int value = 0;
        for (int shift = 0; in.hasRemaining(); shift += 7) {
            byte b = in.get();
            value |= (b & 127) << shift;
            if (b >= 0) return value;
        }
        return -1;
    }
}
