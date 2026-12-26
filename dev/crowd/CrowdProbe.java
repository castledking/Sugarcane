package lab;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.util.internal.PlatformDependent;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Puts the bots in two armies, keeps them alive, and prints what the region that owns the arena measured about itself. Runs
 * unchanged on Folia and on Sugarcane. The tick times come from the server's own tick report, which both share.
 */
public final class CrowdProbe extends JavaPlugin implements Listener {
    private static final int ROW = 50;
    private static final double SPACING = 1.5;
    private static final boolean TRAVEL = Boolean.getBoolean("crowd.travel");
    /** Half the size of the strip that travelling bots use, and how many chunks around it are loaded. */
    private static final int LENGTH = 600, WIDTH = 200, AROUND = 11;
    private final AtomicLong hits = new AtomicLong();
    private World world;
    private Method currentTask, report;
    private long yardstick = 1, yardstickTime;
    private long lastReport, ticks, lastCpu, lastGc, lastHits, mostDirect;
    private Map<String, Long> lastThreads = new HashMap<>(), lastAllocated = new HashMap<>(), lastCounts = new HashMap<>();
    private Map<UUID, Location> lastSeen = new HashMap<>();

    @Override
    public void onEnable() {
        try {
            ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
            Class<?> scheduler = Class.forName("io.papermc.paper.threadedregions.TickRegionScheduler", true, loader);
            this.currentTask = scheduler.getMethod("getCurrentTickingTask");
            this.report = Class.forName(scheduler.getName() + "$RegionScheduleHandle", true, loader).getMethod("getTickReport5s", long.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("This server has no region tick report", e);
        }
        this.world = Bukkit.getWorlds().getFirst();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getRegionScheduler().runAtFixedRate(this, this.world, 0, 0, task -> this.tick(), 1, 1);
        if (TRAVEL) this.load();
        if (Boolean.getBoolean("crowd.busy")) {
            try {
                Class<?> util = Class.forName("net.minecraft.util.Util", true, Bukkit.getServer().getClass().getClassLoader());
                Executor workers = (Executor) util.getMethod("backgroundExecutor").invoke(null);
                for (int i = 0; i < 16; i++) occupy(workers);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The server's worker threads always have something else to do first, as while a plugin draws a large map. */
    private static void occupy(Executor workers) {
        workers.execute(() -> {
            LockSupport.parkNanos(30_000_000L);
            occupy(workers);
        });
    }

    /** Keeps the whole strip in memory, so that the bots measure how chunks are sent and not how they are made. */
    private void load() {
        List<CompletableFuture<?>> chunks = new ArrayList<>();
        int length = LENGTH / 16 + AROUND, width = WIDTH / 16 + AROUND;
        for (int x = -length; x <= length; x++) {
            for (int z = -width; z <= width; z++) {
                chunks.add(this.world.getChunkAtAsync(x, z, true).thenAccept(chunk -> chunk.addPluginChunkTicket(this)));
            }
        }
        CompletableFuture.allOf(chunks.toArray(new CompletableFuture<?>[0])).thenRun(() -> System.out.println("Loaded the strip, " + chunks.size() + " chunks"));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        event.joinMessage(null);
        Player player = event.getPlayer();
        int index = Integer.parseInt(player.getName().substring(3)), place = index / 2;
        double x = (6 + place / ROW * SPACING) * ((index & 1) * 2 - 1), z = (place % ROW - ROW / 2) * SPACING;
        if (TRAVEL) {
            player.setGameMode(GameMode.CREATIVE);
            player.setFlying(true);
            // The same places every time, spread over the strip
            x = index * 377 % (2 * LENGTH) - LENGTH;
            z = index * 149 % (2 * WIDTH) - WIDTH;
        }
        equip(player);
        if (Boolean.getBoolean("crowd.hook")) hook(player);
        Location spot = new Location(this.world, x + 0.5, TRAVEL ? 220 : -60, z + 0.5, x < 0 ? -90 : 90, 0);
        // Canvas does not allow a teleport while the player is still joining.
        player.getScheduler().run(this, task -> player.teleportAsync(spot), null);
    }

    /** Looks at every packet of this player and changes nothing, as plugins like ProtocolLib and PacketEvents do. */
    private static void hook(Player player) {
        try {
            Channel channel = channel(player);
            channel.eventLoop().execute(() -> channel.pipeline().addBefore("packet_handler", "crowd_hook", new ChannelDuplexHandler()));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object listener(Player player) throws ReflectiveOperationException {
        Object handle = player.getClass().getMethod("getHandle").invoke(player);
        return handle.getClass().getField("connection").get(handle);
    }

    private static Channel channel(Player player) throws ReflectiveOperationException {
        Object listener = listener(player);
        Object connection = listener.getClass().getField("connection").get(listener);
        return (Channel) connection.getClass().getField("channel").get(connection);
    }

    private static void equip(Player player) {
        player.getInventory().setItemInMainHand(new ItemStack(Material.IRON_SWORD));
        player.getInventory().setArmorContents(new ItemStack[] {new ItemStack(Material.DIAMOND_BOOTS), new ItemStack(Material.DIAMOND_LEGGINGS),
            new ItemStack(Material.DIAMOND_CHESTPLATE), new ItemStack(Material.DIAMOND_HELMET)});
    }

    /** Damage, knockback and armor wear stay as they are. Only the last hit is taken back, so that the crowd keeps its size. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        this.hits.incrementAndGet();
        if (event.getEntity() instanceof Player player && player.getHealth() - event.getFinalDamage() < 1) player.setHealth(20);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        for (Player player : Bukkit.getOnlinePlayers()) player.getScheduler().run(this, task -> equip(player), null);
        return true;
    }

    private void tick() {
        this.ticks++;
        // Always the same work without any memory, so its time tells how fast the CPU itself was
        long before = System.nanoTime();
        long value = this.yardstick;
        for (int i = 0; i < 20_000; i++) {
            value ^= value << 13;
            value ^= value >>> 7;
            value ^= value << 17;
        }
        this.yardstick = value;
        long now = System.nanoTime();
        this.yardstickTime += now - before;
        this.mostDirect = Math.max(this.mostDirect, PlatformDependent.usedDirectMemory());
        if (now - this.lastReport < 5_000_000_000L) return;
        try {
            this.print(now);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        this.lastReport = now;
        this.ticks = 0;
        this.yardstickTime = 0;
        this.mostDirect = 0;
    }

    private void print(long now) throws ReflectiveOperationException {
        Object data = this.report.invoke(this.currentTask.invoke(null), now);
        long[] times = data == null ? new long[0] : (long[]) get(get(data, "timePerTickData"), "rawData");
        times = times.clone();
        Arrays.sort(times);
        int here = 0, moved = 0;
        double radius = 0;
        Map<UUID, Location> seen = new HashMap<>();
        for (Player player : this.world.getPlayers()) {
            if (!Bukkit.isOwnedByCurrentRegion(player)) continue;
            Location at = player.getLocation(), before = this.lastSeen.get(player.getUniqueId());
            if (before != null && before.distanceSquared(at) > 0.01) moved++;
            radius += Math.hypot(at.getX(), at.getZ());
            seen.put(player.getUniqueId(), at);
            here++;
        }
        this.lastSeen = seen;
        long cpu = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
        long gc = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) gc += bean.getCollectionTime();
        long hits = this.hits.get();
        double seconds = (now - this.lastReport) / 1e9;
        Map<String, Long> allocated = new TreeMap<>(), threads = threads(allocated), counts = counts();
        String groups = perSecond(threads, this.lastThreads, 1e9 * seconds, 0.01), allocations = perSecond(allocated, this.lastAllocated, 1e6 * seconds, 0.1);
        long inWork = 0;
        try {
            inWork = (Long) Class.forName("io.papermc.paper.sugarcane.WorkerCompression", true, Bukkit.getServer().getClass().getClassLoader()).getMethod("waitingBytes").invoke(null);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            // a server without it
        }
        String counted = perSecond(counts, this.lastCounts, seconds, 0.1);
        long unsent = 0, most = 0, longest = 0;
        Map<Integer, Integer> paces = new TreeMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            ChannelOutboundBuffer waiting = channel(player).unsafe().outboundBuffer();
            if (waiting == null) continue;
            unsent += waiting.totalPendingWriteBytes();
            most = Math.max(most, waiting.totalPendingWriteBytes());
            Object listener = listener(player);
            try {
                Object shield = listener.getClass().getField("lagShield").get(listener);
                paces.merge((Integer) shield.getClass().getMethod("pace").invoke(shield), 1, Integer::sum);
                longest = Math.max(longest, (Long) shield.getClass().getMethod("waitMillis").invoke(shield));
            } catch (NoSuchFieldException e) {
                // a server without it
            }
        }
        StringBuilder shielded = new StringBuilder();
        paces.forEach((pace, players) -> shielded.append(shielded.isEmpty() ? "" : ",").append('"').append(pace).append("\":").append(players));
        StringBuilder raw = new StringBuilder();
        for (long time : times) raw.append(raw.isEmpty() ? "" : ",").append(time / 1000);
        Runtime memory = Runtime.getRuntime();
        System.out.println(String.format(Locale.ROOT, "CROWD {\"seconds\":%.3f,\"yardstick_us\":%.1f,\"ticks\":%d,\"online\":%d,\"here\":%d,\"moved\":%d,\"radius\":%.1f,\"hits\":%d,\"cores\":%.2f,"
            + "\"gc_ms\":%d,\"used_mb\":%d,\"unsent_kb\":%d,\"most_unsent_kb\":%d,\"longest_wait_ms\":%d,\"paces\":{%s},\"threads\":{%s},\"allocated_mb\":{%s},\"counts\":{%s},\"direct_mb\":%d,\"direct_now_mb\":%d,\"in_work_kb\":%d,\"tick_us\":[%s]}", seconds, this.yardstickTime / 1e3 / this.ticks, this.ticks, Bukkit.getOnlinePlayers().size(), here, moved, radius / Math.max(1, here),
            hits - this.lastHits, (cpu - this.lastCpu) / 1e9 / seconds, gc - this.lastGc, (memory.totalMemory() - memory.freeMemory()) >> 20, unsent >> 10, most >> 10, longest, shielded, groups, allocations, counted, this.mostDirect >> 20, PlatformDependent.usedDirectMemory() >> 20, inWork >> 10, raw));
        this.lastCpu = cpu;
        this.lastGc = gc;
        this.lastHits = hits;
        this.lastThreads = threads;
        this.lastAllocated = allocated;
        this.lastCounts = counts;
    }

    /** What the server itself counted since it started. Servers without some of it leave that out. */
    private Map<String, Long> counts() throws ReflectiveOperationException {
        Map<String, Long> counts = new TreeMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Object listener = listener(player);
            Field moves = listener.getClass().getDeclaredField("receivedMovePacketCount");
            moves.setAccessible(true);
            counts.merge("moves", (long) moves.getInt(listener), Long::sum);
        }
        for (String name : List.of("LagShield", "WorkerCompression", "ParallelChunks")) {
            try {
                Object totals = Class.forName("io.papermc.paper.sugarcane." + name, true, Bukkit.getServer().getClass().getClassLoader()).getMethod("counts").invoke(null);
                for (Map.Entry<?, ?> count : ((Map<?, ?>) totals).entrySet()) counts.put((String) count.getKey(), (Long) count.getValue());
            } catch (ClassNotFoundException | NoSuchMethodException e) {
                // a server without it
            }
        }
        return counts;
    }

    /** As JSON, without what is next to nothing. */
    private static String perSecond(Map<String, Long> now, Map<String, Long> before, double unit, double least) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Long> entry : now.entrySet()) {
            double rate = (entry.getValue() - before.getOrDefault(entry.getKey(), 0L)) / unit;
            if (rate >= least) out.append(out.isEmpty() ? "" : ",").append(String.format(Locale.ROOT, "\"%s\":%.4f", entry.getKey(), rate));
        }
        return out.toString();
    }

    private static Object get(Object from, String method) throws ReflectiveOperationException {
        return from.getClass().getMethod(method).invoke(from);
    }

    /** CPU time per kind of thread, such as region threads and network threads, and how much memory each of them asked for. */
    private static Map<String, Long> threads(Map<String, Long> allocated) {
        com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        Map<String, Long> groups = new TreeMap<>();
        for (ThreadInfo info : bean.getThreadInfo(bean.getAllThreadIds())) {
            if (info == null) continue;
            String name = info.getThreadName().replaceAll("[^A-Za-z ]+", " ").strip();
            long time = bean.getThreadCpuTime(info.getThreadId()), bytes = bean.getThreadAllocatedBytes(info.getThreadId());
            if (time > 0) groups.merge(name, time, Long::sum);
            if (bytes > 0) allocated.merge(name, bytes, Long::sum);
        }
        return groups;
    }
}
