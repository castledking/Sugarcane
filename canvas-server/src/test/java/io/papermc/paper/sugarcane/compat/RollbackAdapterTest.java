package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class RollbackAdapterTest {
    @Test
    void reviewRequiresExactArchiveAndCallSite() {
        PluginMeta plugin = mock(PluginMeta.class);
        when(plugin.getName()).thenReturn("InventoryRollbackPlus");
        String pin = "58dbab0962c48730241fe7bd2d235a296cc41fa0fdb99f0249cb1fe1d0f7bc85";
        String path = "me/danjono/inventoryrollback/listeners/ClickGUI";
        String version = "com/nuclyon/technicallycoded/inventoryrollback/bukkitversion/MCVersion.class";
        RollbackAdapter.review(plugin, "0".repeat(64));
        assertFalse(RollbackAdapter.applies(plugin, version));
        assertFalse(RollbackAdapter.applies(plugin, path + "$2.class"));
        RollbackAdapter.review(plugin, pin);
        assertTrue(RollbackAdapter.applies(plugin, version));
        assertFalse(RollbackAdapter.applies(plugin, "another/" + version));
        assertTrue(RollbackAdapter.applies(plugin, path + "$2.class"));
        assertTrue(RollbackAdapter.applies(plugin, path + "$6.class"));
        assertFalse(RollbackAdapter.applies(plugin, path + "$7.class"));
        assertFalse(RollbackAdapter.applies(plugin, "another/" + path + ".class"));
        PluginMeta other = mock(PluginMeta.class);
        when(other.getName()).thenReturn("Other");
        RollbackAdapter.review(other, pin);
        assertFalse(RollbackAdapter.applies(other, path + ".class"));
    }

    @Test
    void onlyTestedPatchVersionUsesTheExistingAdapter() {
        assertEquals("26.4", RollbackAdapter.lookupVersion("26.4.1"));
        for (String other : List.of("26.4", "26.4.10", "26.4.1-pre1", "26.5", "1.21.11")) {
            assertEquals(other, RollbackAdapter.lookupVersion(other));
        }
        assertNull(RollbackAdapter.lookupVersion(null));
    }

    @Test
    void onlyAnOpenOwnerPreviewCanBeChanged() {
        Player player = mock(Player.class);
        Inventory menu = mock(Inventory.class);
        ItemStack[] items = new ItemStack[41];
        items[0] = mock(ItemStack.class);
        items[9] = mock(ItemStack.class);
        items[39] = mock(ItemStack.class);
        items[40] = mock(ItemStack.class);
        try (var server = mockStatic(Bukkit.class)) {
            assertThrows(IllegalStateException.class, () -> RollbackAdapter.preview(player, menu, items, null));
            verifyNoInteractions(menu);
            server.when(() -> Bukkit.isOwnedByCurrentRegion(player)).thenReturn(true);
            RollbackAdapter.preview(player, menu, items, null);
            verify(menu, never()).setItem(anyInt(), any());
            when(menu.getViewers()).thenReturn(List.of(player));
            RollbackAdapter.preview(player, menu, items, null);
            verify(menu).setItem(27, items[0]);
            verify(menu).setItem(0, items[9]);
            verify(menu).setItem(44, items[39]);
            verify(menu).setItem(43, items[40]);
            verify(menu, times(4)).setItem(anyInt(), any());
        }
    }
}
