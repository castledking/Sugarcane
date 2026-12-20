package io.papermc.paper.sugarcane;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.world.item.ItemStack;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

@Normal
public class CraftItemStackMirrorTest {
    @Test
    public void bothPluginDescriptorsShareTheOriginalHandle() throws Throwable {
        // The JVM includes the return type when linking plugin calls.
        final var lookup = MethodHandles.publicLookup();
        final var craft = lookup.findStatic(CraftItemStack.class, "asCraftMirror",
            MethodType.methodType(CraftItemStack.class, ItemStack.class));
        final var bukkit = lookup.findStatic(CraftItemStack.class, "asBukkitMirror",
            MethodType.methodType(org.bukkit.inventory.ItemStack.class, ItemStack.class));
        final ItemStack original = Mockito.mock(ItemStack.class);
        final CraftItemStack craftMirror = (CraftItemStack) craft.invokeExact(original);
        final org.bukkit.inventory.ItemStack bukkitMirror = (org.bukkit.inventory.ItemStack) bukkit.invokeExact(original);
        Assertions.assertSame(original, craftMirror.handle);
        Assertions.assertSame(original, ((CraftItemStack) bukkitMirror).handle);
        Mockito.when(original.isEmpty()).thenReturn(true);
        Assertions.assertNull(CraftItemStack.asCraftMirror(original).handle);
        Assertions.assertNull(CraftItemStack.asCraftMirror(null).handle);
    }
}
