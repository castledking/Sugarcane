package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.sugarcane.compat.LegacyProfiles.Profile;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Bridges audited Bukkit entry points without changing any Folia thread checks. */
public final class LegacyCompat {
    // PluginBase.equals compares names, including across a reload. A Session is one enable only.
    private static final ConcurrentMap<String, Session> ACTIVE = new ConcurrentHashMap<>();
    private static final ConcurrentMap<Integer, LegacyTask> TASKS = new ConcurrentHashMap<>();
    private static final int ID_BASE = 1_000_000_000;
    private static final AtomicInteger IDS = new AtomicInteger(ID_BASE);
    private static final ScopedValue<Frame> CURRENT = ScopedValue.newInstance();

    private LegacyCompat() {}

    private record Frame(Session session, Owner owner, LegacyTask task) {}

    static final class Session {
        final JavaPlugin plugin;
        final Profile profile;
        final HmcStorage cosmetics;

        Session(JavaPlugin plugin, Profile profile) {
            this.plugin = plugin;
            this.profile = profile;
            this.cosmetics = HmcAdapter.reviewed(plugin.getPluginMeta()) ? new HmcStorage(plugin.getLogger()) : null;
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
        if (session.cosmetics != null) HmcAdapter.checkSettings(plugin);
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
        if (session == null) return;
        cancelAll(session, true);
        if (session.cosmetics != null) {
            session.cosmetics.shutdown(Bukkit.isStopping() && ca.spottedleaf.moonrise.common.util.TickThread.isShutdownThread());
        }
    }

    public static void event(RegisteredListener listener, Event event) throws EventException {
        Session session = session(listener.getPlugin());
        if (session == null) {
            listener.callEvent(event);
            return;
        }
        Owner owner = Owner.from(event);
        checkOwner(session, event.getEventName(), owner);
        ScopedValue.where(CURRENT, new Frame(session, owner, null)).call(() -> {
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
        Owner owner = sender instanceof Entity entity ? new Owner.Following(entity)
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
        if (frame == null || frame.session != session || frame.owner == null || frame.owner == Owner.Async.INSTANCE
            || plugin.getClass().getClassLoader() != callback.getClass().getClassLoader()) {
            throw denied(session, "schedule", null, "missing owner or foreign callback");
        }
        if (session.profile != Profile.OWNER_TIMERS && session.profile != Profile.OWNER_AND_ASYNC
            && session.profile != Profile.TPS_HUD) {
            throw denied(session, "schedule", frame.owner, "profile does not permit timers");
        }
        return submit(session, frame.owner, callback, Math.max(1, delay), period);
    }

    public static BukkitTask scheduleAsync(Plugin plugin, Object callback, long delay, long period) {
        Session session = session(plugin);
        if (session == null) return null;
        if (session.profile != Profile.OWNER_AND_ASYNC) {
            throw denied(session, "async task", null, "outside the supported timer API");
        }
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.session != session
            || callback.getClass().getClassLoader() != plugin.getClass().getClassLoader()) {
            throw denied(session, "async task", null, "missing plugin context or foreign callback");
        }
        return submit(session, Owner.Async.INSTANCE, callback, delay, period);
    }

    // A continuation may capture only the exact player from this plugin's owning callback.
    static Session playerSession(Plugin plugin, UUID id) {
        Frame frame = CURRENT.isBound() ? CURRENT.get() : null;
        if (frame == null || frame.session.plugin != plugin || !frame.session.live()
                || !(frame.owner instanceof Owner.Following following)
                || !(following.entity() instanceof Player player) || !following.current()
                || !player.getUniqueId().equals(id)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Missing player owner for " + plugin.getName());
        }
        return frame.session;
    }

    // HMC's onEnd snapshots the in-memory user records before Canvas disconnects the players.
    // This exception is private to serializing data after a complete halt, never to scheduling or world access.
    static HmcStorage cosmeticWriter(Plugin plugin, UUID id) {
        Session current;
        if (ca.spottedleaf.moonrise.common.util.TickThread.isShutdownThread() && Bukkit.isStopping()
                && !plugin.isEnabled() && io.papermc.paper.threadedregions.TickRegions.getScheduler().getTotalThreadCount() == 0) {
            current = session(plugin);
        } else {
            current = playerSession(plugin, id);
        }
        if (current == null || current.cosmetics == null) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Unreviewed cosmetics save");
        }
        return current.cosmetics;
    }

    static BukkitTask submit(Session session, Owner owner, Object callback, long delay, long period) {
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
        if (id <= ID_BASE) return false;
        LegacyTask task = TASKS.get(id);
        // A second cancellation must not reach CraftScheduler.handle, which throws on Folia.
        // Check the live map before the high-water mark in case the id counter has wrapped.
        if (task == null) return id <= IDS.get();
        task.cancel();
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
