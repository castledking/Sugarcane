package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.text.DecimalFormat;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Route the two separately reviewed PrimeSeller timers to each online player. */
public final class PrimeSellerAdapter {
    private static final String ROOT = "me/byteswing/primeseller/";
    private static final String ORIGINAL = ROOT + "managers/AutoSellManager";
    private static final String UPDATE = ROOT + "tasks/UpdaterTask";
    private static final Set<String> SHARED = Set.of(
        ROOT + "menu/GuiMenu", ROOT + "util/Util", ROOT + "util/Updater", ROOT + "Expansions",
        ROOT + "listeners/PlayerJoinListener", ROOT + "listeners/SellerListener",
        ROOT + "economy/VaultEconomy", ROOT + "economy/CoinsEngineEconomy");
    private static final String COMMANDS = ROOT + "commands/PrimeSellerCommands";
    private static final String MANAGER = ROOT + "managers/AutoSellerManager";
    private static final String TIMER = ROOT + "tasks/AutoSellTask";
    private static final String PROCESS = "processPlayerAutoSell";
    private static final String HASH = "java/util/HashMap";
    private static final String CONCURRENT = "java/util/concurrent/ConcurrentHashMap";
    private static final Map<PluginMeta, String> REVIEWED = Collections.synchronizedMap(new WeakHashMap<>());

