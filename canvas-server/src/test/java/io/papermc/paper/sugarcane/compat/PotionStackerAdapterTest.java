package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.UseCooldownComponent;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class PotionStackerAdapterTest {
    private static final String TARGET = "com/secret/potionstacker/PotionStacker";
    private static final String PIN = "ec52147b84b958cb07b59566721d60b48824628629f41a803b777cf9cea23d7e";

    @Test
    void onlyThePinnedDescriptorTransformsAndMissingHooksFailClosed() {
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("PotionStacker");
        when(meta.getVersion()).thenReturn("1.0.0");
        when(meta.getMainClass()).thenReturn(TARGET.replace('/', '.'));
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        writer.visitEnd();
        byte[] empty = writer.toByteArray();
        PotionStackerAdapter.review(meta, "f".repeat(64));
        assertSame(empty, PotionStackerAdapter.adapt(meta, TARGET + ".class", empty));
        when(meta.isFoliaSupported()).thenReturn(true);
        PotionStackerAdapter.review(meta, PIN);
        assertSame(empty, PotionStackerAdapter.adapt(meta, TARGET + ".class", empty));
        when(meta.isFoliaSupported()).thenReturn(false);
        when(meta.getVersion()).thenReturn("1.0.1");
        PotionStackerAdapter.review(meta, PIN);
        assertSame(empty, PotionStackerAdapter.adapt(meta, TARGET + ".class", empty));
        when(meta.getVersion()).thenReturn("1.0.0");
        PotionStackerAdapter.review(meta, PIN);
        assertSame(empty, PotionStackerAdapter.adapt(meta, "Other.class", empty));
        assertThrows(IllegalStateException.class, () -> PotionStackerAdapter.adapt(meta, TARGET + ".class", empty));
    }

    @Test
    void normalPotionsHaveOneSecondOfNativeCooldown() {
        ItemMeta meta = mock(ItemMeta.class);
        UseCooldownComponent cooldown = mock(UseCooldownComponent.class);
        when(meta.getUseCooldown()).thenReturn(cooldown);
        PotionStackerAdapter.normalize(meta, 16);
        verify(meta).setMaxStackSize(16);
        verify(cooldown).setCooldownSeconds(1.0F);
        verify(meta).setUseCooldown(cooldown);
    }

    @Test
    void customCooldownIsPreserved() {
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasUseCooldown()).thenReturn(true);
        PotionStackerAdapter.normalize(meta, 16);
        verify(meta).setMaxStackSize(16);
        verify(meta, never()).getUseCooldown();
        verify(meta, never()).setUseCooldown(any());
    }
}
