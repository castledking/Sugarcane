package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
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
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Explicitly pinned DecentHolograms 2.10.1. Only void, per-viewer work can be deferred. */
public final class DecentViewers {
    private static final String BASE = "eu/decentsoftware/holograms/";
    private static final String VERSION = BASE + "api/utils/reflect/Version";
    private static final String HOLOGRAM = BASE + "api/holograms/Hologram";
    private static final String LINE = HOLOGRAM + "Line";
    private static final String EVENTS = BASE + "api/listeners/PlayerListener";
    private static final String MANAGER = HOLOGRAM + "Manager";
    private static final String VIEWER = BASE + "platform/bukkit/player/BukkitPlayer";
    private static final String PACKETS = BASE + "nms/NmsPacketListenerService";
    private static final String CLICK = BASE + "event/HologramClickEvent";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String BRIDGE = Type.getInternalName(DecentViewers.class);
    private static final Set<String> TARGETS = Set.of(VERSION, MANAGER, HOLOGRAM, LINE, EVENTS, VIEWER, PACKETS, CLICK);
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Handle LAMBDA = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
            + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);

    private DecentViewers() {}

    static void review(PluginMeta meta, String pin) {
        if (!meta.isFoliaSupported() && "DecentHolograms".equals(meta.getName()) && "2.10.1".equals(meta.getVersion())
                && "eu.decentsoftware.holograms.plugin.DecentHologramsPlugin".equals(meta.getMainClass())
                && "a764e6a72428674311afa1712c2a6668ebe11917713948850d804bc7b6687593".equals(pin)) {
            ENABLED.add(meta);
        }
    }

    static boolean enabled(PluginMeta meta) {
        return ENABLED.contains(meta);
    }

    public static void defer(Player player, Runnable action) {
        var session = LegacyCompat.callerSession();
        if (session == null || !ENABLED.contains(session.plugin.getPluginMeta())
                || action.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Missing reviewed DecentHolograms viewer context");
        }
        LegacyCompat.submit(session, new Owner.Following(player), (Runnable) () -> {
            if (player.isOnline()) action.run();
        }, 1, -1);
    }

    public static List<Player> requireLocalViewers(List<Player> viewers) {
        for (Player player : viewers) {
            if (player != null) requireViewer(player);
        }
        return viewers;
    }

    public static void requireViewer(Player player) {
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] DecentHolograms synchronous range or display query needs the viewer's region");
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!path.startsWith(BASE) || !path.endsWith(".class") || !TARGETS.contains(path.substring(0, path.length() - 6))
                || !ENABLED.contains(meta)) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!(node.name + ".class").equals(path)) throw new IllegalStateException("Mismatched DecentHolograms class");
        switch (node.name) {
            case EVENTS -> {
                for (String event : List.of("Join", "Quit", "Respawn", "Teleport")) {
                    keepOnPlayer(method(node, "on" + event, "(Lorg/bukkit/event/player/Player" + event + "Event;)V"));
                }
            }
            case LINE -> guardLineViewers(node);
            case PACKETS -> replaceNetworkListener(node);
            case CLICK -> markClickThread(node);
            case VERSION -> addPatchVersion(method(node, "<clinit>", "()V"));
            case MANAGER -> route(node, "updateVisibility", PLAYER + "L" + HOLOGRAM + ";", "updateVisibility", 1);
            case HOLOGRAM -> {
                // The private methods normally run under visibilityMutex. Re-enter through
                // the public methods so the owner takes that same mutex after the handoff.
                route(node, "performUpdate", "Z" + PLAYER, "update", 2);
                route(node, "performUpdateAnimations", PLAYER, "updateAnimations", 1);
                route(node, "lambda$showAll$5", PLAYER, "lambda$showAll$5", 1);
                guard(method(node, "show", "(" + PLAYER + "I)Z"), false);
                guard(method(node, "isInRange", "(" + PLAYER + "D)Z"), false);
            }
            case VIEWER -> guard(method(node, "getLocation", "()L" + BASE + "platform/api/data/DecentLocation;"), true);
            default -> throw new IllegalStateException("Unexpected DecentHolograms target");
        }
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        return node.methods.stream().filter(m -> name.equals(m.name) && desc.equals(m.desc)).findFirst()
            .orElseThrow(() -> new IllegalStateException("Missing DecentHolograms method " + name));
    }

    // The event already runs on the player. In particular, a late async quit would
    // erase the new connection's page and click state for the same UUID.
    private static void keepOnPlayer(MethodNode method) {
        int matches = 0;
        for (var instruction : method.instructions.toArray()) {
            if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC
                    || !call.owner.equals(BASE + "api/utils/scheduler/S") || !call.name.equals("async")
                    || !call.desc.equals("(Ljava/lang/Runnable;)V")) continue;
            var check = new InsnList();
            check.add(new VarInsnNode(Opcodes.ALOAD, 1));
            check.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "org/bukkit/event/player/PlayerEvent", "getPlayer", "()" + PLAYER, false));
            check.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "requireViewer", "(" + PLAYER + ")V", false));
            method.instructions.insertBefore(call, check);
            method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/lang/Runnable", "run", "()V", true));
            matches++;
        }
        if (matches != 1) throw new IllegalStateException("Unexpected DecentHolograms listener " + method.name);
    }

    // Direct line edits and renderer replacement can bypass the manager. Check the
    // entire audience before resolving placeholders or sending packets to anyone.
    private static void guardLineViewers(ClassNode node) {
        var audience = method(node, "getPlayers", "(Z[" + PLAYER + ")Ljava/util/List;");
        var previous = method(node, "hidePreviousIfNecessary", "()V");
        int returns = 0;
        int lookups = 0;
        for (var instruction : audience.instructions.toArray()) {
            if (instruction.getOpcode() == Opcodes.ARETURN) {
                audience.instructions.insertBefore(instruction, checkList());
                returns++;
            }
        }
        for (var instruction : previous.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call && LINE.equals(call.owner)
                    && call.name.equals("getViewerPlayers") && call.desc.equals("()Ljava/util/List;")) {
                previous.instructions.insert(call, checkList());
                lookups++;
            }
        }
        if (returns != 1 || lookups != 1) throw new IllegalStateException("Unexpected DecentHolograms line audience");
    }

    private static MethodInsnNode checkList() {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "requireLocalViewers", "(Ljava/util/List;)Ljava/util/List;", false);
    }

    // Like upstream 8f00c78d and 627ff7d6, extend only v26_2's recognized version list.
    private static void addPatchVersion(MethodNode initializer) {
        int matches = 0;
        for (var instruction : initializer.instructions.toArray()) {
            if (!(instruction instanceof LdcInsnNode version) || !"26.2".equals(version.cst)) continue;
            var array = instruction.getPrevious().getPrevious().getPrevious();
            var store = instruction.getNext();
            if (!(array instanceof TypeInsnNode type) || type.getOpcode() != Opcodes.ANEWARRAY || !"java/lang/String".equals(type.desc)
                    || array.getPrevious().getOpcode() != Opcodes.ICONST_1 || store.getOpcode() != Opcodes.AASTORE
                    || !(store.getNext().getNext() instanceof FieldInsnNode field)
                    || !field.owner.equals(VERSION) || !field.name.equals("v26_2")) {
                throw new IllegalStateException("Unexpected DecentHolograms version table");
            }
            initializer.instructions.set(array.getPrevious(), new InsnNode(Opcodes.ICONST_2));
            var extra = new InsnList();
            extra.add(new InsnNode(Opcodes.DUP));
            extra.add(new InsnNode(Opcodes.ICONST_1));
            extra.add(new LdcInsnNode("26.4.1"));
            extra.add(new InsnNode(Opcodes.AASTORE));
            initializer.instructions.insert(store, extra);
            matches++;
        }
        if (matches != 1) throw new IllegalStateException("Unexpected DecentHolograms adapter count");
    }

    // Keep the service's listener identity for shutdown, but exchange the Netty
    // channel interceptor for Paper's event after the owning region received a hit.
    private static void replaceNetworkListener(ClassNode node) {
        int changes = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("<init>") && !method.name.equals("shutdown")) continue;
            for (var instruction : method.instructions.toArray()) {
                if (!(instruction instanceof MethodInsnNode call)) continue;
                if (call.owner.equals("org/bukkit/plugin/PluginManager") && call.name.equals("registerEvents")
                        && call.desc.equals("(Lorg/bukkit/event/Listener;Lorg/bukkit/plugin/Plugin;)V")) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 3));
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(DecentClicks.class),
                        "listen", "(Lorg/bukkit/plugin/PluginManager;Lorg/bukkit/event/Listener;Lorg/bukkit/plugin/Plugin;Ljava/lang/Object;)V", false));
                    changes++;
                } else if (PACKETS.equals(call.owner) && call.desc.equals("()V")
                        && (call.name.equals("registerListenerForAllPlayers") || call.name.equals("unregisterListenerForAllPlayers"))) {
                    method.instructions.set(call, new InsnNode(Opcodes.POP));
                    changes++;
                }
            }
        }
        if (changes != 3) throw new IllegalStateException("Unexpected DecentHolograms packet registration");
    }

    private static void markClickThread(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (!method.name.equals("<init>")) continue;
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.name.equals("<init>")
                        && call.owner.equals(node.superName) && call.desc.equals("(Z)V")
                        && call.getPrevious().getOpcode() == Opcodes.ICONST_1) {
                    // The upstream event assumes it is always called from a Netty thread.
                    method.instructions.set(call.getPrevious(), new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "org/bukkit/Bukkit", "isPrimaryThread", "()Z", false));
                    method.instructions.insertBefore(call, new InsnNode(Opcodes.ICONST_1));
                    method.instructions.insertBefore(call, new InsnNode(Opcodes.IXOR));
                    return;
                }
            }
        }
        throw new IllegalStateException("Unexpected DecentHolograms click event");
    }

    private static void guard(MethodNode method, boolean field) {
        var prefix = new InsnList();
        prefix.add(new VarInsnNode(Opcodes.ALOAD, field ? 0 : 1));
        if (field) prefix.add(new FieldInsnNode(Opcodes.GETFIELD, VIEWER, "platformPlayer", PLAYER));
        prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "requireViewer", "(" + PLAYER + ")V", false));
        method.instructions.insert(prefix);
    }

    private static void route(ClassNode node, String name, String args, String resume, int playerIndex) {
        String desc = "(" + args + ")V";
        MethodNode original = method(node, name, desc);
        method(node, resume, desc);
        var prefix = new InsnList();
        LabelNode local = new LabelNode();
        prefix.add(new VarInsnNode(Opcodes.ALOAD, playerIndex));
        prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/bukkit/Bukkit", "isOwnedByCurrentRegion", "(Lorg/bukkit/entity/Entity;)Z", false));
        prefix.add(new JumpInsnNode(Opcodes.IFNE, local));
        prefix.add(new VarInsnNode(Opcodes.ALOAD, playerIndex));
        prefix.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (Type arg : Type.getArgumentTypes(desc)) {
            prefix.add(new VarInsnNode(arg.getOpcode(Opcodes.ILOAD), slot));
            slot += arg.getSize();
        }
        Type run = Type.getMethodType("()V");
        prefix.add(new InvokeDynamicInsnNode("run", "(L" + node.name + ";" + args + ")Ljava/lang/Runnable;", LAMBDA,
            run, new Handle(Opcodes.H_INVOKEVIRTUAL, node.name, resume, desc, false), run));
        prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "defer", "(" + PLAYER + "Ljava/lang/Runnable;)V", false));
        prefix.add(new InsnNode(Opcodes.RETURN));
        prefix.add(local);
        prefix.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        original.instructions.insert(prefix);
    }
}
