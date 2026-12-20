package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** A registered but disabled WorldEdit provider cannot supply the optional selection API. */
final class PortalsHook {
    private static final String PORTALS = "org/mvplugins/multiverse/portals/MultiversePortals";
    static final String LISTENER = PORTALS + "$WorldEditPluginListener";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private PortalsHook() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("Multiverse-Portals".equals(meta.getName())
                && "e832860a63918a557469932ac54a8d81f745c5bafd383f515a8e5c02c5543a29".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(LISTENER + ".class").equals(path) || !REVIEWED.contains(meta)) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!LISTENER.equals(node.name)) throw new IllegalStateException("Unexpected Multiverse-Portals listener");
        int sites = 0;
        for (var method : node.methods) {
            if (!"<init>".equals(method.name) || !("(L" + PORTALS + ";)V").equals(method.desc)) continue;
            for (var insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                        && call.owner.equals("org/bukkit/plugin/PluginManager") && call.name.equals("getPlugin")
                        && call.desc.equals("(Ljava/lang/String;)Lorg/bukkit/plugin/Plugin;")
                        && call.getPrevious() instanceof LdcInsnNode key && "WorldEdit".equals(key.cst)
                        && call.getNext() instanceof JumpInsnNode branch && branch.getOpcode() == Opcodes.IFNULL) {
                    // Same stack depth. Leave later plugin enable/disable events and other lookups alone.
                    call.name = "isPluginEnabled";
                    call.desc = "(Ljava/lang/String;)Z";
                    branch.setOpcode(Opcodes.IFEQ);
                    sites++;
                }
            }
        }
        if (sites != 1) throw new IllegalStateException("Unexpected Multiverse-Portals WorldEdit lookup count: " + sites);
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
