package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** DonutOrders 1.0.3. Redirect only the two menu queries, never economy or delivery callbacks. */
public final class OrdersAdapter {
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String CONSUMER = "Ljava/util/function/Consumer;";

    private OrdersAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("DonutOrders".equals(meta.getName())
                && "39a3c9f7c4dad17d24052bd5ff9cb38b6bfba696b23b030bb635e1dd82872a42".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return (path.equals("e.class") || path.equals("j.class")) && REVIEWED.contains(meta);
    }

    public static <T> Consumer<T> onViewer(Consumer<T> render, Player viewer) {
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())
                || render.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] DonutOrders requires its reviewed menu callback");
        }
        return rows -> {
            if (!session.live()) return;
            Runnable show = () -> {
                if (viewer.isOnline()) render.accept(rows);
            };
            LegacyCompat.submit(session, new Owner.Following(viewer), show, 1, -1);
        };
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        boolean board = node.name.equals("e");
        if ((!board && !node.name.equals("j")) || !path.equals(node.name + ".class")) {
            throw new IllegalStateException("Unexpected DonutOrders menu");
        }
        // e.a(Player, state) loads the board. j.a(Player) queries that player's
        // orders by UUID. Both pass a list consumer to p.a and return void.
        String open = "(" + PLAYER + (board ? "Le$a;" : "") + ")V";
        String query = "(" + (board ? "" : "Ljava/util/UUID;") + CONSUMER + ")V";
        int sites = 0;
        int mapChanges = 0;
        for (MethodNode method : node.methods) {
            if (board && method.name.equals("<clinit>")) {
                // One shared UUID -> filter state table, independent viewer owners.
                for (var insn : method.instructions) {
                    if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW && type.desc.equals("java/util/HashMap")) {
                        type.desc = "java/util/concurrent/ConcurrentHashMap";
                        mapChanges++;
                    } else if (insn instanceof MethodInsnNode call && call.owner.equals("java/util/HashMap")
                            && call.name.equals("<init>") && call.desc.equals("()V")) {
                        call.owner = "java/util/concurrent/ConcurrentHashMap";
                        mapChanges++;
                    }
                }
            }
            if (!method.name.equals("a") || !method.desc.equals(open) || (method.access & Opcodes.ACC_STATIC) == 0) continue;
            for (var insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && call.owner.equals("p") && call.name.equals("a") && call.desc.equals(query)) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                    method.instructions.insertBefore(call, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(OrdersAdapter.class),
                        "onViewer", "(" + CONSUMER + PLAYER + ")" + CONSUMER, false));
                    sites++;
                }
            }
        }
        if (sites != 1 || mapChanges != (board ? 2 : 0)) throw new IllegalStateException("Unexpected DonutOrders menu query");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
