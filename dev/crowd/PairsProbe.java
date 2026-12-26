package lab;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.Criterion;
import net.minecraft.advancements.triggers.InventoryChangeTrigger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.waypoints.WaypointTransmitter;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Checks the shortcuts for pairs of players. Every tick it asks for each entity and each player in the region whether the
 * player should have the entity and its dot in the locator bar, with nothing but the plain rules, and compares that with
 * what the server did. In the meantime it hides players, changes ranges, moves some to other regions and so on.
 */
public final class PairsProbe extends JavaPlugin {
    /**
     * Something may be late for so many ticks. The server looks at pairs once per tick. It looks at a dot when the player
     * gets to another block, ten ticks after the last one, and when the viewer moved, but then only every tenth tick.
     */
    private static final int PAIR_LATE = 3, PLACE_LATE = 3, REST = 14, DOT_LATE = 45;
    private static final boolean CHAOS = Boolean.parseBoolean(System.getProperty("pairs.chaos", "true"));
    private final Map<String, Integer> wrong = new HashMap<>();
    private final Map<Integer, BlockPos> lastPlace = new HashMap<>();
    private final Map<Integer, Integer> still = new HashMap<>(), stepped = new HashMap<>();
    private final Map<String, AtomicLong> counts = new ConcurrentHashMap<>();
    private Method range;
    private Field distant, slow;
    private final Map<Integer, String> lastChange = new HashMap<>();
    private int tick, errors;

    @Override
    public void onEnable() {
        try {
            this.range = ChunkMap.TrackedEntity.class.getDeclaredMethod("getEffectiveRange");
            this.range.setAccessible(true);
            Class<?> state = Class.forName("io.canvasmc.canvas.threadedregions.world.waypoints.RegionizedWaypointManager$PlayerState");
            this.slow = state.getDeclaredField("slow");
            this.slow.setAccessible(true);
            this.distant = state.getDeclaredField("distant");
            this.distant.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            System.out.println("PAIRS without some checks: " + e); // an older server
        }
        this.checkItems();
        World world = Bukkit.getWorlds().getFirst();
        Bukkit.getRegionScheduler().run(this, world, 0, 0, task -> {
            for (int i = 0; i < 30; i++) world.spawn(new Location(world, i * 2 - 30, -60, i % 7 * 4 - 12), Pig.class);
        });
        Bukkit.getRegionScheduler().runAtFixedRate(this, world, 0, 0, task -> this.tick(world), 40, 1);
    }

    // Advancements for items --------------------------------------------------------------------------------------------------

    /** Every item with every advancement for items: the server may only leave out advancements that the item cannot complete. */
    private void checkItems() {
        List<InventoryChangeTrigger.TriggerInstance> triggers = new ArrayList<>();
        for (AdvancementHolder advancement : MinecraftServer.getServer().getAdvancements().getAllAdvancements()) {
            for (Criterion<?> criterion : advancement.value().criteria().values()) {
                if (criterion.triggerInstance() instanceof InventoryChangeTrigger.TriggerInstance trigger) triggers.add(trigger);
            }
        }
        long left = 0, all = 0;
        List<ItemStack> stacks = new ArrayList<>(List.of(ItemStack.EMPTY));
        for (Item item : BuiltInRegistries.ITEM) stacks.addAll(List.of(new ItemStack(item), new ItemStack(item, 64)));
        for (ItemStack stack : stacks) {
            for (InventoryChangeTrigger.TriggerInstance trigger : triggers) {
                all++;
                if (trigger.sugarcane$caresAbout(stack)) continue;
                left++;
                if (trigger.items().size() != 1 || !stack.isEmpty() && trigger.items().getFirst().test(stack)) {
                    this.errors++;
                    System.out.println("PAIRS wrong, " + stack + " is left out for " + trigger);
                }
            }
        }
        this.count("items left out", left);
        this.count("items and advancements", all);
    }

