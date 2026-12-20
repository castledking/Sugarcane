package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class DecentViewersTest {
    private static final String PIN = "a764e6a72428674311afa1712c2a6668ebe11917713948850d804bc7b6687593";
    private static final String BASE = "eu/decentsoftware/holograms/";

    private static PluginMeta descriptor() {
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("DecentHolograms");
        when(meta.getVersion()).thenReturn("2.10.1");
        when(meta.getMainClass()).thenReturn("eu.decentsoftware.holograms.plugin.DecentHologramsPlugin");
        return meta;
    }

    @Test
    void reviewIsSpecificToOneLoaderAndOneLegacyBuild() {
        var meta = descriptor();
        DecentViewers.review(meta, "0".repeat(64));
        assertFalse(DecentViewers.enabled(meta));
        when(meta.isFoliaSupported()).thenReturn(true);
        DecentViewers.review(meta, PIN);
        assertFalse(DecentViewers.enabled(meta));
        when(meta.isFoliaSupported()).thenReturn(false);
        DecentViewers.review(meta, PIN);
        assertTrue(DecentViewers.enabled(meta));
        byte[] untouched = {1};
        assertSame(untouched, DecentViewers.adapt(descriptor(), BASE + "api/listeners/PlayerListener.class", untouched));
        assertSame(untouched, DecentViewers.adapt(meta, BASE + "api/Other.class", untouched));
    }

    @Test
    void changedClassShapesFailBeforeLoading() {
        var meta = descriptor();
        DecentViewers.review(meta, PIN);
        for (var target : List.of("api/listeners/PlayerListener", "event/HologramClickEvent", "api/holograms/HologramLine",
                "api/utils/reflect/Version", "nms/NmsPacketListenerService", "api/holograms/HologramManager")) {
            var writer = new ClassWriter(0);
            writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, BASE + target, null, "java/lang/Object", null);
            writer.visitEnd();
            assertThrows(IllegalStateException.class,
                () -> DecentViewers.adapt(meta, BASE + target + ".class", writer.toByteArray()));
        }
    }

    @Test
    void refuseMixedAudiencesAndUnframedWork() {
        var local = mock(Player.class);
        var remote = mock(Player.class);
        try (var platform = mockStatic(Bukkit.class)) {
            platform.when(() -> Bukkit.isOwnedByCurrentRegion(local)).thenReturn(true);
            var one = List.of(local);
            assertSame(one, DecentViewers.requireLocalViewers(one));
            assertThrows(UnsupportedOperationException.class, () -> DecentViewers.requireLocalViewers(List.of(local, remote)));
            assertThrows(UnsupportedOperationException.class, () -> DecentViewers.defer(remote, () -> fail("unexpected delivery")));
            verifyNoInteractions(local, remote);
        }
    }
}
