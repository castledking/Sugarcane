package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.sugarcane.compat.LegacyProfiles.Profile;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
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

    private record Frame(Session session, Owner owner, LegacyTask task, Player chatSender) {
        Frame(Session session, Owner owner, LegacyTask task) {
            this(session, owner, task, null);
        }
    }

    static final class Session {
        final JavaPlugin plugin;
        final Profile profile;

        Session(JavaPlugin plugin, Profile profile) {
            this.plugin = plugin;
            this.profile = profile;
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

    public static void enable(JavaPlugin plugin) {
        Profile profile = LegacyProfiles.profile(plugin.getPluginMeta());
        if (profile == null) {
            plugin.setEnabled(true);
            return;
        }
        Session session = new Session(plugin, profile);
        if (ACTIVE.putIfAbsent(plugin.getName(), session) != null) {
            throw new IllegalStateException("Duplicate compatibility session for " + plugin.getName());
        }
        try {
            ScopedValue.where(CURRENT, new Frame(session, Owner.Global.INSTANCE, null)).run(() -> plugin.setEnabled(true));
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
        Session session = session(plugin);
        if (session != null) cancelAll(session, true);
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
        ScopedValue.where(CURRENT, new Frame(session, target, null, chatSender)).call(() -> {
            listener.callEvent(event);
            return null;
        });
    }

    public static void command(Command command, CommandSender sender, String label, String[] args) {
        Session session = command instanceof PluginCommand bukkit ? session(bukkit.getPlugin()) : null;
        if (session == null) {
            command.execute(sender, label, args);
            return;
        }
        Owner owner = session.profile == Profile.ASYNC_ONLY ? null
            : sender instanceof Entity entity ? new Owner.Following(entity)
            : sender instanceof ConsoleCommandSender && Bukkit.isGlobalTickThread() ? Owner.Global.INSTANCE : null;
        checkOwner(session, "/" + label, owner);
        ScopedValue.where(CURRENT, new Frame(session, owner, null)).run(() -> command.execute(sender, label, args));
    }

    private static void checkOwner(Session session, String operation, Owner owner) {
        if (owner != null && !owner.current()) {
            throw denied(session, operation, owner, "synchronous callback is off its owner");
        }
    }

    static UnsupportedOperationException denied(Session session, String operation, Owner owner, String reason) {
        return new UnsupportedOperationException("[SugarcaneLegacy] " + session.plugin.getName() + " " + operation
            + " owner=" + (owner == null ? "unknown" : owner) + " thread=" + Thread.currentThread().getName()
            + " denied (" + reason + "). Use an explicit Folia scheduler for the target.");
    }

    public static void unsupported(Plugin plugin, String operation) {
        Session session = session(plugin);
        if (session != null) throw denied(session, operation, null, "outside the supported timer API");
    }

    public static BukkitTask schedule(Plugin plugin, Object callback, long delay, long period) {
        Session session = session(plugin);
        if (session == null) return null;
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.session != session
            || plugin.getClass().getClassLoader() != callback.getClass().getClassLoader()) {
            throw denied(session, "schedule", null, "missing owner or foreign callback");
        }
        if (frame.owner == null) {
            if (frame.chatSender != null && delay == 0 && period < 0) {
                return submit(session, new Owner.Following(frame.chatSender), callback, 1, period);
            }
            throw denied(session, "schedule", null, "missing owner or foreign callback");
        }
        boolean correction = session.profile == Profile.MACE && frame.owner instanceof Owner.Following
            && frame.task == null && delay == 1 && period < 0;
        if (session.profile != Profile.OWNER_TIMERS && !session.profile.ownerAndAsync()
            && session.profile != Profile.TPS_HUD && !correction) {
            throw denied(session, "schedule", frame.owner, "profile does not permit timers");
        }
        return submit(session, frame.owner, callback, Math.max(1, delay), period);
    }

    public static BukkitTask scheduleAsync(Plugin plugin, Object callback, long delay, long period) {
        Session session = session(plugin);
        if (session == null) return null;
        if (!session.profile.ownerAndAsync() && session.profile != Profile.ASYNC_ONLY) {
            throw denied(session, "async task", null, "outside the supported timer API");
        }
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        ClassLoader loader = plugin.getClass().getClassLoader();
        if (callback.getClass().getClassLoader() != loader || (frame != null && frame.session != session)) {
            throw denied(session, "async task", null, "foreign callback or plugin context");
        }
        if (frame == null && (session.profile != Profile.OWNER_AND_ASYNC_WORKER || delay != 0 || period != -1
            || Bukkit.isPrimaryThread() || !directWorkerCaller(loader))) {
            throw denied(session, "async task", null, "missing plugin context or foreign callback");
        }
        return submit(session, Owner.Async.INSTANCE, callback, delay, period);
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

    private static BukkitTask submit(Session session, Owner owner, Object callback, long delay, long period) {
        LegacyTask task;
        synchronized (session) {
            if (!session.live()) throw denied(session, "schedule", owner, "plugin disabled");
            do {
                int id = IDS.updateAndGet(old -> old == Integer.MAX_VALUE ? ID_BASE + 1 : old + 1);
                task = new LegacyTask(id, session, owner, callback, period);
            } while (TASKS.putIfAbsent(task.getTaskId(), task) != null);
        }
        task.submit(delay);
        return task;
    }

    static void invoke(LegacyTask task, Owner owner, Runnable action) {
        ScopedValue.where(CURRENT, new Frame(task.session, owner, task)).run(action);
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
