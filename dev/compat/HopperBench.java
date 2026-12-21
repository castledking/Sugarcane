package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Hopper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

/** Disposable lab fixture measuring region tick cost of hopper grids. Never install on a live server. */
public final class HopperBench extends JavaPlugin implements Listener {
    private final List<Location> placed = new ArrayList<>();
    private final List<Location> destinations = new ArrayList<>();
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
    private volatile long moveEvents;
    private volatile long pickupEvents;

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
                    for (int i = 0; i < Math.min(5, stack.length); i++) {
                        hot.merge(stack[i].getClassName() + "." + stack[i].getMethodName(), 1, Integer::sum);
                    }
                }
                try {
                    Thread.sleep(5);
                } catch (InterruptedException ex) {
                    return;
                }
            }
        }, "HopperBenchSampler");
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
        if (!Boolean.getBoolean("lab.hopperbench")) throw new IllegalStateException("Use only the disconnected fixture");
        String listeners = System.getProperty("lab.hopperbench.listeners", "none");
        if (!listeners.equals("none")) {
            getServer().getPluginManager().registerEvents(this, this);
            getLogger().info("HOPPERBENCH listeners=" + listeners);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(InventoryMoveItemEvent event) {
        moveEvents++;
        if ("read".equals(System.getProperty("lab.hopperbench.listeners"))) event.getItem();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPickup(InventoryPickupItemEvent event) {
        pickupEvents++;
        if ("read".equals(System.getProperty("lab.hopperbench.listeners"))) event.getItem();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "build" -> player.getScheduler().run(this, task -> build(player, args[1], Integer.parseInt(args[2])), null);
            case "drop-items" -> player.getScheduler().run(this, task -> dropItems(player), null);
            case "count" -> player.getScheduler().run(this, task -> count(args[1]), null);
            case "xr-build-hopper" -> player.getScheduler().run(this, task -> xrBuildHopper(player), null);
            case "xr-build-chest" -> player.getScheduler().run(this, task -> xrBuildChest(player), null);
            case "xr-count" -> xrCount(args[1]);
            case "xr-fill" -> xrFill();
            case "xr-control" -> player.getScheduler().run(this, task -> xrControl(player), null);
            case "xr2-own" -> player.getScheduler().run(this, task -> {
                Location at = new Location(player.getWorld(), Integer.parseInt(args[1]), player.getLocation().getBlockY(), Integer.parseInt(args[2]));
                getLogger().info("HOPPERBENCH_XR2 own player=" + player.getName() + " at=" + args[1] + "," + args[2]
                    + " owned=" + Bukkit.isOwnedByCurrentRegion(at));
            }, null);
            case "xr2-hopper" -> player.getScheduler().run(this, task -> {
                Location at = new Location(player.getWorld(), Integer.parseInt(args[1]), player.getLocation().getBlockY() + 4, Integer.parseInt(args[2]));
                xrHopperLoc = at;
                getLogger().info("HOPPERBENCH_XR2 hopper_place owned=" + Bukkit.isOwnedByCurrentRegion(at));
                hopper(at, BlockFace.EAST, new ItemStack(Material.COBBLESTONE, 64));
            }, null);
            case "xr2-chest-remote" -> {
                Location at = new Location(player.getWorld(), Integer.parseInt(args[1]), player.getLocation().getBlockY() + 4, Integer.parseInt(args[2]));
                xrChestLoc = at;
                Bukkit.getRegionScheduler().run(this, at, task -> {
                    getLogger().info("HOPPERBENCH_XR2 chest_remote_place owned=" + Bukkit.isOwnedByCurrentRegion(at));
                    chest(at, null, false);
                });
            }
            case "xr2-chest" -> player.getScheduler().run(this, task -> {
                Location at = new Location(player.getWorld(), Integer.parseInt(args[1]), player.getLocation().getBlockY() + 4, Integer.parseInt(args[2]));
                xrChestLoc = at;
                getLogger().info("HOPPERBENCH_XR2 chest_place owned=" + Bukkit.isOwnedByCurrentRegion(at));
                chest(at, null, false); // counted via xr-count, keep control counts isolated
            }, null);
            case "xr-control-count" -> player.getScheduler().run(this, task -> count("xr-control"), null);
            case "clear" -> player.getScheduler().run(this, task -> clear(), null);
            case "measure-start" -> {
                deltas.clear();
                moveEvents = 0;
                pickupEvents = 0;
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
                getLogger().info("HOPPERBENCH measuring");
            }
            case "measure-stop" -> {
                if (measuring != null) measuring.cancel();
                measuring = null;
                var sorted = deltas.stream().mapToLong(Long::longValue).sorted().toArray();
                if (sorted.length < 10) {
                    getLogger().info("HOPPERBENCH_STATS label=" + args[1] + " ticks=" + sorted.length);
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
                    "HOPPERBENCH_STATS label=%s ticks=%d median_us=%d p95_us=%d max_us=%d mean_us=%.0f region_cpu_us_per_tick=%.0f alloc_kb_per_tick=%.1f gc_ms=%d move_events=%d pickup_events=%d",
                    args[1], sorted.length, median / 1000, p95 / 1000, max / 1000, mean / 1000.0,
                    cpuNs / 1000.0 / sorted.length, allocBytes / 1024.0 / sorted.length,
                    gcMillis() - gcStartMillis, moveEvents, pickupEvents));
                sampling = false;
                if (samples > 0) {
                    hot.entrySet().stream()
                        .sorted((a, b) -> b.getValue() - a.getValue())
                        .limit(14)
                        .forEach(e -> getLogger().info(String.format(java.util.Locale.ROOT,
                            "HOPPERBENCH_HOT label=%s samples=%d count=%d frame=%s",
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

    private void hopper(Location at, BlockFace facing, ItemStack fill) {
        hopper(at, facing, fill, true);
    }

    private void hopper(Location at, BlockFace facing, ItemStack fill, boolean enabled) {
        Block block = set(at, Material.HOPPER);
        var data = (org.bukkit.block.data.type.Hopper) block.getBlockData();
        data.setFacing(facing);
        data.setEnabled(enabled);
        block.setBlockData(data, false);
        if (fill != null && block.getState() instanceof Hopper hopper) {
            Inventory inv = hopper.getInventory();
            for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, fill.clone());
            hopper.update(true, false);
        }
    }

    private void chest(Location at, ItemStack fill, boolean destination) {
        Block block = set(at, Material.CHEST);
        if (fill != null && block.getState() instanceof Chest chest) {
            Inventory inv = chest.getInventory();
            for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, fill.clone());
            chest.update(true, false);
        }
        if (destination) destinations.add(at.clone());
    }

    private void build(Player player, String scenario, int count) {
        long started = System.nanoTime();
        Location base = player.getLocation();
        int y = base.getBlockY() + 4;
        int side = (int) Math.ceil(Math.sqrt(count));
        ItemStack cobble64 = new ItemStack(Material.COBBLESTONE, 64);
        int made = 0;
        for (int i = 0; i < count; i++) {
            int gx = (i % side) * 2 - side;
            int gz = (i / side) * 2 - side;
            Location at = new Location(base.getWorld(), base.getBlockX() + gx, y, base.getBlockZ() + gz);
            switch (scenario) {
                case "empty-open" -> hopper(at, BlockFace.DOWN, null);
                case "empty-blocked" -> {
                    hopper(at, BlockFace.DOWN, null);
                    set(at.clone().add(0, 1, 0), Material.STONE);
                }
                case "locked" -> {
                    // Powered state set directly: physics-off placement would never
                    // deliver the neighbor update that flips ENABLED.
                    set(at.clone().add(0, -1, 0), Material.REDSTONE_BLOCK);
                    hopper(at, BlockFace.DOWN, cobble64, false);
                }
                case "full-dest" -> {
                    chest(at.clone().add(0, -1, 0), cobble64, false);
                    hopper(at, BlockFace.DOWN, cobble64);
                }
                case "chain" -> {
                    // count = number of 3-hopper vertical chains fed by a full chest
                    chest(at.clone().add(0, 4, 0), cobble64, false);
                    hopper(at.clone().add(0, 3, 0), BlockFace.DOWN, null);
                    hopper(at.clone().add(0, 2, 0), BlockFace.DOWN, null);
                    hopper(at.clone().add(0, 1, 0), BlockFace.DOWN, null);
                    chest(at, null, true);
                }
                case "composter" -> {
                    set(at.clone().add(0, -1, 0), Material.COMPOSTER);
                    hopper(at, BlockFace.DOWN, new ItemStack(Material.WHEAT_SEEDS, 64));
                    hopper(at.clone().add(0, -2, 0), BlockFace.DOWN, null);
                }
                case "item-drop" -> hopper(at, BlockFace.DOWN, null); // items arrive via drop-items during measurement
                case "minecart" -> {
                    set(at.clone().add(0, -1, 0), Material.STONE);
                    set(at, Material.RAIL);
                    HopperMinecart cart = base.getWorld().spawn(at.clone().add(0.5, 0.2, 0.5), HopperMinecart.class);
                    cart.setPersistent(false);
                    spawned.add(cart.getUniqueId());
                    chest(at.clone().add(0, 2, 0), null, false);
                }
                default -> {
                    getLogger().warning("HOPPERBENCH unknown scenario " + scenario);
                    return;
                }
            }
            made++;
        }
        // Region-threaded block updates apply asynchronously; report lock state for the locked scenario.
        String extra = "";
        if (scenario.equals("locked")) {
            long disabled = placed.stream()
                .filter(loc -> loc.getBlock().getType() == Material.HOPPER)
                .filter(loc -> loc.getBlock().getBlockData() instanceof org.bukkit.block.data.type.Hopper data && !data.isEnabled())
                .count();
            extra = " locked_disabled=" + disabled;
        }
        getLogger().info("HOPPERBENCH built " + scenario + " x" + made + " blocks=" + placed.size()
            + " in " + (System.nanoTime() - started) / 1_000_000 + "ms" + extra);
    }

    private void dropItems(Player player) {
        int dropped = 0;
        for (Location at : placed) {
            if (at.getBlock().getType() != Material.HOPPER) continue;
            Item item = player.getWorld().dropItem(at.clone().add(0.5, 1.1, 0.5), new ItemStack(Material.COBBLESTONE, 64));
            item.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
            item.setPersistent(false);
            spawned.add(item.getUniqueId());
            dropped++;
        }
        getLogger().info("HOPPERBENCH dropped items=" + dropped);
    }

    private Location xrHopperLoc;
    private Location xrChestLoc;

    /** Place a full hopper facing east at the last block column this region owns. */
    private void xrBuildHopper(Player player) {
        Location base = player.getLocation();
        int y = base.getBlockY() + 4;
        int z = base.getBlockZ();
        int ownedX = base.getBlockX();
        while (ownedX < base.getBlockX() + 320
            && Bukkit.isOwnedByCurrentRegion(new Location(base.getWorld(), ownedX + 1, y, z))) {
            ownedX++;
        }
        xrHopperLoc = new Location(base.getWorld(), ownedX, y, z);
        xrChestLoc = new Location(base.getWorld(), ownedX + 1, y, z);
        boolean chestOwned = Bukkit.isOwnedByCurrentRegion(xrChestLoc);
        // Built empty: filling happens only after the player returns west, so the
        // setup walk (which temporarily merges both sides) cannot transfer items.
        hopper(xrHopperLoc, BlockFace.EAST, null);
        getLogger().info("HOPPERBENCH_XR hopper=" + ownedX + "," + y + "," + z
            + " chest_x=" + (ownedX + 1) + " chest_owned_by_hopper_region=" + chestOwned);
    }

    /** Place the destination chest; run while the player stands at the chest side. */
    private void xrBuildChest(Player player) {
        if (xrChestLoc == null) {
            getLogger().warning("HOPPERBENCH_XR chest requested before hopper");
            return;
        }
        if (!Bukkit.isOwnedByCurrentRegion(xrChestLoc)) {
            getLogger().info("HOPPERBENCH_XR chest_deferred player_x=" + player.getLocation().getBlockX());
            return;
        }
        chest(xrChestLoc, null, true);
        getLogger().info("HOPPERBENCH_XR chest_built owned_now=true");
    }

    /** Fill the boundary hopper on its owning region once setup is complete. */
    private void xrFill() {
        if (xrHopperLoc == null) return;
        Bukkit.getRegionScheduler().run(this, xrHopperLoc, task -> {
            if (xrHopperLoc.getBlock().getState() instanceof Hopper hopper) {
                Inventory inv = hopper.getInventory();
                for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, new ItemStack(Material.COBBLESTONE, 64));
                hopper.update(true, false);
                getLogger().info("HOPPERBENCH_XR filled hopper owned=" + Bukkit.isOwnedByCurrentRegion(xrHopperLoc));
            }
        });
    }

    /** Count hopper and chest contents on whichever region owns each location. */
    private void xrCount(String label) {
        if (xrHopperLoc != null) {
            Bukkit.getRegionScheduler().run(this, xrHopperLoc, task -> {
                long items = -1;
                if (xrHopperLoc.getBlock().getState() instanceof Hopper hopper) {
                    items = 0;
                    for (ItemStack stack : hopper.getInventory().getContents()) if (stack != null) items += stack.getAmount();
                }
                getLogger().info("HOPPERBENCH_XR_COUNT label=" + label + " side=hopper items=" + items);
            });
        }
        if (xrChestLoc != null) {
            Bukkit.getRegionScheduler().run(this, xrChestLoc, task -> {
                long items = -1;
                if (xrChestLoc.getBlock().getState() instanceof Chest chest) {
                    items = 0;
                    for (ItemStack stack : chest.getInventory().getContents()) if (stack != null) items += stack.getAmount();
                }
                getLogger().info("HOPPERBENCH_XR_COUNT label=" + label + " side=chest items=" + items);
            });
        }
    }

    /** Same-region control: full hopper facing east into a chest right next to the player. */
    private void xrControl(Player player) {
        Location at = player.getLocation().add(3, 4, 0).toBlockLocation();
        hopper(at, BlockFace.EAST, new ItemStack(Material.COBBLESTONE, 64));
        chest(at.clone().add(1, 0, 0), null, true);
        getLogger().info("HOPPERBENCH_XR control_built at=" + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ());
    }

    private void count(String label) {
        long total = 0;
        int inventories = 0;
        for (Location at : destinations) {
            if (at.getBlock().getState() instanceof Chest chest) {
                inventories++;
                for (ItemStack stack : chest.getInventory().getContents()) {
                    if (stack != null) total += stack.getAmount();
                }
            }
        }
        getLogger().info("HOPPERBENCH_COUNT label=" + label + " destinations=" + inventories + " items=" + total);
    }

    private void clear() {
        int blocks = 0;
        org.bukkit.World world = null;
        // Empty containers first: breaking a full hopper/chest spills its
        // inventory as item entities, which would tick through later scenarios.
        for (Location at : placed) {
            world = at.getWorld();
            if (at.getBlock().getState() instanceof org.bukkit.block.Container container) {
                container.getInventory().clear();
                container.update(true, false);
            }
        }
        for (Location at : placed) {
            at.getBlock().setType(Material.AIR, false);
            blocks++;
        }
        placed.clear();
        destinations.clear();
        int gone = 0;
        for (UUID id : spawned) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) {
                entity.remove();
                gone++;
            }
        }
        spawned.clear();
        int strayItems = 0;
        if (world != null) {
            for (Item item : world.getEntitiesByClass(Item.class)) {
                item.remove();
                strayItems++;
            }
        }
        getLogger().info("HOPPERBENCH cleared blocks=" + blocks + " entities=" + gone + " stray_items=" + strayItems);
    }
}
