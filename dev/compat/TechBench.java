package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

/** Disposable lab fixture measuring TNT/explosion tick costs. Never install on a live server. */
public final class TechBench extends JavaPlugin {
    private final List<Location> placed = new ArrayList<>();
    private final List<int[]> craters = new ArrayList<>(); // x,y,z,radius scan boxes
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
                try { Thread.sleep(5); } catch (InterruptedException ex) { return; }
            }
        }, "TechBenchSampler");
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
        if (!Boolean.getBoolean("lab.techbench")) throw new IllegalStateException("Use only the disconnected fixture");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "build" -> player.getScheduler().run(this, task -> build(player, args[1], Integer.parseInt(args[2])), null);
            case "ignite" -> player.getScheduler().run(this, task -> ignite(player), null);
            case "count-crater" -> player.getScheduler().run(this, task -> countCrater(args[1]), null);
            case "count-live" -> player.getScheduler().run(this, task -> countLive(player, args[1]), null);
            case "clear" -> player.getScheduler().run(this, task -> clear(), null);
            case "measure-start" -> {
                driveExecutions.set(0);
                pistonTransitions = 0;
                pistonMaxExtended = 0;
                validityTicks = 0;
                pistonPrev = new boolean[pistonSpots.size()];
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
                    // Validity sampling every 5 ticks: piston extension transitions
                    if (!pistonSpots.isEmpty() && ++validityTicks % 5 == 0) {
                        int extended = 0;
                        for (int i = 0; i < pistonSpots.size(); i++) {
                            boolean ext = pistonSpots.get(i).getBlock().getBlockData()
                                instanceof org.bukkit.block.data.type.Piston p && p.isExtended();
                            if (ext) extended++;
                            if (ext != pistonPrev[i]) {
                                pistonTransitions++;
                                pistonPrev[i] = ext;
                            }
                        }
                        pistonMaxExtended = Math.max(pistonMaxExtended, extended);
                    }
                }, 1, 1);
                getLogger().info("TECHBENCH measuring");
            }
            case "measure-stop" -> {
                if (measuring != null) measuring.cancel();
                measuring = null;
                var sorted = deltas.stream().mapToLong(Long::longValue).sorted().toArray();
                if (sorted.length < 10) {
                    getLogger().info("TECHBENCH_STATS label=" + args[1] + " ticks=" + sorted.length);
                    return true;
                }
                long median = sorted[sorted.length / 2];
                long p95 = sorted[(int) (sorted.length * 0.95)];
                long max = sorted[sorted.length - 1];
                double mean = deltas.stream().mapToLong(Long::longValue).average().orElse(0);
                long cpuNs = 0;
                for (var entry : regionCpu().entrySet()) cpuNs += entry.getValue() - cpuStart.getOrDefault(entry.getKey(), entry.getValue());
                long allocBytes = 0;
                for (var entry : regionAlloc().entrySet()) allocBytes += entry.getValue() - allocStart.getOrDefault(entry.getKey(), entry.getValue());
                getLogger().info(String.format(java.util.Locale.ROOT,
                    "TECHBENCH_STATS label=%s ticks=%d median_us=%d p95_us=%d max_us=%d mean_us=%.0f region_cpu_us_per_tick=%.0f alloc_kb_per_tick=%.1f gc_ms=%d",
                    args[1], sorted.length, median / 1000, p95 / 1000, max / 1000, mean / 1000.0,
                    cpuNs / 1000.0 / sorted.length, allocBytes / 1024.0 / sorted.length, gcMillis() - gcStartMillis));
                // Per-worker CPU split for the scheduling audit
                var mx = java.lang.management.ManagementFactory.getThreadMXBean();
                for (Thread thread : Thread.getAllStackTraces().keySet()) {
                    if (!thread.getName().contains("Region Scheduler") && !thread.getName().contains("Tick Thread")) continue;
                    long now = mx.getThreadCpuTime(thread.threadId());
                    long deltaMs = (now - cpuStart.getOrDefault(thread.threadId(), now)) / 1_000_000;
                    getLogger().info(String.format(java.util.Locale.ROOT,
                        "TECHBENCH_THREAD label=%s thread=%s cpu_ms=%d ticks=%d",
                        args[1], thread.getName(), deltaMs, sorted.length));
                }
                getLogger().info(String.format(java.util.Locale.ROOT,
                    "TECHBENCH_VALIDITY label=%s drive_executions=%d piston_transitions=%d piston_max_extended=%d pistons=%d validity_ticks=%d",
                    args[1], driveExecutions.get(), pistonTransitions, pistonMaxExtended,
                    pistonSpots.size(), validityTicks));
                sampling = false;
                if (samples > 0) {
                    hot.entrySet().stream()
                        .sorted((a, b) -> b.getValue() - a.getValue())
                        .limit(14)
                        .forEach(e -> getLogger().info(String.format(java.util.Locale.ROOT,
                            "TECHBENCH_HOT label=%s samples=%d count=%d frame=%s", args[1], samples, e.getValue(), e.getKey())));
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

    /** Place with physics so neighbours (pistons, wire shapes) see the change. */
    private Block setP(Location at, Material material) {
        Block block = at.getBlock();
        block.setType(material, true);
        placed.add(at.clone());
        return block;
    }

    private final List<ScheduledTask> drives = new ArrayList<>();
    private final java.util.concurrent.atomic.AtomicLong driveExecutions = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.List<Location> pistonSpots = new ArrayList<>();
    private boolean[] pistonPrev = new boolean[0];
    private long pistonTransitions;
    private int pistonMaxExtended;
    private long validityTicks;

    private final List<Location> tntSpots = new ArrayList<>();

    private void build(Player player, String scenario, int count) {
        long started = System.nanoTime();
        World world = player.getWorld();
        int baseX = player.getLocation().getBlockX();
        int baseZ = player.getLocation().getBlockZ();
        int y = player.getLocation().getBlockY() + 4;
        tntSpots.clear();
        craters.clear();
        observers.clear();
        pistonSpots.clear();
        switch (scenario) {
            case "tnt-open" -> {
                // count TNT on a stone slab grid, 12 apart so craters stay independent
                int side = (int) Math.ceil(Math.sqrt(count));
                for (int i = 0; i < count; i++) {
                    int gx = (i % side) * 12 - side * 6;
                    int gz = (i / side) * 12 - side * 6;
                    for (int dx = -5; dx <= 5; dx++)
                        for (int dz = -5; dz <= 5; dz++)
                            for (int dy = -2; dy <= 0; dy++)
                                set(new Location(world, baseX + gx + dx, y + dy, baseZ + gz + dz), Material.STONE);
                    Location spot = new Location(world, baseX + gx, y + 1, baseZ + gz);
                    tntSpots.add(spot);
                    craters.add(new int[]{spot.getBlockX(), y - 2, spot.getBlockZ(), 6, 5});
                }
            }
            case "tnt-cluster" -> {
                int size = (int) Math.ceil(Math.cbrt(count));
                for (int dx = 0; dx < size; dx++)
                    for (int dy = 0; dy < size; dy++)
                        for (int dz = 0; dz < size; dz++)
                            set(new Location(world, baseX + dx, y + dy, baseZ + dz), Material.TNT);
                for (int dx = -8; dx < size + 8; dx++)
                    for (int dz = -8; dz < size + 8; dz++)
                        set(new Location(world, baseX + dx, y - 1, baseZ + dz), Material.STONE);
                tntSpots.add(new Location(world, baseX + size / 2, y + size, baseZ + size / 2));
                craters.add(new int[]{baseX + size / 2, y - 1, baseZ + size / 2, size + 10, size + 6});
            }
            case "tnt-buried" -> {
                int side = (int) Math.ceil(Math.sqrt(count));
                for (int i = 0; i < count; i++) {
                    int gx = (i % side) * 14 - side * 7;
                    int gz = (i / side) * 14 - side * 7;
                    for (int dx = -6; dx <= 6; dx++)
                        for (int dy = -6; dy <= 6; dy++)
                            for (int dz = -6; dz <= 6; dz++)
                                set(new Location(world, baseX + gx + dx, y + dy, baseZ + gz + dz), Material.STONE);
                    Location spot = new Location(world, baseX + gx, y, baseZ + gz);
                    spot.getBlock().setType(Material.AIR, false);
                    tntSpots.add(spot);
                    craters.add(new int[]{spot.getBlockX(), y - 6, spot.getBlockZ(), 7, 13});
                }
            }
            case "tnt-entities" -> {
                for (int dx = -14; dx <= 14; dx++)
                    for (int dz = -14; dz <= 14; dz++)
                        for (int dy = -2; dy <= 0; dy++)
                            set(new Location(world, baseX + dx, y + dy, baseZ + dz), Material.STONE);
                java.util.Random random = new java.util.Random(42);
                for (int i = 0; i < count; i++) {
                    Location drop = new Location(world, baseX - 12 + random.nextInt(25), y + 2, baseZ - 12 + random.nextInt(25));
                    Item item = world.dropItem(drop, new ItemStack(Material.COBBLESTONE, 1));
                    item.setPersistent(false);
                }
                tntSpots.add(new Location(world, baseX, y + 1, baseZ));
                craters.add(new int[]{baseX, y - 2, baseZ, 8, 6});
            }
            case "rails-loops" -> {
                // count minecarts distributed over square powered loops (side 16)
                int cartsPerLoop = 10;
                int loops = Math.max(1, count / cartsPerLoop);
                for (int loop = 0; loop < loops; loop++) {
                    int ox = baseX + (loop % 4) * 24 - 48;
                    int oz = baseZ + (loop / 4) * 24 - 24;
                    int side = 16;
                    java.util.List<Location> track = new ArrayList<>();
                    for (int i = 0; i <= side; i++) {
                        track.add(new Location(world, ox + i, y, oz));
                        track.add(new Location(world, ox + i, y, oz + side));
                        if (i > 0 && i < side) {
                            track.add(new Location(world, ox, y, oz + i));
                            track.add(new Location(world, ox + side, y, oz + i));
                        }
                    }
                    int idx = 0;
                    for (Location at : track) {
                        set(at.clone().add(0, -1, 0), idx % 8 == 0 ? Material.REDSTONE_BLOCK : Material.STONE);
                        boolean corner = (at.getBlockX() == ox || at.getBlockX() == ox + side)
                            && (at.getBlockZ() == oz || at.getBlockZ() == oz + side);
                        Material rail = corner ? Material.RAIL : (idx % 8 == 4 ? Material.DETECTOR_RAIL : Material.POWERED_RAIL);
                        set(at, rail);
                        idx++;
                    }
                    // Let rail shapes settle with one physics pass (setType with the
                    // same material is a no-op in Bukkit, so re-apply BlockData)
                    for (Location at : track) {
                        Block rail = at.getBlock();
                        rail.setBlockData(rail.getBlockData(), true);
                    }
                    // Spawn spaced along the ordered perimeter so carts run free
                    java.util.List<Location> perimeter = new ArrayList<>();
                    java.util.List<org.bukkit.util.Vector> tangents = new ArrayList<>();
                    for (int i = 0; i < side; i++) { perimeter.add(new Location(world, ox + i, y, oz)); tangents.add(new org.bukkit.util.Vector(0.4, 0, 0)); }
                    for (int i = 0; i < side; i++) { perimeter.add(new Location(world, ox + side, y, oz + i)); tangents.add(new org.bukkit.util.Vector(0, 0, 0.4)); }
                    for (int i = 0; i < side; i++) { perimeter.add(new Location(world, ox + side - i, y, oz + side)); tangents.add(new org.bukkit.util.Vector(-0.4, 0, 0)); }
                    for (int i = 0; i < side; i++) { perimeter.add(new Location(world, ox, y, oz + side - i)); tangents.add(new org.bukkit.util.Vector(0, 0, -0.4)); }
                    int step = Math.max(2, perimeter.size() / cartsPerLoop);
                    for (int c = 0; c < cartsPerLoop; c++) {
                        int atIdx = Math.min(perimeter.size() - 1, c * step);
                        Location spawn = perimeter.get(atIdx).clone().add(0.5, 1, 0.5);
                        org.bukkit.entity.Minecart cart = (org.bukkit.entity.Minecart)
                            world.spawnEntity(spawn, EntityType.MINECART);
                        cart.setVelocity(tangents.get(atIdx));
                    }
                }
            }
            case "redstone-clocks" -> {
                // count observer-pair clocks, each driving a 10-dust line into a lamp
                for (int i = 0; i < count; i++) {
                    int ox = baseX + (i % 10) * 16 - 80;
                    int oz = baseZ + (i / 10) * 6 - 30;
                    for (int dx = -12; dx <= 2; dx++) set(new Location(world, ox + dx, y - 1, oz), Material.STONE);
                    setObserver(new Location(world, ox, y, oz), org.bukkit.block.BlockFace.EAST);
                    setObserver(new Location(world, ox + 1, y, oz), org.bukkit.block.BlockFace.WEST);
                    for (int dx = -10; dx <= -1; dx++) set(new Location(world, ox + dx, y, oz), Material.REDSTONE_WIRE);
                    set(new Location(world, ox - 11, y, oz), Material.REDSTONE_LAMP);
                }
                kickObservers(player);
            }
            case "pistons-wall" -> {
                // count sticky pistons in rows of 10, one observer clock per row
                int rows = Math.max(1, count / 10);
                for (int r = 0; r < rows; r++) {
                    int oz = baseZ + r * 6 - rows * 3;
                    int ox = baseX - 40;
                    // Trunk dust line one block north of the repeaters: diode
                    // FACING=NORTH reads input from the north block, so the trunk
                    // must run on the input side of the branch repeaters.
                    for (int dx = -14; dx <= 20; dx++) {
                        set(new Location(world, ox + dx, y - 1, oz), Material.STONE);
                        set(new Location(world, ox + dx, y - 1, oz - 1), Material.STONE);
                    }
                    // Physics placement: wire placed without it keeps default
                    // NONE connection shapes and emits 0 to the repeaters.
                    for (int dx = -10; dx <= 19; dx++) setP(new Location(world, ox + dx, y, oz - 1), Material.REDSTONE_WIRE);
                    // Plugin-driven 10-tick 50% duty drive (observer pulses are too
                    // short for piston block events; this exercises real motion).
                    // Mid-line so dust signal (15-block decay) reaches every piston.
                    Location driveAt = new Location(world, ox + 5, y, oz - 1);
                    set(driveAt, Material.AIR);
                    boolean[] on = {false};
                    drives.add(Bukkit.getRegionScheduler().runAtFixedRate(this, driveAt, task -> {
                        driveExecutions.incrementAndGet();
                        on[0] = !on[0];
                        driveAt.getBlock().setType(on[0] ? Material.REDSTONE_BLOCK : Material.AIR, true);
                    }, 10, 10));
                    for (int pIdx = 0; pIdx < 10; pIdx++) {
                        Location pistonAt = new Location(world, ox + pIdx * 2, y, oz + 1);
                        set(pistonAt.clone().add(0, -1, 0), Material.STONE);
                        Block piston = set(pistonAt, Material.STICKY_PISTON);
                        pistonSpots.add(pistonAt.clone());
                        org.bukkit.block.data.Directional dir =
                            (org.bukkit.block.data.Directional) piston.getBlockData();
                        dir.setFacing(org.bukkit.block.BlockFace.UP);
                        piston.setBlockData(dir, false);
                        set(pistonAt.clone().add(0, 1, 0), Material.STONE);
                    }
                    // Branch into each piston through a repeater. Vanilla diode
                    // FACING points toward the INPUT block (DiodeBlock reads
                    // pos.relative(FACING)), so NORTH reads the trunk wire at
                    // oz-1 and outputs south into the piston at oz+1. (SOUTH
                    // here silently reversed every branch: valid fixture bug.)
                    for (int pIdx = 0; pIdx < 10; pIdx++) {
                        Block branch = setP(new Location(world, ox + pIdx * 2, y, oz), Material.REPEATER);
                        org.bukkit.block.data.type.Repeater rep =
                            (org.bukkit.block.data.type.Repeater) branch.getBlockData();
                        rep.setFacing(org.bukkit.block.BlockFace.NORTH);
                        rep.setDelay(1);
                        branch.setBlockData(rep, true);
                    }
                    // Trunk wire was placed before the repeaters existed, so its
                    // south connection shape is stale NONE and it emits 0 into
                    // each repeater despite POWER=15. Set it explicitly.
                    for (int pIdx = 0; pIdx < 10; pIdx++) {
                        Block w = world.getBlockAt(ox + pIdx * 2, y, oz - 1);
                        if (w.getBlockData() instanceof org.bukkit.block.data.type.RedstoneWire rw) {
                            rw.setFace(org.bukkit.block.BlockFace.SOUTH,
                                org.bukkit.block.data.type.RedstoneWire.Connection.SIDE);
                            w.setBlockData(rw, true);
                        }
                    }
                    for (int pIdx = 0; pIdx < 10; pIdx++) {
                        Block p = world.getBlockAt(ox + pIdx * 2, y, oz + 1);
                        org.bukkit.block.data.BlockData data = p.getBlockData();
                        p.setBlockData(data, true);
                    }
                }
                getLogger().info("TECHBENCH piston drives started rows=" + drives.size());
            }
            case "piston-check" -> {
                // Diagnostic: thirds of `count` sticky pistons are (a) powered by a
                // redstone block beside the base, (b) powered through one dust
                // beside the base fed by a redstone block, (c) unpowered controls.
                // count-live then reads extended/total to isolate geometry vs phase.
                for (int i = 0; i < count; i++) {
                    int ox = baseX + (i % 10) * 4 - 20;
                    int oz = baseZ + (i / 10) * 5 - 10;
                    int kind = i % 3;
                    set(new Location(world, ox, y - 1, oz), Material.STONE);
                    Block piston = set(new Location(world, ox, y, oz), Material.STICKY_PISTON);
                    pistonSpots.add(new Location(world, ox, y, oz));
                    org.bukkit.block.data.Directional dir =
                        (org.bukkit.block.data.Directional) piston.getBlockData();
                    dir.setFacing(org.bukkit.block.BlockFace.UP);
                    piston.setBlockData(dir, true);
                    set(new Location(world, ox, y + 1, oz), Material.STONE);
                    set(new Location(world, ox, y - 1, oz - 1), Material.STONE);
                    set(new Location(world, ox, y - 1, oz - 2), Material.STONE);
                    if (kind == 0) {
                        setP(new Location(world, ox, y, oz - 1), Material.REDSTONE_BLOCK);
                    } else if (kind == 1) {
                        Block wire = setP(new Location(world, ox, y, oz - 1), Material.REDSTONE_WIRE);
                        wire.setBlockData(wire.getBlockData(), true);
                        setP(new Location(world, ox, y, oz - 2), Material.REDSTONE_BLOCK);
                    }
                }
            }
            default -> {
                getLogger().warning("TECHBENCH unknown scenario " + scenario);
                return;
            }
        }
        getLogger().info("TECHBENCH built " + scenario + " x" + count + " blocks=" + placed.size()
            + " in " + (System.nanoTime() - started) / 1_000_000 + "ms");
    }

    private final List<Location> observers = new ArrayList<>();

    private void setObserver(Location at, org.bukkit.block.BlockFace facing) {
        Block block = set(at, Material.OBSERVER);
        org.bukkit.block.data.Directional dir = (org.bukkit.block.data.Directional) block.getBlockData();
        dir.setFacing(facing);
        block.setBlockData(dir, false);
        observers.add(at.clone());
    }

    private void kickObservers(Player player) {
        // One physics-applying re-set per pair: the neighbour update in front
        // of the paired observer starts the clock.
        for (int i = 0; i + 1 < observers.size(); i += 2) {
            Block b = observers.get(i + 1).getBlock();
            org.bukkit.block.data.BlockData data = b.getBlockData();
            b.setType(Material.AIR, true);
            b.setBlockData(data, true);
        }
        getLogger().info("TECHBENCH kicked observer pairs=" + observers.size() / 2);
    }

    private void countLive(Player player, String label) {
        World world = player.getWorld();
        long carts = world.getEntitiesByClass(org.bukkit.entity.Minecart.class).size();
        long moving = world.getEntitiesByClass(org.bukkit.entity.Minecart.class).stream()
            .filter(c -> c.getVelocity().lengthSquared() > 0.0004).count();
        long lampsLit = 0, lamps = 0, pistonsExtended = 0, pistons = 0, dustPowered = 0, dust = 0, repeatersPowered = 0, repeaters = 0;
        for (Location at : placed) {
            Block b = at.getBlock();
            switch (b.getType()) {
                case REDSTONE_LAMP -> {
                    lamps++;
                    if (b.getBlockData() instanceof org.bukkit.block.data.Lightable l && l.isLit()) lampsLit++;
                }
                case STICKY_PISTON, PISTON -> {
                    pistons++;
                    if (b.getBlockData() instanceof org.bukkit.block.data.type.Piston p && p.isExtended()) pistonsExtended++;
                }
                case REDSTONE_WIRE -> {
                    dust++;
                    if (b.getBlockData() instanceof org.bukkit.block.data.type.RedstoneWire w && w.getPower() > 0) dustPowered++;
                }
                case REPEATER -> {
                    repeaters++;
                    if (b.getBlockData() instanceof org.bukkit.block.data.type.Repeater r && r.isPowered()) repeatersPowered++;
                }
                default -> { }
            }
        }
        getLogger().info("TECHBENCH_LIVE label=" + label + " carts=" + carts + " moving=" + moving
            + " lamps_lit=" + lampsLit + "/" + lamps + " pistons_extended=" + pistonsExtended + "/" + pistons
            + " dust_powered=" + dustPowered + "/" + dust + " repeaters_powered=" + repeatersPowered + "/" + repeaters);
    }

    private void ignite(Player player) {
        int primed = 0;
        for (Location spot : tntSpots) {
            TNTPrimed tnt = (TNTPrimed) player.getWorld().spawnEntity(spot.clone().add(0.5, 0, 0.5), EntityType.TNT);
            tnt.setFuseTicks(20);
            primed++;
        }
        getLogger().info("TECHBENCH ignited primed=" + primed);
    }

    private void countCrater(String label) {
        long air = 0;
        long total = 0;
        long items = 0;
        for (int[] box : craters) {
            int cx = box[0], minY = box[1], cz = box[2], radius = box[3], height = box[4];
            for (int dx = -radius; dx <= radius; dx++)
                for (int dy = 0; dy < height; dy++)
                    for (int dz = -radius; dz <= radius; dz++) {
                        total++;
                        Block block = placed.isEmpty() ? null : placed.getFirst().getWorld().getBlockAt(cx + dx, minY + dy, cz + dz);
                        if (block != null && block.getType().isAir()) air++;
                    }
        }
        if (!placed.isEmpty()) items = placed.getFirst().getWorld().getEntitiesByClass(Item.class).size();
        getLogger().info("TECHBENCH_CRATER label=" + label + " air=" + air + " scanned=" + total + " item_entities=" + items);
    }

    private void clear() {
        World world = null;
        for (Location at : placed) {
            world = at.getWorld();
            at.getBlock().setType(Material.AIR, false);
        }
        int blocks = placed.size();
        placed.clear();
        tntSpots.clear();
        craters.clear();
        int items = 0;
        if (world != null) {
            for (Item item : world.getEntitiesByClass(Item.class)) { item.remove(); items++; }
            for (TNTPrimed tnt : world.getEntitiesByClass(TNTPrimed.class)) tnt.remove();
            for (org.bukkit.entity.Minecart cart : world.getEntitiesByClass(org.bukkit.entity.Minecart.class)) cart.remove();
        }
        observers.clear();
        for (ScheduledTask drive : drives) drive.cancel();
        drives.clear();
        pistonSpots.clear();
        getLogger().info("TECHBENCH cleared blocks=" + blocks + " items=" + items);
    }
}
