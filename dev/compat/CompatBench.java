package lab;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;

/** Micro-benchmarks for compat routing paths. Same jar runs native (folia-supported) or legacy-admitted. Never install on a live server. */
public final class CompatBench extends JavaPlugin implements Listener {
    public static final class BenchEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        @Override public HandlerList getHandlers() { return HANDLERS; }
        public static HandlerList getHandlerList() { return HANDLERS; }
    }

    private final AtomicInteger eventHits = new AtomicInteger();
    private volatile int remoteX;
    private volatile int remoteZ;
    private String mode = "unknown";

    @org.bukkit.event.EventHandler(priority = EventPriority.MONITOR)
    public void onBench(BenchEvent event) {
        eventHits.incrementAndGet();
    }

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.compatbench")) throw new IllegalStateException("Use only the disconnected fixture");
        mode = Boolean.getBoolean("lab.compatbench.native") ? "native" : "routed";
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("COMPATBENCH enabled mode=" + mode + " folia_meta=" + getPluginMeta());
    }

    private static long allocBytes() {
        if (java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean mx
            && mx.isThreadAllocatedMemorySupported()) {
            if (!mx.isThreadAllocatedMemoryEnabled()) mx.setThreadAllocatedMemoryEnabled(true);
            return mx.getThreadAllocatedBytes(Thread.currentThread().threadId());
        }
        return -1;
    }

    private void report(String op, long[] nanos, long allocDelta, long errors, String note) {
        Arrays.sort(nanos);
        long n = nanos.length;
        long p50 = nanos[(int) (n * 0.50)];
        long p95 = nanos[(int) (n * 0.95)];
        long p99 = nanos[(int) Math.min(n - 1, (long) (n * 0.99))];
        double mean = Arrays.stream(nanos).average().orElse(0);
        getLogger().info(String.format(java.util.Locale.ROOT,
            "COMPATBENCH mode=%s op=%s n=%d p50_ns=%d p95_ns=%d p99_ns=%d mean_ns=%.0f alloc_b_per_op=%.0f errors=%d %s",
            mode, op, n, p50, p95, p99, mean, allocDelta < 0 ? -1 : (double) allocDelta / Math.max(1, n), errors, note));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "remote" -> {
                remoteX = Integer.parseInt(args[1]);
                remoteZ = Integer.parseInt(args[2]);
                getLogger().info("COMPATBENCH remote set " + remoteX + "," + remoteZ);
            }
            // Run inside the command dispatch itself: routed mode carries the
            // LegacyCompat Frame there, which scheduler calls require.
            case "run" -> runOp(player, args[1]);
            default -> { }
        }
        return true;
    }

    private void runOp(Player player, String op) {
        World world = player.getWorld();
        Location base = player.getLocation();
        switch (op) {
            case "blocktype-local" -> {
                int n = 20_000;
                long[] times = new long[n];
                long errors = 0;
                // warmup
                for (int i = 0; i < 2000; i++) world.getBlockAt(base.getBlockX() + 2, base.getBlockY() + 2, base.getBlockZ()).getType();
                long alloc0 = allocBytes();
                for (int i = 0; i < n; i++) {
                    long t0 = System.nanoTime();
                    try {
                        Material m = world.getBlockAt(base.getBlockX() + 2, base.getBlockY() + 2, base.getBlockZ()).getType();
                        if (m == null) errors++;
                    } catch (Throwable t) { errors++; }
                    times[i] = System.nanoTime() - t0;
                }
                report(op, times, alloc0 < 0 ? -1 : allocBytes() - alloc0, errors, "");
            }
            case "event-fire" -> {
                int n = 20_000;
                long[] times = new long[n];
                eventHits.set(0);
                for (int i = 0; i < 2000; i++) Bukkit.getPluginManager().callEvent(new BenchEvent());
                eventHits.set(0);
                long alloc0 = allocBytes();
                for (int i = 0; i < n; i++) {
                    long t0 = System.nanoTime();
                    Bukkit.getPluginManager().callEvent(new BenchEvent());
                    times[i] = System.nanoTime() - t0;
                }
                report(op, times, alloc0 < 0 ? -1 : allocBytes() - alloc0, 0, "hits=" + eventHits.get());
            }
            case "global-time" -> {
                int n = 2_000;
                long[] times = new long[n];
                long errors = 0;
                long alloc0 = allocBytes();
                for (int i = 0; i < n; i++) {
                    long t0 = System.nanoTime();
                    try { world.setTime(1000L + i); } catch (Throwable t) { errors++; }
                    times[i] = System.nanoTime() - t0;
                }
                report(op, times, alloc0 < 0 ? -1 : allocBytes() - alloc0, errors, "");
            }
            case "teleport-sync" -> {
                int n = 200;
                long[] times = new long[n];
                long errors = 0;
                Location target = base.clone().add(1, 0, 0);
                for (int i = 0; i < n; i++) {
                    long t0 = System.nanoTime();
                    try { if (!player.teleport(target)) errors++; } catch (Throwable t) { errors++; }
                    times[i] = System.nanoTime() - t0;
                }
                report(op, times, -1, errors, "");
            }
            case "inventory-open" -> {
                int n = 1_000;
                long[] times = new long[n];
                long errors = 0;
                Inventory inv = Bukkit.createInventory(null, 9, "compatbench");
                for (int i = 0; i < n; i++) {
                    long t0 = System.nanoTime();
                    try { player.openInventory(inv); } catch (Throwable t) { errors++; }
                    times[i] = System.nanoTime() - t0;
                }
                player.closeInventory();
                report(op, times, -1, errors, "");
            }
            case "blocktype-remote-async" -> asyncRemote(player, false);
            case "chunk-remote-async" -> asyncRemote(player, true);
            case "scheduler-sync" -> schedulerSync(player);
            case "task-flood" -> taskFlood(player);
            default -> getLogger().warning("COMPATBENCH unknown op " + op);
        }
    }

    /** Remote reads from a detached async thread: the only context cross-region bridges may park in. */
    private void asyncRemote(Player player, boolean chunk) {
        String op = chunk ? "chunk-remote-async" : "blocktype-remote-async";
        World world = player.getWorld();
        int n = chunk ? 200 : 2_000;
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            long[] times = new long[n];
            long errors = 0;
            String firstError = "";
            long alloc0 = allocBytes();
            for (int i = 0; i < n; i++) {
                long t0 = System.nanoTime();
                try {
                    if (chunk) {
                        if (world.getChunkAt(remoteX >> 4, remoteZ >> 4) == null) errors++;
                    } else {
                        if (world.getBlockAt(remoteX, -56, remoteZ).getType() == null) errors++;
                    }
                } catch (Throwable t) {
                    errors++;
                    if (firstError.isEmpty()) firstError = t.getClass().getSimpleName();
                }
                times[i] = System.nanoTime() - t0;
            }
            report(op, times, alloc0 < 0 ? -1 : allocBytes() - alloc0, errors, firstError);
        });
    }

    /** Legacy Bukkit scheduler runTask from a legacy async task (Frame-carrying in routed mode). */
    private void schedulerSync(Player player) {
        int n = 1_000;
        try {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> schedulerSyncBody(n));
        } catch (Throwable t) {
            getLogger().info("COMPATBENCH mode=" + mode + " op=scheduler-sync outer_denied=" + t.getClass().getSimpleName());
        }
    }

    private void schedulerSyncBody(int n) {
            long[] times = new long[n];
            long errors = 0;
            String firstError = "";
            for (int i = 0; i < n; i++) {
                CountDownLatch latch = new CountDownLatch(1);
                long t0 = System.nanoTime();
                try {
                    Bukkit.getScheduler().runTask(this, latch::countDown);
                    if (!latch.await(10, TimeUnit.SECONDS)) errors++;
                } catch (Throwable t) {
                    errors++;
                    if (firstError.isEmpty()) firstError = t.getClass().getSimpleName();
                }
                times[i] = System.nanoTime() - t0;
            }
            report("scheduler-sync", times, -1, errors, firstError);
    }

    /** Flood of one-tick delayed sync tasks from the owner thread: submit cost + completion latency. */
    private void taskFlood(Player player) {
        int n = 5_000;
        long[] submitTimes = new long[n];
        long[] latencies = new long[n];
        CountDownLatch done = new CountDownLatch(n);
        AtomicInteger idx = new AtomicInteger();
        long errors = 0;
        String firstError = "";
        long alloc0 = allocBytes();
        long[] starts = new long[n];
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            starts[i] = t0;
            try {
                int slot = i;
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    latencies[slot] = System.nanoTime() - starts[slot];
                    done.countDown();
                }, 1L);
            } catch (Throwable t) {
                errors++;
                if (firstError.isEmpty()) firstError = t.getClass().getSimpleName();
                done.countDown();
            }
            submitTimes[i] = System.nanoTime() - t0;
        }
        long alloc = alloc0 < 0 ? -1 : allocBytes() - alloc0;
        report("task-flood-submit", submitTimes, alloc, errors, firstError);
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                boolean finished = done.await(30, TimeUnit.SECONDS);
                int completed = (int) (n - done.getCount());
                long[] doneLat = Arrays.copyOf(latencies, Math.max(1, completed));
                report("task-flood-complete", doneLat, -1, finished ? 0 : 1, "completed=" + completed);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
