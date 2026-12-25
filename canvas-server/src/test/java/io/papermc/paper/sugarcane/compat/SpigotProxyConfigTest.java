package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class SpigotProxyConfigTest {
    @Test
    void independentFlagsAreDetachedFromTheServer() {
        String bungee = "settings.bungeecord";
        String velocity = "proxies.velocity.enabled";
        var first = SpigotProxyConfig.snapshot(bungee, true);
        assertTrue(first.getBoolean(bungee));
        assertFalse(first.contains(velocity));
        first.set(bungee, false);
        assertTrue(SpigotProxyConfig.snapshot(bungee, true).getBoolean(bungee));
        var second = SpigotProxyConfig.snapshot(velocity, false);
        assertFalse(second.getBoolean(velocity, true));
        assertFalse(second.contains(bungee));
        assertFalse(second.contains("proxies.velocity.secret"));
    }

    @Test
    void onlyTheReviewedLoaderAndPathsReachTheTransformer() {
        String pin = "728d009a4eefaf22b1fdf4bbbdb0fd2df5504480e5003eb4a61900ac923682e1";
        String path = "fr/xephi/authme/service/BukkitService.class";
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("AuthMe");
        byte[] untouched = {1};
        SpigotProxyConfig.review(meta, pin);
        assertSame(untouched, SpigotProxyConfig.adapt(meta, path, untouched));
        when(meta.isFoliaSupported()).thenReturn(true);
        SpigotProxyConfig.review(meta, "0".repeat(64));
        assertSame(untouched, SpigotProxyConfig.adapt(meta, path, untouched));
        SpigotProxyConfig.review(meta, pin);
        assertSame(untouched, SpigotProxyConfig.adapt(meta, "other/" + path, untouched));
        assertThrows(IllegalStateException.class, () -> SpigotProxyConfig.adapt(meta, path, unrelatedClass()));
    }

    @Test
    void onlyTheReviewedNotBountiesReadGetsTheTrackingRange() {
        String key = "world-settings.default.entity-tracking-range.players";
        assertEquals(96, SpigotProxyConfig.snapshot(key, 96).getInt(key, 48));
        String path = "me/jadenp/notbounties/features/ConfigOptions.class";
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("NotBounties");
        when(meta.isFoliaSupported()).thenReturn(true);
        byte[] reader = configReader(path, "reloadOptions", "(Lorg/bukkit/plugin/Plugin;)V", 1);
        SpigotProxyConfig.review(meta, "0".repeat(64));
        assertSame(reader, SpigotProxyConfig.adapt(meta, path, reader));
        SpigotProxyConfig.review(meta, "f93ae1c2802470d741277581c116fbc03b820f068a6a41c2a5cadf9e95e27759");
        assertSame(reader, SpigotProxyConfig.adapt(meta, "other/" + path, reader));
        assertEquals(List.of("io/papermc/paper/sugarcane/compat/SpigotProxyConfig.tracking"), calls(SpigotProxyConfig.adapt(meta, path, reader)));
        assertThrows(IllegalStateException.class, () -> SpigotProxyConfig.adapt(meta, path,
            configReader(path, "reloadOptions", "(Lorg/bukkit/plugin/Plugin;)V", 2)));
        assertThrows(IllegalStateException.class, () -> SpigotProxyConfig.adapt(meta, path, configReader(path, "other", "()V", 1)));
    }

    private static byte[] configReader(String path, String method, String desc, int reads) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, 1, path.replace(".class", ""), null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_STATIC, method, desc, null, null);
        for (int i = 0; i < reads; i++) {
            code.visitInsn(Opcodes.ACONST_NULL);
            code.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "org/bukkit/Server$Spigot", "getConfig",
                "()Lorg/bukkit/configuration/file/YamlConfiguration;", false);
            code.visitInsn(Opcodes.POP);
        }
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(1, 1);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static List<String> calls(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        List<String> found = new ArrayList<>();
        node.methods.forEach(m -> m.instructions.forEach(i -> {
            if (i instanceof MethodInsnNode call) found.add(call.owner + "." + call.name);
        }));
        return found;
    }

    private static byte[] unrelatedClass() {
        var writer = new org.objectweb.asm.ClassWriter(0);
        writer.visit(org.objectweb.asm.Opcodes.V17, 1, "Other", null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }
}
