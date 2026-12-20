package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class DeluxeAdapterTest {
    @Test
    void requiresTheReviewedMenuAndBuild() {
        var meta = mock(PluginMeta.class);
        var other = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("DeluxeMenus");
        when(other.getName()).thenReturn("Other");
        String pin = "3533de2484f77ba23db05f4ff3a53b227cc916ec8f2be36dc0045a3266d067b9";
        String base = "com/extendedclip/deluxemenus/";
        DeluxeAdapter.review(meta, "0".repeat(64));
        DeluxeAdapter.review(other, pin);
        assertFalse(DeluxeAdapter.applies(meta, base + "menu/Menu.class"));
        assertFalse(DeluxeAdapter.applies(other, base + "menu/Menu.class"));
        DeluxeAdapter.review(meta, pin);
        assertTrue(DeluxeAdapter.applies(meta, base + "menu/Menu.class"));
        assertTrue(DeluxeAdapter.applies(meta, base + "menu/MenuHolder.class"));
        assertTrue(DeluxeAdapter.applies(meta, base + "nbt/NbtProvider.class"));
        assertFalse(DeluxeAdapter.applies(meta, base + "menu/MenuItem.class"));
    }

    @Test
    void requiresViewerAndLiveSession() {
        var viewer = mock(Player.class);
        var other = mock(Player.class);
        try (var api = mockStatic(Bukkit.class)) {
            assertThrows(UnsupportedOperationException.class, () -> DeluxeAdapter.requireViewer(viewer, null));
            api.when(() -> Bukkit.isOwnedByCurrentRegion(viewer)).thenReturn(true);
            DeluxeAdapter.requireViewer(viewer, null);
            DeluxeAdapter.requireViewer(viewer, viewer);
            assertThrows(UnsupportedOperationException.class, () -> DeluxeAdapter.requireViewer(viewer, other));
            api.when(Bukkit::isStopping).thenReturn(true);
            assertThrows(UnsupportedOperationException.class, () -> DeluxeAdapter.requireViewer(viewer, null));
        }
        assertThrows(UnsupportedOperationException.class, () -> DeluxeAdapter.render(null, null, () -> fail(), viewer));
    }
}
