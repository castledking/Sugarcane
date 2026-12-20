package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class BetterRtpAdapterTest {
    private static final String PIN = "8323e439394c4f6d086fd00feeef42d135d2c401ac2c7bb7ddaa0449a981c22a";
    private static final String ROOT = "me/SuperRonanCraft/BetterRTP/player/";

    @Test
    void onlyReviewedClassesOfThisInstallation() {
        PluginMeta meta = mock(PluginMeta.class);
        PluginMeta other = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("BetterRTP");
        when(other.getName()).thenReturn("DifferentPlugin");
        String path = ROOT + "rtp/RTPPlayer.class";
        BetterRtpAdapter.review(other, PIN);
        BetterRtpAdapter.review(meta, "0".repeat(64));
        assertFalse(BetterRtpAdapter.applies(meta, path));
        assertFalse(BetterRtpAdapter.applies(other, path));
        BetterRtpAdapter.review(meta, PIN);
        for (String target : List.of("PlayerInfo", "rtp/RTPPlayer", "rtp/RTPTeleport", "rtp/RTPTeleport$1")) {
            assertTrue(BetterRtpAdapter.applies(meta, ROOT + target + ".class"));
        }
        assertFalse(BetterRtpAdapter.applies(meta, ROOT + "rtp/RTPTeleport$1$1.class"));
        assertFalse(BetterRtpAdapter.applies(other, path));
    }

    @Test
    void negativeCoordinateAndDeferredCompletion() {
        World world = mock(World.class);
        Location location = mock(Location.class);
        when(location.getWorld()).thenReturn(world);
        when(location.getBlockX()).thenReturn(-17);
        when(location.getBlockZ()).thenReturn(31);
        CompletableFuture<Chunk> load = new CompletableFuture<>();
        when(world.getChunkAtAsync(-2, 1, true)).thenReturn(load);
        CompletableFuture<Chunk> result = BetterRtpAdapter.load(location, true);
        assertFalse(result.isDone());
        load.complete(null);
        assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, result::join).getCause());
        verify(world).getChunkAtAsync(-2, 1, true);
        verifyNoMoreInteractions(world);
    }

    @Test
    void noForeignCallbackWithoutSession() {
        assertThrows(UnsupportedOperationException.class, () ->
            BetterRtpAdapter.afterTeleport(CompletableFuture.completedFuture(true), () -> fail("foreign success"), null, null));
    }
}
