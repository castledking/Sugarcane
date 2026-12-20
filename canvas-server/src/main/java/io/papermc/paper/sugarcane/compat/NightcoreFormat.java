package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.LoggerFactory;

/** Isolate the mutable DecimalFormat scratch space in the reviewed Paper plugin. */
public final class NightcoreFormat {
    static final String PIN = "edc8e5ad677f6208412859b5099ea4a0995b73ed9221743f954cc2ea266ee592";
    static final String TARGET = "su/nightexpress/nightcore/util/wrapper/UniFormatter";
    private static final String DECIMAL = "java/text/DecimalFormat";

    private NightcoreFormat() {}

    public static byte[] adapt(JarFile file, PluginMeta meta, String path, byte[] bytes) {
        if (!(TARGET + ".class").equals(path) || !LegacyProfiles.nightcoreFormat()
                || !meta.isFoliaSupported() || !"nightcore".equals(meta.getName()) || !"2.15.1".equals(meta.getVersion())) {
            return bytes;
        }
        try {
            if (!PIN.equals(LegacyProfiles.fingerprint(file))) {
                LoggerFactory.getLogger("SugarcaneLegacy").warn("Skipped nightcore formatter adapter. Jar fingerprint mismatch.");
                return bytes;
            }
        } catch (IOException | SecurityException ex) {
            LoggerFactory.getLogger("SugarcaneLegacy").warn("Cannot verify nightcore formatter", ex);
            return bytes;
        }
        byte[] patched = isolate(bytes);
        LoggerFactory.getLogger("SugarcaneLegacy").info("Isolated nightcore 2.15.1 decimal formatter");
        return patched;
    }

    static byte[] isolate(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!TARGET.equals(node.name)) throw new IllegalStateException("Unexpected nightcore class");
        int sites = 0;
        for (var method : node.methods) {
            if (!method.name.equals("format") || !method.desc.equals("(D)Ljava/lang/String;")) continue;
            for (var insn : method.instructions.toArray()) {
                if (!(insn instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD
                        || !TARGET.equals(field.owner) || !"formatter".equals(field.name)
                        || !"Ljava/text/DecimalFormat;".equals(field.desc)) continue;
                // Clone the configured template. No lock, shared digit buffer or retained plugin thread-local.
                var copy = new InsnList();
                copy.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, DECIMAL, "clone", "()Ljava/lang/Object;", false));
                copy.add(new TypeInsnNode(Opcodes.CHECKCAST, DECIMAL));
                method.instructions.insert(field, copy);
                sites++;
            }
        }
        if (sites != 1) throw new IllegalStateException("Unexpected nightcore formatter shape");
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
