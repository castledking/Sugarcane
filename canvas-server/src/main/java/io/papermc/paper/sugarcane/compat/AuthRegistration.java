package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** AuthMe 6.0.1-b2770 caches a missing account during the registration precheck. */
final class AuthRegistration {
    private static final String TARGET = "fr/xephi/authme/datasource/CacheDataSource";
    private static final String SAVE = "(Lfr/xephi/authme/data/auth/PlayerAuth;)Z";

    private AuthRegistration() {}

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(TARGET + ".class").equals(path) || !SpigotProxyConfig.reviewedAuthMe(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!TARGET.equals(node.name)) throw new IllegalStateException("Wrong AuthMe cache class");
        int calls = 0;
        for (var method : node.methods) {
            if (!method.name.equals("saveAuth") || !method.desc.equals(SAVE)) continue;
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                        && call.itf && call.owner.equals("com/google/common/cache/LoadingCache")
                        && call.name.equals("refresh") && call.desc.equals("(Ljava/lang/Object;)V")) {
                    // The existing successful insert branch already supplies the normalized key.
                    // Async refresh can still return the cached miss to the login worker. Eviction
                    // makes the next lookup load the committed account through AuthMe's own loader.
                    call.name = "invalidate";
                    calls++;
                }
            }
        }
        if (calls != 1) throw new IllegalStateException("Expected one AuthMe registration cache refresh, found " + calls);
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
