package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.LoggerFactory;

/** LifeStealZ 2.21.1 closes each SQLite checkout, even when another region is using the same handle. */
final class LifeStealStorage {
    static final String PIN = "b484c2d6f448ae900f8f4bacbd064f2cf5b6617c3e39a145c601de3c3d06f130";
    static final String POOL = "com/zetaplugins/lifestealz/storage/connectionPool/SQLiteConnectionPool";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private LifeStealStorage() {}

    static void review(PluginMeta meta, String fingerprint) {
        if (PIN.equals(fingerprint) && "LifeStealZ".equals(meta.getName()) && "2.21.1".equals(meta.getVersion())
                && !meta.isFoliaSupported()) REVIEWED.add(meta);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(POOL + ".class").equals(path) || !REVIEWED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!POOL.equals(node.name) || node.fields.stream().noneMatch(field -> field.name.equals("connectionUrl")
                && field.desc.equals("Ljava/lang/String;") && (field.access & (Opcodes.ACC_FINAL | Opcodes.ACC_STATIC)) == Opcodes.ACC_FINAL)) {
            throw new IllegalStateException("Unexpected LifeStealZ SQLite connection URL");
        }
        var getter = node.methods.stream().filter(method -> method.name.equals("getConnection")
                && method.desc.equals("()Ljava/sql/Connection;") && method.access == (Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNCHRONIZED))
            .findFirst().orElseThrow(() -> new IllegalStateException("Unexpected LifeStealZ SQLite checkout"));

        // SQLStorage and SQLiteStorage use try-with-resources. Give each call an independent handle.
        // The original shutdown method only closes the cached field, which remains null.
        getter.access &= ~Opcodes.ACC_SYNCHRONIZED;
        getter.instructions.clear();
        getter.tryCatchBlocks.clear();
        getter.localVariables.clear();
        getter.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        getter.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, POOL, "connectionUrl", "Ljava/lang/String;"));
        getter.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/sql/DriverManager",
            "getConnection", "(Ljava/lang/String;)Ljava/sql/Connection;", false));
        getter.instructions.add(new InsnNode(Opcodes.ARETURN));
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        LoggerFactory.getLogger("SugarcaneLegacy").info("Isolating LifeStealZ 2.21.1 SQLite connections per operation");
        return writer.toByteArray();
    }
}
