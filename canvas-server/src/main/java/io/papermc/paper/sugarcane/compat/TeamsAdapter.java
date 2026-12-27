package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** BetterTeams 5.1.9 declares Folia but uses two synchronous Bukkit timers. No generic sync grant. */
public final class TeamsAdapter {
    static final String PIN = "feda6a5f39ab8de62614b4e176bcb8f1a7050e91c493c7f78651ade7964787d5";
    private static final String MAIN = "com/booksaw/betterTeams/Main";
    private static final String TEAM = "com/booksaw/betterTeams/Team";
    private static final String SCHEDULER = "org/bukkit/scheduler/BukkitScheduler";
    private static final String SNAPSHOT = "java/util/concurrent/CopyOnWriteArrayList";
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private TeamsAdapter() {}

    static boolean requested(PluginMeta meta, String setting) {
        return ("reviewed".equals(setting) || setting.isEmpty() && !LegacyProfiles.strictDefault())
            && meta instanceof PluginDescriptionFile && meta.isFoliaSupported()
            && "BetterTeams".equals(meta.getName()) && "5.1.9".equals(meta.getVersion());
    }

    static void review(PluginMeta meta, String fingerprint) {
        if (requested(meta, "reviewed") && PIN.equals(fingerprint)) ENABLED.add(meta);
    }

    static boolean reviewed(Plugin plugin) {
        return ENABLED.contains(plugin.getPluginMeta());
    }

    static void checkScoreboard(Plugin plugin) {
        // The default integration creates a scoreboard team from a player command after
        // membership storage has already changed. Refuse before any listener is registered.
        if (reviewed(plugin) && plugin.getConfig().getBoolean("useTeams", true)) {
            throw new IllegalStateException("[SugarcaneLegacy] BetterTeams 5.1.9 requires useTeams: false in "
                + "plugins/BetterTeams/config.yml before startup. Its scoreboard integration writes off the global tick.");
        }
    }

    public static BukkitTask extensions(BukkitScheduler ignored, Plugin plugin, Runnable action, long delay) {
        return LegacyCompat.submit(LegacyCompat.teamTimer(plugin, action), Owner.Global.INSTANCE, action, delay, -1);
    }

    public static void expire(BukkitScheduler ignored, Plugin plugin, Consumer<BukkitTask> action, long delay,
                              UUID id, List<UUID> invitations) {
        var session = LegacyCompat.teamTimer(plugin, action);
        // An entity timer alone retires on logout, leaving a permanent invitation. Keep the
        // deadline independent of that connection. Only the copy-on-write list is shared.
        Consumer<BukkitTask> deadline = task -> {
            Player invited = Bukkit.getPlayer(id);
            Runnable offline = () -> invitations.remove(id);
            if (invited == null || !invited.getScheduler().execute(plugin, () -> {
                if (!session.live()) return;
                if (Bukkit.getPlayer(id) == invited) action.accept(task);
                else offline.run();
            }, offline, 1L)) offline.run();
        };
        LegacyCompat.submit(session, Owner.Global.INSTANCE, deadline, delay, -1);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean team = (TEAM + ".class").equals(path);
        if ((!team && !(MAIN + ".class").equals(path)) || !ENABLED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!(team ? TEAM : MAIN).equals(node.name)) throw new IllegalStateException("Wrong BetterTeams class");
        int timers = 0, lists = 0;
        for (var method : node.methods) {
            for (var insn : method.instructions) {
                // Add on the inviter, iterate on a joining player, expire on the recipient.
                if (team && method.name.equals("<init>") && insn instanceof FieldInsnNode field
                        && field.getOpcode() == Opcodes.PUTFIELD && TEAM.equals(field.owner)
                        && field.name.equals("invitedPlayers") && field.desc.equals("Ljava/util/List;")
                        && field.getPrevious() instanceof MethodInsnNode init && init.owner.equals("java/util/ArrayList")
                        && init.name.equals("<init>") && init.desc.equals("()V")
                        && init.getPrevious().getOpcode() == Opcodes.DUP
                        && init.getPrevious().getPrevious() instanceof TypeInsnNode allocation
                        && allocation.getOpcode() == Opcodes.NEW && allocation.desc.equals(init.owner)) {
                    allocation.desc = init.owner = SNAPSHOT;
                    lists++;
                }
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEINTERFACE
                        || !SCHEDULER.equals(call.owner) || !call.name.equals("runTaskLater")) continue;
                if (team && method.name.equals("invite") && method.desc.equals("(Ljava/util/UUID;)V")
                        && call.desc.equals("(Lorg/bukkit/plugin/Plugin;Ljava/util/function/Consumer;J)V")) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 1));
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                    method.instructions.insertBefore(call, new FieldInsnNode(Opcodes.GETFIELD, TEAM, "invitedPlayers", "Ljava/util/List;"));
                    call.name = "expire";
                    call.desc = "(L" + SCHEDULER + ";Lorg/bukkit/plugin/Plugin;Ljava/util/function/Consumer;JLjava/util/UUID;Ljava/util/List;)V";
                } else if (!team && method.name.equals("setupExtension") && method.desc.equals("()V")
                        && call.desc.equals("(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;J)Lorg/bukkit/scheduler/BukkitTask;")) {
                    call.name = "extensions";
                    call.desc = "(L" + SCHEDULER + ";" + call.desc.substring(1);
                } else continue;
                call.setOpcode(Opcodes.INVOKESTATIC);
                call.owner = Type.getInternalName(TeamsAdapter.class);
                call.itf = false;
                timers++;
            }
        }
        if (timers != 1 || lists != (team ? 2 : 0)) throw new IllegalStateException("Unexpected BetterTeams timer or invitation list");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
