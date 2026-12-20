package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.entity.Player;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class OrdersAdapterTest {
    @Test
    void commonClassNamesDoNotMatchOtherPluginsOrBuilds() {
        PluginMeta orders = mock(PluginMeta.class);
        when(orders.getName()).thenReturn("DonutOrders");
        PluginMeta other = mock(PluginMeta.class);
        when(other.getName()).thenReturn("Other");
        String pin = "39a3c9f7c4dad17d24052bd5ff9cb38b6bfba696b23b030bb635e1dd82872a42";
        OrdersAdapter.review(other, pin);
        OrdersAdapter.review(orders, "0".repeat(64));
        assertFalse(OrdersAdapter.applies(other, "e.class"));
        assertFalse(OrdersAdapter.applies(orders, "e.class"));
        OrdersAdapter.review(orders, pin);
        assertTrue(OrdersAdapter.applies(orders, "e.class"));
        assertTrue(OrdersAdapter.applies(orders, "j.class"));
        assertFalse(OrdersAdapter.applies(orders, "lib/e.class"));
        assertFalse(OrdersAdapter.applies(orders, "g.class"));
        assertFalse(OrdersAdapter.applies(orders, "p.class"));
        assertFalse(OrdersAdapter.applies(orders, "q.class"));
    }

    @Test
    void noImplicitViewerAccessWithoutPluginSession() {
        Player viewer = mock(Player.class);
        assertThrows(UnsupportedOperationException.class, () -> OrdersAdapter.onViewer(rows -> fail(), viewer));
        verifyNoInteractions(viewer);
    }
}