    private PrimeSellerAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("PrimeSeller-Fork".equals(meta.getName()) && "2.1.2".equals(meta.getVersion()) && !meta.isFoliaSupported()
                && "e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff".equals(fingerprint)) {
            REVIEWED.put(meta, MANAGER);
        } else if ("PrimeSeller".equals(meta.getName()) && "3.0.1".equals(meta.getVersion()) && !meta.isFoliaSupported()
                && "77584874de0261771f27befeb1fffd584312a07165be7c1c410cfe6fab560b1e".equals(fingerprint)) {
            REVIEWED.put(meta, ORIGINAL);
        }
    }

    public static void checkSettings(JavaPlugin plugin) {
        if (!REVIEWED.containsKey(plugin.getPluginMeta())) return;
        File directory = plugin.getDataFolder();
        var prices = YamlConfiguration.loadConfiguration(new File(directory, "config.yml"));
        var items = YamlConfiguration.loadConfiguration(new File(directory, "items.yml"));
        requireUnlimited(prices.get("understating-price.enable"), items.get("limited.enable"), items.get("unlimited.enable"));
    }

    // These counters are shared across player regions. Never silently change operator pricing.
    static void requireUnlimited(Object priceReduction, Object limited, Object unlimited) {
        if (!Boolean.FALSE.equals(priceReduction) || !Boolean.FALSE.equals(limited) || !Boolean.TRUE.equals(unlimited)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] The reviewed PrimeSeller build requires "
                + "understating-price.enable=false in config.yml and limited.enable=false, unlimited.enable=true in items.yml. "
                + "Shared stock and price reductions are unsupported.");
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!path.startsWith(ROOT) || !path.endsWith(".class")) return bytes;
        String target = REVIEWED.get(meta);
        if (target == null) return bytes;
        String name = path.substring(0, path.length() - 6);
        boolean manager = target.equals(name);
        boolean commands = COMMANDS.equals(name);
        boolean original = ORIGINAL.equals(target);
        boolean shared = original && SHARED.contains(name);
        boolean refresh = original && UPDATE.equals(name);
        if (!manager && !commands && !shared && !refresh && !TIMER.equals(name)) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!name.equals(node.name)) throw new IllegalStateException("Wrong seller class");
        int edits = 0;
        for (var method : node.methods) {
            if (original && (manager || shared)) {
                // Price formatting happens concurrently on different owners, including the manual sale path.
                for (var insn : method.instructions.toArray()) {
                    if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && "java/text/DecimalFormat".equals(call.owner) && "format".equals(call.name)
                            && "(D)Ljava/lang/String;".equals(call.desc)) {
                        call.setOpcode(Opcodes.INVOKESTATIC);
                        call.owner = Type.getInternalName(PrimeSellerAdapter.class);
                        call.desc = "(Ljava/text/DecimalFormat;D)Ljava/lang/String;";
                    }
                }
                if (shared) continue;
            }
            if (refresh) {
                if ("run".equals(method.name) && "()V".equals(method.desc)) {
                    // Even an empty-server check can race a first join. Keep the startup catalog immutable.
                    method.instructions.clear();
                    method.tryCatchBlocks.clear();
                    if (method.localVariables != null) method.localVariables.clear();
                    method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                        Type.getInternalName(PrimeSellerAdapter.class), "stopRotation",
                        "(Lorg/bukkit/scheduler/BukkitRunnable;)V", false));
                    method.instructions.add(new InsnNode(Opcodes.RETURN));
                    edits++;
                }
                continue;
            }
            if (commands) {
                if (original && "onCommand".equals(method.name)) {
                    var start = new InsnList();
                    var ready = new LabelNode();
                    start.add(new VarInsnNode(Opcodes.ALOAD, 1));
                    start.add(new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(PrimeSellerAdapter.class),
                        "canAdmin", "(Lorg/bukkit/command/CommandSender;)Z", false));
                    start.add(new JumpInsnNode(Opcodes.IFNE, ready));
                    start.add(new InsnNode(Opcodes.ICONST_1)); // command handled, no mutation
                    start.add(new InsnNode(Opcodes.IRETURN));
                    start.add(ready);
                    start.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
                    method.instructions.insert(start);
                    edits++;
                }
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
                        && target.equals(call.owner) && PROCESS.equals(call.name) && "(Lorg/bukkit/entity/Player;)V".equals(call.desc)) {
                    method.instructions.insertBefore(call, new LdcInsnNode(new Handle(
                        Opcodes.H_INVOKESTATIC, call.owner, call.name, call.desc, false)));
                    call.owner = Type.getInternalName(PrimeSellerAdapter.class);
                    call.name = "queue";
                    call.desc = "(Lorg/bukkit/entity/Player;Ljava/lang/invoke/MethodHandle;)V";
                    edits++;
                }
            }
        }
        int expected = shared ? 0 : manager ? 8 : commands && original ? 2 : 1;
        if (edits != expected) throw new IllegalStateException("Unexpected PrimeSeller call sites in " + name);
        if (original && (shared || manager)) adaptIndexes(node);
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    // Only these static indexes have a concrete HashMap descriptor. Do not remap method
    // signatures (notably Bukkit Inventory.removeItem, which always returns HashMap).
    static void adaptIndexes(ClassNode node) {
        for (var field : node.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0 && "Ljava/util/HashMap;".equals(field.desc)) {
                field.desc = "Ljava/util/Map;";
                if (field.signature != null) field.signature = field.signature.replace(HASH, "java/util/Map");
            }
        }
        for (var method : node.methods) {
            for (var insn : method.instructions.toArray()) {
                if (insn instanceof FieldInsnNode field && field.owner.startsWith(ROOT)
                        && "Ljava/util/HashMap;".equals(field.desc)) {
                    field.desc = "Ljava/util/Map;";
                } else if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW
                        && HASH.equals(type.desc) && "<clinit>".equals(method.name)) {
                    type.desc = CONCURRENT;
                } else if (insn instanceof MethodInsnNode call && HASH.equals(call.owner)) {
                    if ("<init>".equals(call.name)) {
                        if ("<clinit>".equals(method.name)) call.owner = CONCURRENT;
                    } else {
                        call.setOpcode(Opcodes.INVOKEINTERFACE);
                        call.owner = "java/util/Map";
                        call.itf = true;
                    }
                }
            }
        }
    }

    public static String format(DecimalFormat formatter, double amount) {
        synchronized (formatter) {
            return formatter.format(amount);
        }
    }

    public static void stopRotation(BukkitRunnable task) {
        var session = LegacyCompat.sellerTimer();
        if (session == null || !ORIGINAL.equals(REVIEWED.get(session.plugin.getPluginMeta()))) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Unreviewed PrimeSeller refresh");
        }
        task.cancel();
        session.plugin.getLogger().warning("[SugarcaneLegacy] Disabled PrimeSeller catalog rotation. "
            + "The reviewed 3.0.1 profile keeps the startup catalog until restart.");
    }

    public static boolean canAdmin(CommandSender sender) {
        if (!sender.hasPermission("primeseller.admin")) return true; // plugin supplies its own denial
        sender.sendMessage("[SugarcaneLegacy] PrimeSeller catalog changes require a server restart.");
        return false;
    }

    public static void queue(Player player, MethodHandle process) {
        var session = LegacyCompat.sellerTimer();
        MethodHandleInfo method = MethodHandles.lookup().revealDirect(process);
        String expected = session == null ? null : REVIEWED.get(session.plugin.getPluginMeta());
        if (expected == null
                || method.getReferenceKind() != MethodHandleInfo.REF_invokeStatic
                || method.getDeclaringClass().getClassLoader() != session.plugin.getClass().getClassLoader()
                || !expected.equals(Type.getInternalName(method.getDeclaringClass())) || !PROCESS.equals(method.getName())
                || !method.getMethodType().equals(MethodType.methodType(void.class, Player.class))) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Unreviewed PrimeSeller timer");
        }
        LegacyCompat.submit(session, new Owner.Following(player), (Runnable) () -> {
            if (!player.isOnline()) return;
            try {
                process.invokeExact(player);
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new IllegalStateException("PrimeSeller auto-sale failed", ex);
            }
        }, 1, -1);
    }
}
