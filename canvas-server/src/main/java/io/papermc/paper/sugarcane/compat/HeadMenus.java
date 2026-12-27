package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HeadDatabase 4.24.0 looks for getScheduler only among the methods CraftPlayer itself declares, never finds it and
 * falls back to the Bukkit scheduler, so none of its menus open. Its helper already receives the owning player.
 */
public final class HeadMenus {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    static final String PIN = "518468b99bb9eec2e9b2d61b67ccb02e9459f152ca4a26fde37b0fa903628ba2";
    static final String OWNER = "me/arcaniax/hdb/util/SchedulerUtil";
    static final String METHOD = "runTaskForPlayer";
    static final String DESC = "(Lorg/bukkit/plugin/Plugin;Lorg/bukkit/entity/Player;Ljava/lang/Runnable;)V";
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private HeadMenus() {}

    static void inspect(PluginMeta meta, JarFile file) {
        if (!"HeadDatabase".equals(meta.getName())) return;
        try {
            review(meta, LegacyProfiles.fingerprint(file));
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Cannot verify {} for its player tasks", meta.getName(), ex);
        }
    }

    static void review(PluginMeta meta, String fingerprint) {
        if ("HeadDatabase".equals(meta.getName()) && meta.isFoliaSupported() && PIN.equals(fingerprint)) ENABLED.add(meta);
    }

    /** A player who left needs no menu, so a retired scheduler drops the task. */
    public static void run(Plugin plugin, Player player, Runnable task) {
        player.getScheduler().run(plugin, scheduled -> task.run(), null);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(OWNER + ".class").equals(path) || !ENABLED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        ClassReader reader = new ClassReader(bytes);
        reader.accept(node, 0);
        MethodNode target = null;
        for (MethodNode method : node.methods) {
            if (METHOD.equals(method.name) && DESC.equals(method.desc) && (method.access & Opcodes.ACC_STATIC) != 0) target = method;
        }
        if (!OWNER.equals(node.name) || target == null) throw new IllegalStateException("Unexpected player task helper in " + path);
        target.instructions.clear();
        target.tryCatchBlocks.clear();
        target.localVariables = null;
        for (int argument = 0; argument < 3; argument++) target.instructions.add(new VarInsnNode(Opcodes.ALOAD, argument));
        target.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(HeadMenus.class), "run", DESC, false));
        target.instructions.add(new InsnNode(Opcodes.RETURN));
        target.maxStack = target.maxLocals = 3;
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        LOGGER.info("Running player tasks of {} on the thread that owns the player", meta.getDisplayName());
        return writer.toByteArray();
    }
}
