package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.plugin.Plugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** ChatColor2 1.14.2 interprets 26.4.1 as 4.1 when deciding whether RGB is available. */
final class ChatColorAdapter {
    private static final String TARGET = "com/sulphate/chatcolor2/utils/CompatabilityUtils";
    private static final String UTILS = "com/sulphate/chatcolor2/utils/GeneralUtils";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private ChatColorAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("ChatColor2".equals(meta.getName()) && !meta.isFoliaSupported() && "1.14.2".equals(meta.getVersion())
                && "249db8eff268d41072608412e4e190a3a362596b8d1978815f1a6f0171c69c10".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    // Its YAML store attempts to create individual player files before creating their parent.
    static void prepareData(Plugin plugin) {
        if (!REVIEWED.contains(plugin.getPluginMeta())) return;
        File players = new File(plugin.getDataFolder(), "players");
        if (!players.isDirectory() && !players.mkdir() && !players.isDirectory()) {
            plugin.getLogger().warning("Cannot create the player data directory " + players);
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean names = (UTILS + ".class").equals(path);
        if ((!names && !(TARGET + ".class").equals(path)) || !REVIEWED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!(names ? UTILS : TARGET).equals(node.name)) throw new IllegalStateException("Unexpected ChatColor2 compatibility class");
        int changes = 0;
        for (var method : node.methods) {
            if (names) {
                if (!method.name.equals("getColorName") || !method.desc.equals("(Ljava/lang/String;Z)Ljava/lang/String;")) continue;
                for (var insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                            && call.owner.equals("java/util/Map") && call.name.equals("get")
                            && call.desc.equals("(Ljava/lang/Object;)Ljava/lang/Object;")) {
                        // Only the 16 named colors are in the map. Use the RGB code itself as the fallback.
                        method.instructions.insertBefore(call, new InsnNode(Opcodes.DUP));
                        call.name = "getOrDefault";
                        call.desc = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
                        changes++;
                    }
                }
                continue;
            }
            if (!method.name.equals("init") || !method.desc.equals("()V")) continue;
            for (var insn : method.instructions) {
                if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTSTATIC
                        && TARGET.equals(field.owner) && field.name.equals("isHexLegacy") && field.desc.equals("Z")) {
                    // Preserve the version string and the independent legacy material detection.
                    method.instructions.insertBefore(field, new InsnNode(Opcodes.POP));
                    method.instructions.insertBefore(field, new InsnNode(Opcodes.ICONST_0));
                    changes++;
                }
            }
        }
        if (changes != 1) throw new IllegalStateException("Missing or ambiguous ChatColor2 hook in " + path);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
