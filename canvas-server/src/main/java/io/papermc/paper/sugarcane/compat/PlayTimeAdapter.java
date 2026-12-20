package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** PlayTimeManager 4.0.0. Keep live joins on the player and leaderboards on detached DB records. */
public final class PlayTimeAdapter {
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final String USERS = "me/thegabro/playtimemanager/Users/";
    private static final String ONLINE = USERS + "OnlineUser";
    private static final String MANAGER = USERS + "DBUsersManager";
    private static final String DBUSER = USERS + "DBUser";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String SCHEDULER = "org/bukkit/scheduler/BukkitScheduler";
    private static final String RUN = "(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;)Lorg/bukkit/scheduler/BukkitTask;";
    private static final String QUERY = "(Ljava/lang/String;Ljava/lang/String;Ljava/util/function/Consumer;)V";

    private PlayTimeAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("PlayTimeManager".equals(meta.getName()) && "4.0.0".equals(meta.getVersion()) && !meta.isFoliaSupported()
                && "8cc9b3c82a6a5b8e1e113a9ea0c005431a332989ced77f7a2c4dd97645ea7228".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    private static LegacyCompat.Session session(Object action) {
        var session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())
                || action.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] PlayTimeManager requires a reviewed callback");
        }
        return session;
    }

    public static BukkitTask joined(BukkitScheduler scheduler, Plugin plugin, Runnable ready, Player player) {
        var session = session(ready);
        if (session.plugin != plugin) throw new IllegalStateException("Foreign PlayTimeManager join");
        Runnable publish = () -> {
            if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player) ready.run();
        };
        return LegacyCompat.submit(session, new Owner.Following(player), publish, 1, -1);
    }

    // The offline database load completes into cache puts and consumers that only
    // read the detached row (streak resets, cycle windows, future completion).
    // Publish that completion on the global tick like the leaderboard snapshots.
    public static BukkitTask loaded(BukkitScheduler scheduler, Plugin plugin, Runnable publish) {
        var session = session(publish);
        if (session.plugin != plugin
                || !publish.getClass().getNestHost().getName().equals("me.thegabro.playtimemanager.Users.DBUser")) {
            throw new IllegalStateException("Unexpected PlayTimeManager database completion");
        }
        return LegacyCompat.submit(session, Owner.Global.INSTANCE, publish, 1, -1);
    }

    public static BukkitTask cache(BukkitScheduler scheduler, Plugin plugin, Runnable publish) {
        var session = session(publish);
        String host = publish.getClass().getNestHost().getName();
        if (session.plugin != plugin || !(host.equals("me.thegabro.playtimemanager.Events.QuitEventManager")
                || host.equals("me.thegabro.playtimemanager.Users.DBUsersManager"))) {
            // The same save routine can serve vanish callbacks. Do not redirect those.
            return scheduler.runTask(plugin, publish);
        }
        return LegacyCompat.submit(session, Owner.Global.INSTANCE, publish, 1, -1);
    }

    // The stock query returns live OnlineUsers when present. Its comparator then reads
    // statistics for other players. Only the two leaderboard queries need stored rows.
    public static void snapshot(Object manager, String uuid, String context, Consumer<Object> callback, Class<?> type)
            throws ReflectiveOperationException {
        var session = session(callback);
        if (!type.getName().equals("me.thegabro.playtimemanager.Users.DBUser")
                || type.getClassLoader() != session.plugin.getClass().getClassLoader()
                || manager.getClass() != callback.getClass().getNestHost()
                || !(context.equals("cached leaderboard update") || context.equals("leaderboard-update"))) {
            throw new IllegalStateException("Unexpected PlayTimeManager leaderboard");
        }
        var read = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
            .findStatic(type, "fromUUIDSync", MethodType.methodType(type, String.class));
        Runnable load = () -> {
            Object row;
            try {
                row = read.invoke(uuid);
            } catch (Throwable error) {
                if (error instanceof Error fatal) throw fatal;
                throw new IllegalStateException("PlayTimeManager leaderboard lookup failed", error);
            }
            Runnable publish = () -> callback.accept(row);
            if (session.live()) LegacyCompat.submit(session, Owner.Global.INSTANCE, publish, 1, -1);
        };
        LegacyCompat.submit(session, Owner.Async.INSTANCE, load, 0, -1);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean online = path.equals(ONLINE + ".class");
        boolean stored = path.equals(DBUSER + ".class");
        if ((!online && !stored && !path.equals(MANAGER + ".class")) || !REVIEWED.contains(meta)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        if (!path.equals(node.name + ".class")) throw new IllegalStateException("Unexpected PlayTimeManager class");
        int joins = 0, caches = 0, queries = 0, loads = 0;
        for (var method : node.methods) {
            for (var insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                if (!online && call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.owner.equals(MANAGER)
                        && call.name.equals("getUserFromUUIDAsyncWithContext") && call.desc.equals(QUERY)
                        && (method.name.equals("updateCachedTopPlayers") || method.name.equals("lambda$updateTopPlayersFromDB$1"))) {
                    method.instructions.insertBefore(call, new LdcInsnNode(Type.getObjectType(USERS + "DBUser")));
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PlayTimeAdapter.class),
                        "snapshot", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/util/function/Consumer;Ljava/lang/Class;)V", false));
                    queries++;
                }
                if (call.getOpcode() != Opcodes.INVOKEINTERFACE || !call.owner.equals(SCHEDULER)
                        || !call.name.equals("runTask") || !call.desc.equals(RUN)) continue;
                String args = "(L" + SCHEDULER + ";" + RUN.substring(1);
                if (stored && method.name.equals("lambda$fromUUIDAsync$0")
                        && method.desc.equals("(Ljava/lang/String;Ljava/util/function/Consumer;)V")) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PlayTimeAdapter.class),
                        "loaded", args, false));
                    loads++;
                } else if (online && method.name.equals("lambda$createOnlineUserAsync$0")
                        && method.desc.equals("(L" + ONLINE + ";Ljava/util/function/Consumer;)V")) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                    method.instructions.insertBefore(call, new FieldInsnNode(Opcodes.GETFIELD, ONLINE, "playerInstance", PLAYER));
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PlayTimeAdapter.class),
                        "joined", args.replace(")", PLAYER + ")"), false));
                    joins++;
                } else if (online ? method.name.equals("lambda$updateAllOnQuitInternal$0")
                                  : method.name.equals("lambda$updateTopPlayersFromDB$2")) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PlayTimeAdapter.class),
                        "cache", args, false));
                    caches++;
                }
            }
        }
        if (joins != (online ? 1 : 0) || caches != (stored ? 0 : 1)
                || queries != (online || stored ? 0 : 2) || loads != (stored ? 1 : 0)) {
            throw new IllegalStateException("Unexpected PlayTimeManager callback shape");
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
