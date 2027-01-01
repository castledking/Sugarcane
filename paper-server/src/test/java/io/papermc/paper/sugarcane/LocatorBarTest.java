package io.papermc.paper.sugarcane;

import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.waypoints.ServerWaypointManager;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.waypoints.WaypointTransmitter;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Normal
public class LocatorBarTest {
    private static ServerWaypointManager manager() {
        final ServerLevel level = mock(ServerLevel.class);
        final GameRules rules = mock(GameRules.class);
        when(level.getGameRules()).thenReturn(rules);
        when(rules.get(GameRules.LOCATOR_BAR)).thenReturn(true);
        return new ServerWaypointManager(level);
    }

    @Test
    public void distantDotsTakeTurnsEvenWhenTheViewerStops() {
        final ServerWaypointManager manager = manager();
        final WaypointTransmitter source = mock(WaypointTransmitter.class);
        final WaypointTransmitter.Connection[] dots = new WaypointTransmitter.Connection[100];
        for (int id = 0; id < dots.length; id++) {
            final ServerPlayer viewer = mock(ServerPlayer.class);
            when(viewer.getId()).thenReturn(id);
            manager.addPlayer(viewer);
            dots[id] = mock(WaypointTransmitter.EntityChunkConnection.class);
            when(source.makeWaypointConnectionWith(viewer)).thenReturn(Optional.of(dots[id]));
        }
        manager.trackWaypoint(source);
        manager.sugarcane$tickPlayers(1);
        for (int id = 0; id < dots.length; id++) {
            verify(dots[id]).connect();
            verify(dots[id], times(id % 2)).update();
        }
        manager.sugarcane$tickPlayers(2);
        for (final WaypointTransmitter.Connection dot : dots) {
            verify(dot).update();
        }
    }

    @Test
    public void aHiddenDotCanReturnWithoutMoreMovement() {
        final ServerWaypointManager manager = manager();
        final ServerPlayer viewer = mock(ServerPlayer.class);
        final WaypointTransmitter source = mock(WaypointTransmitter.class);
        final WaypointTransmitter.Connection visible = mock(WaypointTransmitter.Connection.class);
        final WaypointTransmitter.Connection restored = mock(WaypointTransmitter.Connection.class);
        when(source.makeWaypointConnectionWith(viewer))
            .thenReturn(Optional.of(visible))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(restored));
        manager.addPlayer(viewer);
        manager.trackWaypoint(source);
        when(visible.isBroken()).thenReturn(true);
        manager.sugarcane$tickPlayers(1);
        verify(visible).disconnect();
        verify(visible, never()).update();
        manager.sugarcane$tickPlayers(2);
        verify(restored).connect();
        manager.untrackWaypoint(source);
        manager.sugarcane$tickPlayers(3);
        verify(restored).disconnect();
        verify(restored, never()).update();
    }

    @Test
    public void ruleChangesAndDeparturesDoNotReviveOldDots() {
        final ServerWaypointManager manager = manager();
        final ServerPlayer viewer = mock(ServerPlayer.class);
        final WaypointTransmitter source = mock(WaypointTransmitter.class);
        final WaypointTransmitter.Connection first = mock(WaypointTransmitter.Connection.class);
        final WaypointTransmitter.Connection second = mock(WaypointTransmitter.Connection.class);
        when(source.makeWaypointConnectionWith(viewer)).thenReturn(Optional.of(first)).thenReturn(Optional.of(second));
        manager.addPlayer(viewer);
        manager.trackWaypoint(source);
        manager.updateWaypoint(source); // Non-player movement still updates immediately.
        verify(first).update();

        manager.locatorBarEnabled = false;
        manager.breakAllConnections();
        manager.sugarcane$tickPlayers(1);
        verify(first).disconnect();
        verify(second, never()).connect();
        manager.locatorBarEnabled = true;
        manager.sugarcane$tickPlayers(2);
        verify(second).connect();

        manager.removePlayer(viewer);
        manager.sugarcane$tickPlayers(3);
        verify(second).disconnect();
        verify(second, never()).update();
        verify(source, times(2)).makeWaypointConnectionWith(viewer);
    }
}
