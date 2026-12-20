package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

/** Disposable lab fixture measuring region tick periods around static display grids. Never install on a live server. */
public final class DisplayBench extends JavaPlugin {
    private final List<UUID> spawned = new ArrayList<>();
    private ScheduledTask measuring;
    private final List<Long> deltas = new ArrayList<>();
    private long lastNanos;
    private java.util.Map<Long, Long> cpuStart = java.util.Map.of();
    private volatile boolean sampling;
    private final java.util.Map<String, Integer> hot = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int samples;

    private void startSampler() {
        if (!Boolean.getBoolean("lab.displaybench.sample")) return;
        hot.clear();
        samples = 0;
        sampling = true;
        Thread sampler = new Thread(() -> {
            while (sampling) {
                for (var entry : Thread.getAllStackTraces().entrySet()) {
                    if (!entry.getKey().getName().contains("Region Scheduler")) continue;
                    StackTraceElement[] stack = entry.getValue();
                    if (stack.length == 0) continue;
                    samples++;
                    for (int i = 0; i < Math.min(4, stack.length); i++) {
                        hot.merge(stack[i].getClassName() + "." + stack[i].getMethodName(), 1, Integer::sum);
                    }
                }
                try {
                    Thread.sleep(5);
                } catch (InterruptedException ex) {
                    return;
                }
            }
        }, "DisplayBenchSampler");
        sampler.setDaemon(true);
        sampler.start();
    }

    private static java.util.Map<Long, Long> regionCpu() {
        var mx = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!mx.isThreadCpuTimeSupported()) return java.util.Map.of();
        if (!mx.isThreadCpuTimeEnabled()) mx.setThreadCpuTimeEnabled(true);
        var out = new java.util.HashMap<Long, Long>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().contains("Region Scheduler") || thread.getName().contains("Tick Thread")) {
                long ns = mx.getThreadCpuTime(thread.threadId());
                if (ns >= 0) out.put(thread.threadId(), ns);
            }
        }
        return out;
    }

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.displaybench")) throw new IllegalStateException("Use only the disconnected fixture");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "spawn" -> player.getScheduler().run(this, task -> spawn(player, Integer.parseInt(args[1]), args[2]), null);
            case "clear" -> player.getScheduler().run(this, task -> {
                int gone = 0;
                for (UUID id : spawned) {
                    Entity entity = Bukkit.getEntity(id);
                    if (entity != null) {
                        entity.remove();
                        gone++;
                    }
                }
                spawned.clear();
                getLogger().info("DISPLAYBENCH cleared " + gone);
            }, null);
            case "measure-start" -> {
                deltas.clear();
                cpuStart = regionCpu();
                startSampler();
                lastNanos = System.nanoTime();
                Location anchor = player.getLocation();
                measuring = Bukkit.getRegionScheduler().runAtFixedRate(this, anchor, task -> {
                    long now = System.nanoTime();
                    deltas.add(now - lastNanos);
                    lastNanos = now;
                }, 1, 1);
                getLogger().info("DISPLAYBENCH measuring");
            }
            case "measure-stop" -> {
                if (measuring != null) measuring.cancel();
                measuring = null;
                var sorted = deltas.stream().mapToLong(Long::longValue).sorted().toArray();
                if (sorted.length < 10) {
                    getLogger().info("DISPLAYBENCH_STATS label=" + args[1] + " ticks=" + sorted.length);
                    return true;
                }
                long median = sorted[sorted.length / 2];
                long p95 = sorted[(int) (sorted.length * 0.95)];
                long max = sorted[sorted.length - 1];
                double mean = deltas.stream().mapToLong(Long::longValue).average().orElse(0);
                long cpuNs = 0;
                for (var entry : regionCpu().entrySet()) {
                    cpuNs += entry.getValue() - cpuStart.getOrDefault(entry.getKey(), entry.getValue());
                }
                getLogger().info(String.format(java.util.Locale.ROOT,
                    "DISPLAYBENCH_STATS label=%s ticks=%d median_us=%d p95_us=%d max_us=%d mean_us=%.0f region_cpu_us_per_tick=%.0f",
                    args[1], sorted.length, median / 1000, p95 / 1000, max / 1000, mean / 1000.0,
                    sorted.length == 0 ? 0.0 : cpuNs / 1000.0 / sorted.length));
                sampling = false;
                if (samples > 0) {
                    hot.entrySet().stream()
                        .sorted((a, b) -> b.getValue() - a.getValue())
                        .limit(14)
                        .forEach(e -> getLogger().info(String.format(java.util.Locale.ROOT,
                            "DISPLAYBENCH_HOT label=%s samples=%d count=%d frame=%s",
                            args[1], samples, e.getValue(), e.getKey())));
                }
            }
            default -> { }
        }
        return true;
    }

    private void spawn(Player player, int count, String kind) {
        long started = System.nanoTime();
        Location base = player.getLocation();
        int side = (int) Math.ceil(Math.sqrt(count));
        int made = 0;
        for (int i = 0; i < count; i++) {
            Location at = base.clone().add((i % side) - side / 2.0, 2 + (i / (side * 16)) % 8, (i / side % 16) - 8.0);
            Display display = switch (kind) {
                case "block" -> player.getWorld().spawn(at, BlockDisplay.class, d -> d.setBlock(Material.STONE.createBlockData()));
                case "text" -> player.getWorld().spawn(at, TextDisplay.class, d -> d.text(Component.text("SF furniture")));
                default -> player.getWorld().spawn(at, ItemDisplay.class, d -> d.setItemStack(new ItemStack(Material.STICK)));
            };
            display.setPersistent(false);
            spawned.add(display.getUniqueId());
            made++;
            if (kind.equals("mix") && i % 2 == 0) {
                Interaction hit = player.getWorld().spawn(at, Interaction.class, d -> {
                    d.setInteractionWidth(1.0f);
                    d.setInteractionHeight(1.0f);
                });
                hit.setPersistent(false);
                spawned.add(hit.getUniqueId());
            }
        }
        getLogger().info("DISPLAYBENCH spawned " + made + " " + kind + " in " + (System.nanoTime() - started) / 1_000_000 + "ms total=" + spawned.size());
    }
}
