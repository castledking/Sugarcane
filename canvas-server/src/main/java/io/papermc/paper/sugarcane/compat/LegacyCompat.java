package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.sugarcane.compat.LegacyProfiles.Profile;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.craftbukkit.CraftWorld;
import org.jspecify.annotations.Nullable;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

/** Bridges audited Bukkit entry points without changing any Folia thread checks. */
public final class LegacyCompat {
    // PluginBase.equals compares names, including across a reload. A Session is one enable only.
    private static final ConcurrentMap<String, Session> ACTIVE = new ConcurrentHashMap<>();
    private static final ConcurrentMap<Integer, LegacyTask> TASKS = new ConcurrentHashMap<>();
    private static final int ID_BASE = 1_000_000_000;
    private static final AtomicInteger IDS = new AtomicInteger(ID_BASE);
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final ScopedValue<Frame> CURRENT = ScopedValue.newInstance();

    private LegacyCompat() {}

    /** An owner is held right now. An origin only remembers who started work that has since left the tick threads. */
    record Frame(Session session, Owner owner, LegacyTask task, Player chatSender, boolean startupWorker, Owner origin) {
        Frame(Session session, Owner owner, LegacyTask task) {
            this(session, owner, task, null, false, null);
        }

        Owner place() {
            return this.owner != null ? this.owner : this.origin;
        }
    }

    static final class Session {
        final JavaPlugin plugin;
        final Profile profile;
        final PetRecall pets;

        Session(JavaPlugin plugin, Profile profile) {
            this.plugin = plugin;
            this.profile = profile;
            this.pets = PetRecall.create(this);
        }

        boolean live() {
            return ACTIVE.get(this.plugin.getName()) == this && this.plugin.isEnabled();
        }
    }

    private static Session session(Plugin plugin) {
        if (ACTIVE.isEmpty()) return null;
        Session session = ACTIVE.get(plugin.getName());
        return session != null && session.plugin == plugin ? session : null;
    }

    /** Paper runs command registration after onEnable, outside its scoped scheduler context. */
    public static void registerCommands(Plugin plugin, Runnable action) {
        Session session = session(plugin);
        if (session != null && session.live() && session.profile.ownerAndAsync()
                && (!TickRegions.hasStarted() || Bukkit.isGlobalTickThread())) {
            ScopedValue.where(CURRENT, new Frame(session, Owner.Global.INSTANCE, null)).run(action);
        } else {
            action.run();
        }
    }

