package io.papermc.paper.sugarcane.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.world.WorldEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
public class WorldRoutingTest {
    private final Plugin provider = mock(Plugin.class);
    private final Plugin target = mock(Plugin.class);
    private final WorldEvent load = mock(WorldEvent.class);

    @BeforeEach
    void setup() {
        when(provider.getName()).thenReturn("Router");
        when(provider.isEnabled()).thenReturn(true);
        when(target.getName()).thenReturn("Target");
        when(target.isEnabled()).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("Lobby_End");
        when(load.getWorld()).thenReturn(world);
        WorldRouting.open(provider);
    }

    @AfterEach
    void teardown() {
        WorldRouting.close(provider);
    }

    private Runnable change(String pattern, boolean blacklist) {
        return WorldRouting.prepare(provider, Map.of("target", List.of(pattern)), blacklist, true, false);
    }

    @Test
    void snapshotSurvivesAConcurrentRuleChangeAndDetach() throws InterruptedException {
        assertNull(WorldRouting.current());
        var entries = new ArrayList<>(List.of("LoBBy*"));
        var apply = WorldRouting.prepare(provider, Map.of("Target", entries), true, false, false);
        entries.clear();
        apply.run();
        WorldRouting snapshot = WorldRouting.current();
        assertTrue(snapshot.blocks(target, load));
        assertFalse(snapshot.blocks(provider, load));
        Thread.startVirtualThread(change("*_end", false)).join();
        assertFalse(WorldRouting.current().blocks(target, load));
        assertTrue(snapshot.blocks(target, load));
        WorldRouting.close(target);
        assertNotNull(WorldRouting.current());
        WorldRouting.close(provider);
        assertNull(WorldRouting.current());
    }

    @Test
    void wrongProviderStaleCommitAndReenableFailClosed() {
        assertThrows(IllegalStateException.class, () -> WorldRouting.prepare(target, Map.of(), true, false, false));
        Runnable stale = change("*", true);
        change("elsewhere", true).run();
        assertThrows(IllegalStateException.class, stale::run);
        assertFalse(WorldRouting.current().blocks(target, load));
        Runnable late = change("*", true);
        WorldRouting.close(provider);
        WorldRouting.open(provider);
        assertThrows(IllegalStateException.class, late::run);
        assertNull(WorldRouting.current());
    }

    @Test
    void asyncEventNeverResolvesPlayerAndUnknownUsesOwnPolicy() {
        PlayerEvent async = mock(PlayerEvent.class);
        when(async.isAsynchronous()).thenReturn(true);
        Event unknown = mock(Event.class);
        change("lobby_end", true).run();
        WorldRouting routing = WorldRouting.current();
        assertTrue(routing.blocks(target, load));
        assertTrue(routing.blocks(target, async));
        assertFalse(routing.blocks(target, unknown));
        verify(async, never()).getPlayer();
        WorldRouting.prepare(provider, Map.of("target", List.of("*")), false, false, true).run();
        assertFalse(WorldRouting.current().blocks(target, async));
        assertTrue(WorldRouting.current().blocks(target, unknown));
        assertFalse(WorldRouting.current().blocks(target, load));
        verify(async, never()).getPlayer();
    }

    @Test
    void unknownPolicyCannotAuthorizeAnOffOwnerEntityRead() {
        Player player = mock(Player.class);
        PlayerEvent event = mock(PlayerEvent.class);
        when(event.getPlayer()).thenReturn(player);
        change("*", true).run();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(player)).thenReturn(false);
            assertThrows(IllegalStateException.class, () -> WorldRouting.current().blocks(target, event));
        }
        verify(player, never()).getWorld();
    }

    @Test
    void malformedOrSelfTargetedTablesDoNotReplaceLastGoodState() {
        change("lobby_end", true).run();
        WorldRouting prior = WorldRouting.current();
        for (String invalid : List.of("**", "a*b", "*end*", " ")) {
            assertThrows(IllegalArgumentException.class, () -> change(invalid, true));
        }
        assertThrows(IllegalArgumentException.class, () ->
                WorldRouting.prepare(provider, Map.of("RoUtEr", List.of("*")), true, false, false));
        assertSame(prior, WorldRouting.current());
    }
}
