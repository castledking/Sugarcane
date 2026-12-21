package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

/** Disposable lab fixture measuring region tick cost of villager populations. Never install on a live server. */
public final class VillagerBench extends JavaPlugin {
    private final List<Location> placed = new ArrayList<>();
    private final List<UUID> spawned = new ArrayList<>();
    private ScheduledTask measuring;
    private final List<Long> deltas = new ArrayList<>();
    private long lastNanos;
    private java.util.Map<Long, Long> cpuStart = java.util.Map.of();
    private java.util.Map<Long, Long> allocStart = java.util.Map.of();
    private long gcStartMillis;
    private volatile boolean sampling;
    private final java.util.Map<String, Integer> hot = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int samples;

    private void startSampler() {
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
                    for (int i = 0; i < Math.min(6, stack.length); i++) {
                        hot.merge(stack[i].getClassName() + "." + stack[i].getMethodName(), 1, Integer::sum);
                    }
                }
                try {
                    Thread.sleep(5);
                } catch (InterruptedException ex) {
                    return;
                }
            }
        }, "VillagerBenchSampler");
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

    private static java.util.Map<Long, Long> regionAlloc() {
        var out = new java.util.HashMap<Long, Long>();
        if (!(java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean mx)) return out;
        if (!mx.isThreadAllocatedMemorySupported()) return out;
        if (!mx.isThreadAllocatedMemoryEnabled()) mx.setThreadAllocatedMemoryEnabled(true);
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().contains("Region Scheduler") || thread.getName().contains("Tick Thread")) {
                long bytes = mx.getThreadAllocatedBytes(thread.threadId());
                if (bytes >= 0) out.put(thread.threadId(), bytes);
            }
        }
        return out;
    }

    private static long gcMillis() {
        long total = 0;
        for (var gc : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            long time = gc.getCollectionTime();
            if (time > 0) total += time;
        }
        return total;
    }

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.villagerbench")) throw new IllegalStateException("Use only the disconnected fixture");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "build" -> player.getScheduler().run(this, task -> build(player, args[1], Integer.parseInt(args[2])), null);
            case "inspect" -> player.getScheduler().run(this, task -> inspect(args[1]), null);
            case "clear" -> player.getScheduler().run(this, task -> clear(), null);
            case "measure-start" -> {
                deltas.clear();
                cpuStart = regionCpu();
                allocStart = regionAlloc();
                gcStartMillis = gcMillis();
                startSampler();
                lastNanos = System.nanoTime();
                Location anchor = player.getLocation();
                measuring = Bukkit.getRegionScheduler().runAtFixedRate(this, anchor, task -> {
                    long now = System.nanoTime();
                    deltas.add(now - lastNanos);
                    lastNanos = now;
                }, 1, 1);
                getLogger().info("VILLAGERBENCH measuring");
            }
            case "measure-stop" -> {
                if (measuring != null) measuring.cancel();
                measuring = null;
                var sorted = deltas.stream().mapToLong(Long::longValue).sorted().toArray();
                if (sorted.length < 10) {
                    getLogger().info("VILLAGERBENCH_STATS label=" + args[1] + " ticks=" + sorted.length);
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
                long allocBytes = 0;
                for (var entry : regionAlloc().entrySet()) {
                    allocBytes += entry.getValue() - allocStart.getOrDefault(entry.getKey(), entry.getValue());
                }
                getLogger().info(String.format(java.util.Locale.ROOT,
                    "VILLAGERBENCH_STATS label=%s ticks=%d median_us=%d p95_us=%d max_us=%d mean_us=%.0f region_cpu_us_per_tick=%.0f alloc_kb_per_tick=%.1f gc_ms=%d",
                    args[1], sorted.length, median / 1000, p95 / 1000, max / 1000, mean / 1000.0,
                    cpuNs / 1000.0 / sorted.length, allocBytes / 1024.0 / sorted.length,
                    gcMillis() - gcStartMillis));
                sampling = false;
                if (samples > 0) {
                    hot.entrySet().stream()
                        .sorted((a, b) -> b.getValue() - a.getValue())
                        .limit(16)
                        .forEach(e -> getLogger().info(String.format(java.util.Locale.ROOT,
                            "VILLAGERBENCH_HOT label=%s samples=%d count=%d frame=%s",
                            args[1], samples, e.getValue(), e.getKey())));
                }
            }
            default -> { }
        }
        return true;
    }

    private Block set(Location at, Material material) {
        Block block = at.getBlock();
        block.setType(material, false);
        placed.add(at.clone());
        return block;
    }

    private void build(Player player, String scenario, int count) {
        long started = System.nanoTime();
        org.bukkit.World world = player.getWorld();
        int baseX = player.getLocation().getBlockX();
        int baseZ = player.getLocation().getBlockZ();
        int y = player.getLocation().getBlockY() + 4;
        int side = (int) Math.ceil(Math.sqrt(count));
        int half = side; // grid extent in blocks at spacing 2 is 2*side, centered via -side offset

        // Platform (and hall pits) first
        for (int gx = -half - 2; gx <= half + 2; gx++) {
            for (int gz = -half - 2; gz <= half + 2; gz++) {
                set(new Location(world, baseX + gx, y - 1, baseZ + gz), Material.STONE);
            }
        }
        boolean hall = scenario.equals("hall");
        boolean zombie = scenario.equals("roam-zombie");
        if (scenario.equals("golem")) {
            buildGolem(player, world, baseX, y, baseZ, count);
            return;
        }
        if (!hall && !scenario.equals("roam") && !zombie) {
            getLogger().warning("VILLAGERBENCH unknown scenario " + scenario);
            return;
        }
        int made = 0;
        for (int i = 0; i < count; i++) {
            int gx = (i % side) * 2 - side;
            int gz = (i / side) * 2 - side;
            Location cell = new Location(world, baseX + gx, y, baseZ + gz);
            if (hall) {
                // 2-deep pit the villager cannot climb out of, lectern at rim, bed row behind every 5th pit row
                cell.getBlock().setType(Material.AIR, false);
                placed.add(cell.clone());
                Location pitFloor = cell.clone().add(0, -1, 0);
                // platform top is y-1; deepen: remove platform block, floor is y-2 (set below)
                pitFloor.getBlock().setType(Material.AIR, false);
                set(cell.clone().add(0, -2, 0), Material.STONE);
                set(cell.clone().add(0, 0, -1), Material.LECTERN);
                if ((i / side) % 5 == 0 && (i % side) % 2 == 0) set(cell.clone().add(0, 0, 1), Material.RED_BED);
                Villager villager = world.spawn(cell.clone().add(0.5, -1, 0.5), Villager.class);
                villager.setProfession(Villager.Profession.LIBRARIAN);
                villager.setPersistent(false);
                spawned.add(villager.getUniqueId());
            } else {
                if (i % 7 == 0) set(cell.clone().add(1, 0, 0), Material.LECTERN);
                if (i % 11 == 0) set(cell.clone().add(-1, 0, 0), Material.RED_BED);
                Villager villager = world.spawn(cell.clone().add(0.5, 0, 0.5), Villager.class);
                villager.setProfession(Villager.Profession.LIBRARIAN);
                villager.setPersistent(false);
                spawned.add(villager.getUniqueId());
            }
            made++;
        }
        if (zombie) {
            Zombie z = world.spawn(new Location(world, baseX + 0.5, y, baseZ + 0.5), Zombie.class);
            z.setPersistent(false);
            spawned.add(z.getUniqueId());
        }
        getLogger().info("VILLAGERBENCH built " + scenario + " villagers=" + made + " blocks=" + placed.size()
            + " in " + (System.nanoTime() - started) / 1_000_000 + "ms");
    }

    private final java.util.List<io.papermc.paper.threadedregions.scheduler.ScheduledTask> drives = new java.util.ArrayList<>();

    private void setBed(org.bukkit.World world, int x, int y, int z) {
        org.bukkit.block.data.type.Bed foot = (org.bukkit.block.data.type.Bed) Material.RED_BED.createBlockData();
        foot.setFacing(org.bukkit.block.BlockFace.NORTH);
        foot.setPart(org.bukkit.block.data.type.Bed.Part.FOOT);
        Block footBlock = set(new Location(world, x, y, z), Material.RED_BED);
        footBlock.setBlockData(foot, false);
        org.bukkit.block.data.type.Bed head = (org.bukkit.block.data.type.Bed) Material.RED_BED.createBlockData();
        head.setFacing(org.bukkit.block.BlockFace.NORTH);
        head.setPart(org.bukkit.block.data.type.Bed.Part.HEAD);
        Block headBlock = set(new Location(world, x, y, z - 1), Material.RED_BED);
        headBlock.setBlockData(head, false);
    }

    /** Iron-farm shape: penned villagers, real beds, zombie in a central tube
     *  whose eye-level ring toggles stone/glass on a timer (sleep windows
     *  alternate with panic windows, the cycle golem summoning needs). */
    private void buildGolem(Player player, org.bukkit.World world, int baseX, int y, int baseZ, int count) {
        long started = System.nanoTime();
        for (int gx = -11; gx <= 11; gx++)
            for (int gz = -11; gz <= 11; gz++)
                set(new Location(world, baseX + gx, y - 1, baseZ + gz), Material.STONE);
        for (int i = -9; i <= 9; i++) {
            for (int dy = 0; dy < 2; dy++) {
                set(new Location(world, baseX + i, y + dy, baseZ - 9), Material.GLASS);
                set(new Location(world, baseX + i, y + dy, baseZ + 9), Material.GLASS);
                set(new Location(world, baseX - 9, y + dy, baseZ + i), Material.GLASS);
                set(new Location(world, baseX + 9, y + dy, baseZ + i), Material.GLASS);
            }
        }
        for (int i = 0; i < count; i++) {
            setBed(world, baseX - 8 + (i % 5) * 4, y, baseZ - 6 + (i / 5) * 4);
        }
        // Central zombie tube: glass ring, toggle ring at eye level, cap
        java.util.List<Location> ring = new java.util.ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                set(new Location(world, baseX + dx, y, baseZ + dz), Material.GLASS);
                ring.add(new Location(world, baseX + dx, y + 1, baseZ + dz));
                set(ring.getLast(), Material.STONE);
                set(new Location(world, baseX + dx, y + 2, baseZ + dz), Material.GLASS);
            }
        }
        set(new Location(world, baseX, y + 3, baseZ), Material.GLASS);
        Zombie zombieMob = world.spawn(new Location(world, baseX + 0.5, y, baseZ + 0.5), Zombie.class);
        zombieMob.setPersistent(false);
        spawned.add(zombieMob.getUniqueId());
        boolean[] visible = {false};
        drives.add(Bukkit.getRegionScheduler().runAtFixedRate(this,
            new Location(world, baseX, y, baseZ), task -> {
                visible[0] = !visible[0];
                for (Location at : ring) at.getBlock().setType(visible[0] ? Material.GLASS : Material.STONE, true);
            }, 300, 300));
        int made = 0;
        for (int i = 0; i < count; i++) {
            Villager villager = world.spawn(
                new Location(world, baseX - 6 + (i % 5) * 3 + 0.5, y, baseZ - 4 + (i / 5) * 3 + 0.5), Villager.class);
            villager.setProfession(Villager.Profession.NONE);
            villager.setPersistent(false);
            spawned.add(villager.getUniqueId());
            made++;
        }
        getLogger().info("VILLAGERBENCH built golem villagers=" + made + " blocks=" + placed.size()
            + " in " + (System.nanoTime() - started) / 1_000_000 + "ms");
    }

    private void inspect(String label) {
        List<Villager> villagers = new ArrayList<>();
        int golems = 0;
        org.bukkit.World world = null;
        for (UUID id : spawned) {
            var entity = Bukkit.getEntity(id);
            if (entity instanceof Villager villager) {
                villagers.add(villager);
                world = villager.getWorld();
            }
        }
        if (world != null) golems = world.getEntitiesByClass(IronGolem.class).size();
        int sampled = Math.min(200, villagers.size());
        int lobotomized = 0;
        int checked = 0;
        for (int i = 0; i < sampled; i++) {
            Villager villager = villagers.get((int) ((long) i * villagers.size() / Math.max(1, sampled)));
            try {
                Object handle = villager.getClass().getMethod("getHandle").invoke(villager);
                Object result = handle.getClass().getMethod("isLobotomized").invoke(handle);
                checked++;
                if (Boolean.TRUE.equals(result)) lobotomized++;
            } catch (ReflectiveOperationException ignored) {
                break;
            }
        }
        int sleeping = 0;
        for (Villager villager : villagers) if (villager.isSleeping()) sleeping++;
        getLogger().info("VILLAGERBENCH_INSPECT label=" + label + " villagers=" + villagers.size()
            + " golems_in_world=" + golems + " lobotomized=" + lobotomized + "/" + checked
            + " sleeping=" + sleeping);
        // Validity gates mirroring Villager.wantsToSpawnGolem/spawnGolemIfNeeded:
        // slept < 24000 ticks ago, no GOLEM_DETECTED_RECENTLY, bed ownership via
        // HOME memory, panic presence for VillagerPanicTrigger, and how many meet
        // the full gate (>=3 agreeing within 10 blocks is the panic-path quorum).
        if (!villagers.isEmpty()) {
            long now = villagers.getFirst().getWorld().getFullTime();
            int withHome = 0, sleptRecent = 0, neverSlept = 0, golemDetected = 0, panicking = 0, gateMet = 0;
            long minSleptAge = Long.MAX_VALUE;
            for (Villager villager : villagers) {
                if (villager.getMemory(org.bukkit.entity.memory.MemoryKey.HOME) != null) withHome++;
                Long slept = villager.getMemory(org.bukkit.entity.memory.MemoryKey.LAST_SLEPT);
                boolean recent = false;
                if (slept == null) {
                    neverSlept++;
                } else {
                    long age = now - slept;
                    minSleptAge = Math.min(minSleptAge, age);
                    if (age < 24000L) { sleptRecent++; recent = true; }
                }
                boolean detected = Boolean.TRUE.equals(
                    villager.getMemory(org.bukkit.entity.memory.MemoryKey.GOLEM_DETECTED_RECENTLY));
                if (detected) golemDetected++;
                if (Boolean.TRUE.equals(villager.getMemory(org.bukkit.entity.memory.MemoryKey.IS_PANICKING))) panicking++;
                if (recent && !detected) gateMet++;
            }
            getLogger().info("VILLAGERBENCH_GATES label=" + label + " now=" + now
                + " with_home=" + withHome + " slept_recent=" + sleptRecent
                + " never_slept=" + neverSlept + " min_slept_age=" + (minSleptAge == Long.MAX_VALUE ? -1 : minSleptAge)
                + " golem_detected_recently=" + golemDetected + " panicking=" + panicking
                + " wants_golem=" + gateMet);
        }
    }

    private void clear() {
        for (var drive : drives) drive.cancel();
        drives.clear();
        int blocks = 0;
        org.bukkit.World world = null;
        for (Location at : placed) {
            world = at.getWorld();
            at.getBlock().setType(Material.AIR, false);
            blocks++;
        }
        placed.clear();
        int gone = 0;
        for (UUID id : spawned) {
            var entity = Bukkit.getEntity(id);
            if (entity != null) {
                entity.remove();
                gone++;
            }
        }
        spawned.clear();
        if (world != null) {
            for (IronGolem golem : world.getEntitiesByClass(IronGolem.class)) golem.remove();
        }
        getLogger().info("VILLAGERBENCH cleared blocks=" + blocks + " entities=" + gone);
    }
}