    public static void enable(JavaPlugin plugin) {
        Profile profile = LegacyProfiles.profile(plugin.getPluginMeta());
        if (profile == null) {
            if (LegacyProfiles.worldRouter(plugin.getPluginMeta())) {
                WorldRouting.open(plugin);
                try {
                    plugin.setEnabled(true);
                } finally {
                    if (!plugin.isEnabled()) WorldRouting.close(plugin);
                }
                return;
            }
            plugin.setEnabled(true);
            return;
        }
        if (profile == Profile.ASYNC_ONLY) TeamsAdapter.checkScoreboard(plugin);
        PrimeSellerAdapter.checkSettings(plugin);
        Session session = new Session(plugin, profile);
        if (ACTIVE.putIfAbsent(plugin.getName(), session) != null) {
            throw new IllegalStateException("Duplicate compatibility session for " + plugin.getName());
        }
        try {
            ScopedValue.where(CURRENT, new Frame(session, Owner.Global.INSTANCE, null)).run(() -> TradeProAdapter.enable(session));
            if (session.live()) ChatColorAdapter.prepareData(plugin);
            if (session.live() && session.pets != null) Bukkit.getPluginManager().registerEvents(session.pets, plugin);
            if (session.live() && profile == Profile.TPS_HUD) {
                // This exact build uses these two outgoing channels without registering them.
                Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, "tpshud:handshake");
                Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, "tpshud:tps");
            }
        } finally {
            if (!plugin.isEnabled()) close(plugin);
        }
    }

    public static void close(Plugin plugin) {
        WorldRouting.close(plugin);
        Session session = session(plugin);
        if (session != null) cancelAll(session, true);
    }

    static @Nullable Session callerSession() {
        ClassLoader serverLoader = LegacyCompat.class.getClassLoader();
        return CALLERS.walk(frames -> {
            var iterator = frames.iterator();
            while (iterator.hasNext()) {
                Class<?> caller = iterator.next().getDeclaringClass();
                ClassLoader loader = caller.getClassLoader();
                // Skip this class and Craft delegation between the API entry point and the plugin caller.
                if (caller == LegacyCompat.class || loader == serverLoader) continue;
                for (Session candidate : ACTIVE.values()) {
                    if (candidate.plugin.getClass().getClassLoader() == loader) return candidate;
                }
                return null;
            }
            return null;
        });
    }

    private static boolean bridgeable(@Nullable Session session) {
        return session != null && session.live() && session.profile.ownerAndAsync();
    }

    private static void checkRegionDispatch(ServerLevel level, int x, int z) {
        // No region (or global tick) may park waiting for another owner, including
        // during startup or shutdown when no region is available to drain the queue.
        if (TickRegions.hasStarted() && (TickThread.isTickThread() || Bukkit.isGlobalTickThread() || Bukkit.isStopping())) {
            Session caller = callerSession();
            if (caller != null) CompatReport.refused(caller.plugin.getName(), "read another region's chunk", "it would make this region wait for another one");
            throw new UnsupportedOperationException("[SugarcaneLegacy] Cannot wait for chunk " + x + "," + z
                + " in " + level.getWorld().getName() + " from a tick thread or during shutdown. Use the region scheduler.");
        }
        if (!TickRegions.hasStarted() || MultiverseSpawn.checking() || LegacyTravel.checkingTerrain()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Cannot wait for chunk " + x + "," + z
                + " in " + level.getWorld().getName() + (!TickRegions.hasStarted()
                ? " before region ticking starts. Defer this read to the region scheduler."
                : " outside the terrain check's region."));
        }
    }

    private static <T> T onChunkOwner(ServerLevel level, int chunkX, int chunkZ, java.util.function.Supplier<T> work) {
        checkRegionDispatch(level, chunkX, chunkZ);
        try {
            return CompletableFuture.supplyAsync(work,
                run -> RegionizedServer.getInstance().taskQueue.queueChunkTask(level, chunkX, chunkZ, run)).join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw ex;
        }
    }

    /** A null miss always takes CraftWorld's original checked path. */
    public static @Nullable Chunk chunkAt(CraftWorld world, int x, int z) {
        if (ACTIVE.isEmpty()) return null;
        ServerLevel level = world.getHandle();
        if (TickThread.isTickThreadFor(level, x, z)) return null;
        if (!bridgeable(callerSession())) return null;
        checkRegionDispatch(level, x, z);
        // Load through the chunk system instead of parking this region on another region's task queue.
        CompletableFuture<Chunk> future = new CompletableFuture<>();
        world.getChunkAtAsync(x, z, true, false, chunk -> {
            if (chunk == null) {
                future.completeExceptionally(new IllegalStateException("Chunk load failed at " + x + ", " + z));
            } else {
                future.complete(chunk);
            }
        });
        try {
            return future.join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw ex;
        }
    }

    /** A null miss always takes CraftBlock's original checked path. */
    public static @Nullable Biome blockBiome(LevelAccessor level, BlockPos position, boolean computed) {
        if (ACTIVE.isEmpty() || !(level instanceof ServerLevel serverLevel)) return null;
        if (TickThread.isTickThreadFor(serverLevel, position)) return null;
        if (!bridgeable(callerSession())) return null;
        return onChunkOwner(serverLevel, position.getX() >> 4, position.getZ() >> 4, () -> {
            var block = org.bukkit.craftbukkit.block.CraftBlock.at(serverLevel, position);
            return computed ? block.getComputedBiome() : block.getBiome();
        });
    }

    /** True when the work was accepted onto the global tick. The caller keeps its original checked path otherwise. */
    public static boolean toGlobal(Runnable work) {
        if (ACTIVE.isEmpty() || Bukkit.isGlobalTickThread()) return false;
        Session session = callerSession();
        if (!bridgeable(session)) return false;
        Bukkit.getGlobalRegionScheduler().execute(session.plugin, work);
        return true;
    }

    /** A null miss always takes CraftWorld's original checked path. */
    public static @Nullable Integer highestBlockY(CraftWorld world, int x, int z, org.bukkit.HeightMap heightMap) {
        if (ACTIVE.isEmpty()) return null;
        ServerLevel level = world.getHandle();
        if (TickThread.isTickThreadFor(level, x >> 4, z >> 4)) return null;
        if (!bridgeable(callerSession())) return null;
        return onChunkOwner(level, x >> 4, z >> 4, () -> world.getHighestBlockYAt(x, z, heightMap));
    }

    /** A null miss always takes CraftEntity's original checked path. True means the async teleport was accepted. */
    public static @Nullable Boolean teleportSync(org.bukkit.craftbukkit.entity.CraftEntity entity,
                                                 org.bukkit.Location location,
                                                 org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause,
                                                 io.papermc.paper.entity.TeleportFlag... flags) {
        if (ACTIVE.isEmpty() || !Bukkit.isOwnedByCurrentRegion(entity)) return null;
        if (!bridgeable(callerSession())) return null;
        entity.teleportAsync(location, cause, flags);
        return Boolean.TRUE;
    }

    /** A null miss always takes CraftBlock's original checked path. */
    public static @Nullable Material blockMaterial(LevelAccessor level, BlockPos position) {
        if (ACTIVE.isEmpty() || !(level instanceof ServerLevel serverLevel)) return null;
        if (TickThread.isTickThreadFor(serverLevel, position)) return null;
        if (!bridgeable(callerSession())) return null;
        return onChunkOwner(serverLevel, position.getX() >> 4, position.getZ() >> 4,
            () -> serverLevel.getBlockState(position).getBukkitMaterial());
    }

    public static void event(RegisteredListener listener, Event event) throws EventException {
        if (!TeleportMaterials.dispatch(listener, event)) deliver(listener, event);
    }

    static void deliver(RegisteredListener listener, Event event) throws EventException {
        Session session = session(listener.getPlugin());
        if (session == null) {
            listener.callEvent(event);
            return;
        }
        // Preserve native listener dispatch. An async-only session never infers a synchronous owner.
        Owner owner = session.profile == Profile.ASYNC_ONLY ? null : Owner.from(event);
        checkOwner(session, event.getEventName(), owner);
        Owner target = owner;
        if (session.profile == Profile.MACE) {
            // The synchronous melee handler reads the attacker and may attack the victim again.
            if (event instanceof EntityDamageByEntityEvent hit && hit.getDamager() instanceof Player attacker) {
                checkOwner(session, "mace attacker", new Owner.Following(attacker));
            } else if (event instanceof BlockPlaceEvent placed) {
                // Developer mode sends a delayed, player-only block correction at a fixed address.
                target = new Owner.Following(placed.getPlayer());
                checkOwner(session, "placement sender", target);
            }
        }
        // Legacy conversations forward a chat reply with runTask. The chat
        // thread owns no entity. Retain only the scheduler target for this
        // listener call, never for a subsequent background job.
        Player chatSender = session.profile.ownerAndAsync()
            && event instanceof AsyncPlayerChatEvent chat && chat.isAsynchronous() ? chat.getPlayer() : null;
        ScopedValue.where(CURRENT, new Frame(session, target, null, chatSender, false, null)).call(() -> {
            listener.callEvent(event);
            return null;
        });
    }

    private static Session commandSession(Command command) {
        if (command instanceof PluginCommand bukkit) return session(bukkit.getPlugin());
        // BooksawCommand is registered directly on CommandMap, with no PluginCommand wrapper.
        if (command.getClass().getName().equals("com.booksaw.betterTeams.BooksawCommand")) {
            Session teams = ACTIVE.get("BetterTeams");
            if (teams != null && teams.live() && TeamsAdapter.reviewed(teams.plugin)
                    && command.getClass().getClassLoader() == teams.plugin.getClass().getClassLoader()) return teams;
        }
        // Command frameworks add their own Command subclass straight to the command map. Its loader names the
        // plugin whose code runs. PluginIdentifiableCommand is only a claim, so never use it to pick a session.
        if (command.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader loader && loader.getPlugin() != null) {
            Session owner = session(loader.getPlugin());
            if (bridgeable(owner)) return owner;
        }
        return null;
    }

    static @Nullable Session sellerTimer() {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        return frame != null && frame.task != null && frame.owner == Owner.Global.INSTANCE
            && frame.task.running() && frame.session.live() && Bukkit.isGlobalTickThread() ? frame.session : null;
    }

    static Session teamTimer(Plugin plugin, Object callback) {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.session.plugin != plugin || !TeamsAdapter.reviewed(plugin)
                || callback.getClass().getClassLoader() != plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("BetterTeams timer outside its reviewed callback");
        }
        return frame.session;
    }

    public static void command(Command command, CommandSender sender, String label, String[] args) {
        WorldRouting routing = WorldRouting.current();
        if (routing != null && routing.blocks(command, sender)) return;
        Session session = commandSession(command);
        if (session == null) {
            command.execute(sender, label, args);
            return;
        }
        Owner owner = session.profile == Profile.ASYNC_ONLY ? null : Owner.from(sender);
        checkOwner(session, "/" + label, owner);
        Runnable dispatch = () -> ScopedValue.where(CURRENT, new Frame(session, owner, null))
            .run(() -> command.execute(sender, label, args));
        if (command.getName().equalsIgnoreCase("tpr") && LegacyTravel.prepareRandom(session.plugin, sender, dispatch)) return;
        dispatch.run();
    }

    private static void checkOwner(Session session, String operation, Owner owner) {
        if (owner != null && !owner.current()) {
            throw denied(session, operation, owner, "synchronous callback is off its owner");
        }
    }

    static UnsupportedOperationException denied(Session session, String operation, Owner owner, String reason) {
        CompatReport.refused(session.plugin.getName(), operation, reason);
        return new UnsupportedOperationException("[SugarcaneLegacy] " + session.plugin.getName() + " " + operation
            + " owner=" + (owner == null ? "unknown" : owner) + " thread=" + Thread.currentThread().getName()
            + " denied (" + reason + "). Use an explicit Folia scheduler for the target.");
    }

    /** A synchronous spawn needs live tick data for the target world, even when a tick check alone passes. */
    public static void checkSpawn(CraftWorld world, int chunkX, int chunkZ) {
        if (!CURRENT.isBound()) return;
        var data = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (data == null || data.world != world.getHandle() || !TickThread.isTickThreadFor(data.world, chunkX, chunkZ)) {
            Frame frame = CURRENT.get();
            throw denied(frame.session, "spawn target=" + new Owner.At(world, chunkX, chunkZ), frame.owner,
                "synchronous entity spawn requires the target region's live tick data");
        }
    }

    /** Check the whole tree before adding any member. A pre-spawn consumer can move the root or add passengers. */
    public static void checkSpawnTree(CraftWorld world, net.minecraft.world.entity.Entity root) {
        if (!CURRENT.isBound()) return;
        root.getSelfAndPassengers().filter(entity -> !entity.valid).forEach(entity -> {
            if (entity.level() != world.getHandle()) {
                Frame frame = CURRENT.get();
                throw denied(frame.session, "spawn", frame.owner, "passenger or entity belongs to a different world");
            }
            var chunk = entity.chunkPosition();
            checkSpawn(world, chunk.x(), chunk.z());
        });
    }

    public static void unsupported(Plugin plugin, String operation) {
        Session session = session(plugin);
        if (session != null) throw denied(session, operation, null, "outside the supported timer API");
    }

    public static BukkitTask schedule(Plugin plugin, Object callback, long delay, long period) {
        Session session = session(plugin);
        if (session == null) return null;
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (!ownCallback(session, callback)) throw denied(session, "schedule", null, foreign(callback));
        if (frame == null) {
            throw denied(session, "schedule", null, "missing owner: this thread or callback was not started by one of the "
                + "plugin's own events, commands or tasks");
        }
        if (frame.session != session) {
            throw denied(session, "schedule", null, "foreign callback: called while " + frame.session.plugin.getName() + " was running");
        }
        if (frame.owner == null) {
            if (frame.chatSender != null && delay == 0 && period < 0) {
                return submit(session, new Owner.Following(frame.chatSender), callback, 1, period);
            }
            // Only reviewed global work may cross from an ownerless callback.
            // The session and callback loader were checked above.
            if (session.profile.ownerAndAsync() && Owner.Async.INSTANCE.current()
                    && (frame.startupWorker || LegacyTravel.backupTimer(plugin.getPluginMeta(), callback, delay, period)
                        || frame.task != null && (PackManagerHandoffs.permits(plugin.getPluginMeta(), callback, delay, period)
                            || BanHandoffs.permits(plugin.getPluginMeta(), callback, delay, period)))) {
                return submit(session, Owner.Global.INSTANCE, callback, Math.max(1, delay), period);
            }
            String known = PackManagerHandoffs.explain(plugin.getPluginMeta(), callback, delay, period);
            if (known != null) {
                CompatReport.refused(plugin.getName(), "schedule", known);
                throw new UnsupportedOperationException(known);
            }
            // Background work that a player, entity or block started goes back to that owner. Its result can only
            // reach state there, and the server still checks every access. The global tick owns none of that state.
            if (session.profile.ownerAndAsync() && frame.origin != null && frame.origin != Owner.Global.INSTANCE) {
                return submit(session, frame.origin, callback, Math.max(1, delay), period);
            }
            throw denied(session, "schedule", null, "missing owner: " + (frame.origin == Owner.Global.INSTANCE
                ? "background work started from the global tick (startup, the console or a global timer), "
                    + "so nothing says which player or block " + callback.getClass().getName() + " will use"
                : "an asynchronous event or repeating async timer belongs to no player or block, so nothing says where "
                    + callback.getClass().getName() + " may run"));
        }
        boolean correction = session.profile == Profile.MACE && frame.owner instanceof Owner.Following
            && frame.task == null && delay == 1 && period < 0;
        if (session.profile != Profile.OWNER_TIMERS && !session.profile.ownerAndAsync()
            && session.profile != Profile.TPS_HUD && !correction) {
            throw denied(session, "schedule", frame.owner, "profile does not permit timers");
        }
        Owner target = ClaimAccrual.route(plugin, callback, frame.task, frame.owner, period);
        return submit(session, target, callback, Math.max(1, delay), period);
    }

    public static BukkitTask scheduleAsync(Plugin plugin, Object callback, long delay, long period) {
        Session session = session(plugin);
        if (session == null) return null;
        if (!session.profile.ownerAndAsync() && session.profile != Profile.ASYNC_ONLY) {
            throw denied(session, "async task", null, "outside the supported timer API");
        }
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        ClassLoader loader = plugin.getClass().getClassLoader();
        if (!ownCallback(session, callback) || (frame != null && frame.session != session)) {
            throw denied(session, "async task", null, "foreign callback or plugin context");
        }
        if (frame == null && (session.profile != Profile.OWNER_AND_ASYNC_WORKER || delay != 0 || period != -1
            || Bukkit.isPrimaryThread() || !directWorkerCaller(loader))) {
            throw denied(session, "async task", null, "missing plugin context or foreign callback");
        }
        // A repeating timer outlives whoever started it and usually serves everyone. Never give it an origin.
        Owner origin = frame != null && period < 0 ? frame.place() : null;
        return submit(session, Owner.Async.INSTANCE, origin, callback, delay, period);
    }

    /** The plugin's own class, or its own future step handed to its own executor. */
    private static boolean ownCallback(Session session, Object callback) {
        return callback.getClass().getClassLoader() == session.plugin.getClass().getClassLoader()
            || callback instanceof LegacyFutures.Step step && step.session() == session;
    }

    private static String foreign(Object callback) {
        return "foreign callback: " + callback.getClass().getName() + " belongs to another plugin or library";
    }

    // A detached worker may enqueue only its own immediate async callback. Never infer a tick owner.
    // Look at the direct scheduler caller, not an arbitrary plugin lower down the stack.
    private static boolean directWorkerCaller(ClassLoader loader) {
        return CALLERS.walk(frames -> {
            var callers = frames.dropWhile(frame -> frame.getDeclaringClass() == LegacyCompat.class).iterator();
            if (!callers.hasNext() || callers.next().getDeclaringClass() != CraftScheduler.class) return false;
            while (callers.hasNext()) {
                var frame = callers.next();
                Class<?> type = frame.getDeclaringClass();
                if (type == CraftScheduler.class) continue;
                // BukkitRunnable passes itself to the scheduler. Its caller must still own the plugin.
                if (type == BukkitRunnable.class && frame.getMethodName().equals("runTaskAsynchronously")) {
                    return callers.hasNext() && callers.next().getDeclaringClass().getClassLoader() == loader;
                }
                return type.getClassLoader() == loader;
            }
            return false;
        });
    }

    static BukkitTask submit(Session session, Owner owner, Object callback, long delay, long period) {
        return submit(session, owner, null, callback, delay, period);
    }

    private static BukkitTask submit(Session session, Owner owner, Owner origin, Object callback, long delay, long period) {
        LegacyTask task;
        synchronized (session) {
            if (!session.live()) throw denied(session, "schedule", owner, "plugin disabled");
            do {
                int id = IDS.updateAndGet(old -> old == Integer.MAX_VALUE ? ID_BASE + 1 : old + 1);
                task = new LegacyTask(id, session, owner, origin, callback, period);
            } while (TASKS.putIfAbsent(task.getTaskId(), task) != null);
        }
        task.submit(delay);
        return task;
    }

    public static BukkitTask spawnJoin(Object core, Runnable action, long delay) {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        Session essentials = core instanceof JavaPlugin plugin ? session(plugin) : null;
        if (frame == null || !bridgeable(frame.session) || !bridgeable(essentials)
                || !(frame.owner instanceof Owner.Following following) || !(following.entity() instanceof Player player)
                || !following.current() || !LegacyTravel.spawnPair(frame.session.plugin.getPluginMeta(), essentials.plugin.getPluginMeta())
                || action.getClass().getClassLoader() != frame.session.plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] EssentialsSpawn join requires the reviewed core and add-on on the player's region");
        }
        Runnable live = () -> {
            if (essentials.live() && player.isOnline()) action.run();
        };
        return submit(frame.session, following, live, Math.max(1, delay), -1);
    }

    static void runStartupWorker(Session session, Runnable action) {
        if (!session.live()) return;
        if (!Owner.Async.INSTANCE.current() || CURRENT.isBound()) {
            throw denied(session, "startup worker", null, "expected detached configuration thread");
        }
        // The worker owns no world data. A same-loader sync continuation uses the
        // existing session-checked global timer path, including disable cancellation.
        ScopedValue.where(CURRENT, new Frame(session, null, null, null, true, null)).run(action);
    }

    static void invoke(LegacyTask task, Owner owner, Runnable action) {
        ScopedValue.where(CURRENT, new Frame(task.session, owner, task, null, false, task.origin)).run(action);
    }

    /** The context a plugin's own callback is registered from. Another loader's callback never borrows it. */
    static @Nullable Frame context(Object callback) {
        Frame frame = context();
        return frame != null && callback.getClass().getClassLoader() == frame.session.plugin.getClass().getClassLoader() ? frame : null;
    }

    static @Nullable Frame context() {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        return frame != null && bridgeable(frame.session) ? frame : null;
    }

    /** Run a future's callback with the origin it was registered from. It only owns that place if this thread does. */
    static <T> T resume(Frame from, ScopedValue.CallableOp<T, RuntimeException> action) {
        if (CURRENT.isBound() && CURRENT.get() == from) return action.call();
        Owner place = from.place();
        Owner held = place != null && place.current() ? place : null;
        return ScopedValue.where(CURRENT, new Frame(from.session, held, null, null, false, place)).call(action);
    }

    /**
     * A null miss always takes CraftServer's original checked path. A command line captures no state, so its sender
     * alone decides where it may run: the global tick for the console and the owning region for an entity.
     */
    public static @Nullable Boolean dispatchCommand(CommandSender sender, String line) {
        if (ACTIVE.isEmpty() || Bukkit.isStopping() || !TickRegions.hasStarted() || line.isBlank()) return null;
        Owner target = sender instanceof ConsoleCommandSender ? Owner.Global.INSTANCE
            : sender instanceof Entity entity ? new Owner.Following(entity) : null;
        if (target == null || target.current()) return null;
        Session session = callerSession();
        if (!bridgeable(session)) return null;
        boolean known = Bukkit.getCommandMap().getCommand(line.strip().split("\\s", 2)[0].toLowerCase(java.util.Locale.ENGLISH)) != null;
        submit(session, target, (Runnable) () -> Bukkit.dispatchCommand(sender, line), 1, -1);
        return known;
    }

    static void remove(LegacyTask task) {
        TASKS.remove(task.getTaskId(), task);
    }

    public static boolean cancelTasks(Plugin plugin) {
        Session session = session(plugin);
        if (session == null) return false;
        cancelAll(session, false);
        return true;
    }

    private static void cancelAll(Session session, boolean close) {
        List<LegacyTask> pending = new ArrayList<>();
        synchronized (session) {
            if (close) ACTIVE.remove(session.plugin.getName(), session);
            for (LegacyTask task : TASKS.values()) {
                if (task.session == session) pending.add(task);
            }
        }
        pending.forEach(LegacyTask::cancel);
    }

    public static boolean cancelTask(int id) {
        if (id <= ID_BASE || id > IDS.get()) return false;
        LegacyTask task = TASKS.get(id);
        if (task != null) task.cancel();
        return true;
    }

    public static boolean running(int id) {
        LegacyTask task = TASKS.get(id);
        return task != null && task.running();
    }

    public static boolean queued(int id) {
        LegacyTask task = TASKS.get(id);
        return task != null && task.queued();
    }

    public static void pending(List<BukkitTask> pending) {
        for (LegacyTask task : TASKS.values()) {
            if (task.queued()) pending.add(task);
        }
    }

    /** Only this HUD assumes a populated non-regionized tick history. Sample completed global ticks. */
    public static long[] hudSamples() {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.task == null || frame.owner != Owner.Global.INSTANCE
            || frame.session.profile != Profile.TPS_HUD) return null;
        var handle = io.papermc.paper.threadedregions.RegionizedServer.getGlobalTickData();
        synchronized (handle) {
            var samples = handle.tickTimes5s.getMSPTData(null,
                io.papermc.paper.threadedregions.TickRegionScheduler.getTimeBetweenTicks());
            return samples == null ? new long[0] : samples.rawData().clone();
        }
    }

    /** A single reviewed, void packet send. Never read the receiver's connection on the global thread. */
    public static boolean routeMessage(Player player, Plugin source, String channel, byte[] message) {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.task == null || frame.owner != Owner.Global.INSTANCE
            || frame.session.profile != Profile.TPS_HUD || frame.session.plugin != source
            || !channel.equals("tpshud:tps")) return false;
        byte[] copy = message.clone();
        player.getScheduler().execute(source, () -> {
            if (frame.session.live() && !frame.task.isCancelled()
                && Bukkit.isOwnedByCurrentRegion(player) && player.isOnline()) {
                player.sendPluginMessage(source, channel, copy);
            }
        }, null, 1L);
        return true;
    }
}
