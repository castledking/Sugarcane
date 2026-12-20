package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Replace Skript's single repeating inventory flusher with per-player, one-tick updates. */
public final class SkriptInventory {
    private static final String UTILS = "ch/njol/skript/bukkitutil/PlayerUtils";
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private SkriptInventory() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("28f889bb3982985020a20dc9efe6c68a949379b7ccbbb94ff6dca70368ea8395".equals(fingerprint) // 2.16.2
                || "4db8bbaa9a60a8db486ec695f42a65d0aff6c786129779b7da33ba6ddb42b136".equals(fingerprint)) { // 2.17.2
            ENABLED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return (UTILS + ".class").equals(path) && ENABLED.contains(meta);
    }

    public static void refresh(Set<Player> pending, Player player, Class<?> source) {
        if (player == null || !pending.add(player)) return;
        try {
            JavaPlugin plugin = JavaPlugin.getProvidingPlugin(source);
            Runnable remove = () -> pending.remove(player);
            if (!plugin.isEnabled() || !player.getScheduler().execute(plugin, () -> {
                remove.run();
                if (player.isOnline() && plugin.isEnabled()) player.updateInventory();
            }, remove, 1L)) remove.run();
        } catch (RuntimeException | Error ex) {
            pending.remove(player);
            throw ex;
        }
    }

    static byte[] adapt(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        if (!UTILS.equals(reader.getClassName())) throw new IllegalStateException("Unexpected Skript class");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, desc, signature, exceptions);
                if (name.equals("<clinit>") && desc.equals("()V")) {
                    // The original initializer only creates the set and starts a repeating Bukkit task.
                    method.visitCode();
                    method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/concurrent/ConcurrentHashMap", "newKeySet",
                        "()Ljava/util/concurrent/ConcurrentHashMap$KeySetView;", false);
                    method.visitFieldInsn(Opcodes.PUTSTATIC, UTILS, "inventoryUpdateList", "Ljava/util/Set;");
                } else if (name.equals("updateInventory") && desc.equals("(Lorg/bukkit/entity/Player;)V")) {
                    method.visitCode();
                    method.visitFieldInsn(Opcodes.GETSTATIC, UTILS, "inventoryUpdateList", "Ljava/util/Set;");
                    method.visitVarInsn(Opcodes.ALOAD, 0);
                    method.visitLdcInsn(Type.getObjectType(UTILS));
                    method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(SkriptInventory.class), "refresh",
                        "(Ljava/util/Set;Lorg/bukkit/entity/Player;Ljava/lang/Class;)V", false);
                } else {
                    return method;
                }
                sites++;
                method.visitInsn(Opcodes.RETURN);
                method.visitMaxs(0, 0);
                method.visitEnd();
                return null;
            }

            @Override
            public void visitEnd() {
                if (sites != 2) throw new IllegalStateException("Unexpected Skript inventory methods: " + sites);
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