    /** What the server remembers for a player has to be what it would find now. */
    @SuppressWarnings("unchecked")
    private void checkAdvancements(ServerPlayer player) {
        try {
            Field field = player.getAdvancements().getClass().getDeclaredField("inventoryTriggers");
            field.setAccessible(true);
            Map<?, InventoryChangeTrigger.TriggerInstance> now = (Map<?, InventoryChangeTrigger.TriggerInstance>) (Map<?, ?>) player.getAdvancements().getTriggerMapForType(CriteriaTriggers.INVENTORY_CHANGED);
            for (Map.Entry<Item, List<Map.Entry<?, ?>>> known : ((Map<Item, List<Map.Entry<?, ?>>>) field.get(player.getAdvancements())).entrySet()) {
                Set<Object> right = new HashSet<>();
                if (now != null) now.forEach((key, trigger) -> {
                    if (trigger.sugarcane$caresAbout(new ItemStack(known.getKey()))) right.add(key);
                });
                Set<Object> found = new HashSet<>();
                for (Map.Entry<?, ?> entry : known.getValue()) found.add(entry.getKey());
                this.count("items remembered", 1);
                if (!found.equals(right)) {
                    this.errors++;
                    System.out.println("PAIRS wrong, advancements of " + player.getScoreboardName() + " for " + known.getKey() + ": " + found.size() + " and not " + right.size());
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void count(String what, long by) {
        this.counts.computeIfAbsent(what, key -> new AtomicLong()).addAndGet(by);
    }

    private void tick(World world) {
        this.tick++;
        List<ServerPlayer> players = new ArrayList<>();
        for (Player player : world.getPlayers()) {
            if (Bukkit.isOwnedByCurrentRegion(player)) players.add(((CraftPlayer) player).getHandle());
        }
        List<net.minecraft.world.entity.Entity> entities = new ArrayList<>(players);
        for (Entity entity : world.getNearbyEntities(new Location(world, 0, -60, 0), 60, 30, 60, entity -> entity instanceof Pig)) entities.add(((CraftEntity) entity).getHandle());
        if (players.isEmpty()) return;
        for (ServerPlayer player : players) player.getBukkitEntity().setAllowFlight(true);

        Set<String> now = new HashSet<>();
        Set<WaypointTransmitter> transmitters = players.getFirst().level().getWaypointManager().transmitters();
        for (net.minecraft.world.entity.Entity entity : entities) {
            BlockPos place = entity.blockPosition();
            this.still.merge(entity.getId(), 1, Integer::sum);
            BlockPos before = this.lastPlace.put(entity.getId(), place);
            if (!place.equals(before)) this.still.put(entity.getId(), 0);
            this.stepped.put(entity.getId(), before == null ? 0 : place.distManhattan(before));
            for (ServerPlayer viewer : players) {
                if (viewer != entity) this.compare(entity, viewer, transmitters, now);
            }
        }
        this.count("pairs", (long) entities.size() * players.size() - players.size());
        this.wrong.keySet().retainAll(now);
        if (CHAOS) this.disturb(players);
        if (this.tick % 100 == 0) System.out.println("PAIRS " + this.errors + " errors, " + players.size() + " players here of " + Bukkit.getOnlinePlayers().size() + ", " + new java.util.TreeMap<>(this.counts));
    }

    private void report(String what, int late, net.minecraft.world.entity.Entity entity, ServerPlayer viewer, Set<String> now, String detail) {
        String key = what + ": " + entity.getScoreboardName() + " for " + viewer.getScoreboardName();
        now.add(key);
        if (this.wrong.merge(key, 1, Integer::sum) != late) return;
        this.errors++;
        if (this.errors < 60) System.out.println("PAIRS wrong in tick " + this.tick + ", " + key + ", " + detail + "; before that " + this.lastChange.get(entity.getId()) + " and " + this.lastChange.get(viewer.getId()));
    }

    /** The rules of ChunkMap.TrackedEntity.updatePlayer. */
    private boolean seesEntity(ChunkMap.TrackedEntity tracker, net.minecraft.world.entity.Entity entity, ServerPlayer viewer) {
        double blocks = 128;
        try {
            if (this.range != null) blocks = (int) this.range.invoke(tracker);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        blocks = Math.min(blocks, viewer.getBukkitEntity().getSendViewDistance() * 16);
        double dx = viewer.getX() - entity.getX(), dz = viewer.getZ() - entity.getZ();
        return dx * dx + dz * dz <= blocks * blocks && entity.broadcastToPlayer(viewer) && viewer.getBukkitEntity().canSee(entity.getBukkitEntity())
            && viewer.level().getChunkSource().chunkMap.isChunkTracked(viewer, entity.chunkPosition().x(), entity.chunkPosition().z())
            && !(entity instanceof ServerPlayer player && player.broadcastedDeath);
    }

    private void compare(net.minecraft.world.entity.Entity entity, ServerPlayer viewer, Set<WaypointTransmitter> transmitters, Set<String> now) {
        ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
        if (tracker == null) return;
        boolean sees = tracker.seenBy.contains(viewer.connection), should = this.seesEntity(tracker, entity, viewer);
        this.count(sees ? "seen" : "not seen", 1);
        if (sees != should) this.report(sees ? "has the entity" : "lacks the entity", PAIR_LATE, entity, viewer, now, "");
        if (!(entity instanceof ServerPlayer source)) return;

        WaypointTransmitter.Connection dot = viewer.canvas$activeWaypoints.get(source);
        boolean wanted = transmitters.contains(source) && viewer.waypointReceiveRangeCached > 0 && !WaypointTransmitter.doesSourceIgnoreReceiver(source, viewer);
        boolean moving = this.still.get(entity.getId()) < DOT_LATE && this.still.getOrDefault(viewer.getId(), 0) < DOT_LATE;
        if (wanted != (dot != null)) {
            // Nobody looks at two players who both stand still, as in the original game
            if (moving) this.report(dot == null ? "lacks the dot" : "has the dot", DOT_LATE, entity, viewer, now, "");
            return;
        }
        if (dot == null) return;
        boolean slow;
        try {
            slow = this.slow.getBoolean(viewer.sugarcane$locatorBar);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (dot instanceof WaypointTransmitter.EntityBlockConnection block && !slow) {
            int off = block.distanceManhattan();
            // The client has the entity and draws the dot there as long as it is close to the last position. Without the entity,
            // it only lacks the last step, because the dots are updated later in the tick than this
            int most = sees ? 2 : this.stepped.get(entity.getId());
            this.count(sees ? "dots at the entity" : "dots at a block", 1);
            if (off > most) this.report("dot is " + (sees ? "far from the entity" : "at the wrong block"), sees ? PLACE_LATE : REST, entity, viewer, now,
                off + " blocks, still for " + this.still.get(entity.getId()) + ", " + this.describe(source));
        } else {
            this.count("other dots", 1);
        }
        try {
            if (this.distant != null) {
                boolean kept = ((Map<?, ?>) this.distant.get(viewer.sugarcane$locatorBar)).get(source) == dot;
                if (kept == dot instanceof WaypointTransmitter.EntityBlockConnection) this.report("list of distant dots", 1, entity, viewer, now, "" + dot);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private String describe(ServerPlayer player) {
        StringBuilder text = new StringBuilder("at " + player.position() + (player.isPassenger() ? " riding" : "") + (player.isSpectator() ? " spectator" : ""));
        for (Field field : player.sugarcane$locatorBar.getClass().getDeclaredFields()) {
            try {
                field.setAccessible(true);
                if (field.getType() == int.class || field.getType() == boolean.class) text.append(' ').append(field.getName()).append('=').append(field.get(player.sugarcane$locatorBar));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return text.toString();
    }

    // What plugins and players do to each other ---------------------------------------------------------------------------

    private void disturb(List<ServerPlayer> players) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < 2; i++) {
            Player one = players.get(random.nextInt(players.size())).getBukkitEntity(), other = players.get(random.nextInt(players.size())).getBukkitEntity();
            if (one == other) continue;
            int what = random.nextInt(13);
            switch (what) {
                case 0, 1 -> one.hidePlayer(this, other);
                case 2, 3 -> one.showPlayer(this, other);
                case 4 -> one.setGameMode(one.getGameMode() == GameMode.SPECTATOR ? GameMode.SURVIVAL : GameMode.SPECTATOR);
                case 5 -> one.setVisibleByDefault(!one.isVisibleByDefault() || random.nextInt(4) > 0);
                case 6 -> one.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE).setBaseValue(new double[] {0, 25, 6e7, 6e7}[random.nextInt(4)]);
                case 7 -> one.getAttribute(Attribute.WAYPOINT_RECEIVE_RANGE).setBaseValue(new double[] {0, 25, 6e7, 6e7}[random.nextInt(4)]);
                case 8 -> {
                    if (one.getVehicle() != null || other.getVehicle() != null || !one.isEmpty() || !other.isEmpty()) continue;
                    one.addPassenger(other);
                    one.getScheduler().runDelayed(this, task -> one.eject(), null, 30);
                }
                case 9 -> this.away(one, random.nextInt(4) == 0 ? 20_000 : random.nextInt(60, 200));
                case 10 -> one.setWaypointColor(random.nextBoolean() ? null : Color.fromRGB(random.nextInt(1 << 24)));
                case 12 -> {
                    Material[] all = Material.values();
                    Material material = all[random.nextInt(all.length)];
                    if (!material.isLegacy() && material.isItem() && !material.isAir()) one.getInventory().setItem(random.nextInt(9, 30), new org.bukkit.inventory.ItemStack(material));
                    this.checkAdvancements(((CraftPlayer) one).getHandle());
                }
                case 11 -> one.teleportAsync(one.getLocation().add(random.nextInt(-9, 9), random.nextInt(0, 4), random.nextInt(-9, 9)));
            }
            this.count("change " + what, 1);
            for (Player player : List.of(one, other)) this.lastChange.put(player.getEntityId(), what + (player == one ? "" : " by another") + " in " + this.tick);
        }
    }

    /** Out of sight, or into another region. */
    private void away(Player player, int blocks) {
        Location back = player.getLocation(), there = back.clone().add(blocks, 0, 0);
        player.teleportAsync(there).thenAccept(done -> player.getScheduler().runDelayed(this, task -> player.teleportAsync(back), null, 40));
    }
}
