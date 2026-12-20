package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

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

    private static byte[] unrelatedClass() {
        var writer = new org.objectweb.asm.ClassWriter(0);
        writer.visit(org.objectweb.asm.Opcodes.V17, 1, "Other", null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }
}
