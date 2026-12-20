package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

/** PrimeSeller-Fork keeps per-player state in static maps and scans inventories from a single timer. */
public final class PrimeSellerAdapter {
    private static final String COMMANDS = "me/byteswing/primeseller/commands/PrimeSellerCommands";
    private static final String MANAGER = "me/byteswing/primeseller/managers/AutoSellerManager";
    private static final String TIMER = "me/byteswing/primeseller/tasks/AutoSellTask";
    private static final String PROCESS = "processPlayerAutoSell";
    private static final String CONCURRENT = "java/util/concurrent/ConcurrentHashMap";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private PrimeSellerAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("PrimeSeller-Fork".equals(meta.getName()) && "2.1.2".equals(meta.getVersion()) && !meta.isFoliaSupported()
                && "e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    public static void checkSettings(JavaPlugin plugin) {
        if (!REVIEWED.contains(plugin.getPluginMeta())) return;
        File directory = plugin.getDataFolder();
        var prices = YamlConfiguration.loadConfiguration(new File(directory, "config.yml"));
        var items = YamlConfiguration.loadConfiguration(new File(directory, "items.yml"));
        requireUnlimited(prices.get("understating-price.enable"), items.get("limited.enable"), items.get("unlimited.enable"));
    }

    // These counters are shared across player regions. Never silently change operator pricing.
    static void requireUnlimited(Object priceReduction, Object limited, Object unlimited) {
        if (!Boolean.FALSE.equals(priceReduction) || !Boolean.FALSE.equals(limited) || !Boolean.TRUE.equals(unlimited)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] PrimeSeller-Fork 2.1.2 requires "
                + "understating-price.enable=false in config.yml and limited.enable=false, unlimited.enable=true in items.yml. "
                + "Shared stock and price reductions are unsupported.");
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean manager = (MANAGER + ".class").equals(path);
        boolean commands = (COMMANDS + ".class").equals(path);
        if ((!manager && !commands && !(TIMER + ".class").equals(path)) || !REVIEWED.contains(meta)) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!(manager ? MANAGER : commands ? COMMANDS : TIMER).equals(node.name)) throw new IllegalStateException("Wrong seller class");
        int edits = 0;
        for (var method : node.methods) {
            if (commands) {
                if ("reloadConfig".equals(method.name) && "()V".equals(method.desc)) {
                    var verify = new InsnList();
                    verify.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    verify.add(new FieldInsnNode(Opcodes.GETFIELD, COMMANDS, "plugin",
                        "Lme/byteswing/primeseller/PrimeSeller;"));
                    verify.add(new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PrimeSellerAdapter.class),
                        "checkSettings", "(Lorg/bukkit/plugin/java/JavaPlugin;)V", false));
                    method.instructions.insert(verify);
                    edits++;
                }
                continue;
            }
            if (manager && ("loadPlayerData".equals(method.name) || "savePlayerData".equals(method.name))
                    && "(Lorg/bukkit/entity/Player;)V".equals(method.desc) && (method.access & Opcodes.ACC_STATIC) != 0) {
                // Both methods use one mutable YAML document and one synchronous file. Neither schedules work.
                method.access |= Opcodes.ACC_SYNCHRONIZED;
                edits++;
            }
            if (!(manager ? "<clinit>" : "run").equals(method.name) || !"()V".equals(method.desc)) continue;
            for (var insn : method.instructions.toArray()) {
                if (manager) {
                    // The three UUID indexes are declared as Map. Their per-player values stay on the player owner.
                    if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW
                            && "java/util/HashMap".equals(type.desc)) {
                        type.desc = CONCURRENT;
                        edits++;
                    } else if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESPECIAL
                            && "java/util/HashMap".equals(call.owner) && "<init>".equals(call.name) && "()V".equals(call.desc)) {
                        call.owner = CONCURRENT;
                        edits++;
                    }
                } else if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && MANAGER.equals(call.owner) && PROCESS.equals(call.name) && "(Lorg/bukkit/entity/Player;)V".equals(call.desc)) {
                    method.instructions.insertBefore(call, new LdcInsnNode(new Handle(
                        Opcodes.H_INVOKESTATIC, call.owner, call.name, call.desc, false)));
                    call.owner = Type.getInternalName(PrimeSellerAdapter.class);
                    call.name = "queue";
                    call.desc = "(Lorg/bukkit/entity/Player;Ljava/lang/invoke/MethodHandle;)V";
                    edits++;
                }
            }
        }
        if (edits != (manager ? 8 : 1)) throw new IllegalStateException("Unexpected PrimeSeller-Fork call sites");
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static void queue(Player player, MethodHandle process) {
        var session = LegacyCompat.sellerTimer();
        MethodHandleInfo method = MethodHandles.lookup().revealDirect(process);
        if (session == null || !REVIEWED.contains(session.plugin.getPluginMeta())
                || method.getReferenceKind() != MethodHandleInfo.REF_invokeStatic
                || method.getDeclaringClass().getClassLoader() != session.plugin.getClass().getClassLoader()
                || !MANAGER.equals(Type.getInternalName(method.getDeclaringClass())) || !PROCESS.equals(method.getName())
                || !method.getMethodType().equals(MethodType.methodType(void.class, Player.class))) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Unreviewed PrimeSeller-Fork timer");
        }
        LegacyCompat.submit(session, new Owner.Following(player), (Runnable) () -> {
            if (!player.isOnline()) return;
            try {
                process.invokeExact(player);
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new IllegalStateException("PrimeSeller-Fork auto-sale failed", ex);
            }
        }, 1, -1);
    }
}
