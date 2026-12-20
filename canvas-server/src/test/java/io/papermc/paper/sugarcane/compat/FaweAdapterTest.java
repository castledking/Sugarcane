package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.NoSuchElementException;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class FaweAdapterTest {
    @Test
    void requiresPinnedBuildAndAdapterPath() {
        String pin = "f080c2426a4f45b25a6907483958c4fb90c00e8cc9a17e5d853be06d08c69bae";
        String blocks = "com/sk89q/worldedit/bukkit/adapter/impl/fawe/v26_4/PaperweightGetBlocks.class";
        PluginMeta fawe = mock(PluginMeta.class);
        PluginMeta other = mock(PluginMeta.class);
        when(fawe.getName()).thenReturn("FastAsyncWorldEdit");
        when(other.getName()).thenReturn("WorldEdit");
        FaweAdapter.review(other, pin);
        FaweAdapter.review(fawe, "0".repeat(64));
        assertFalse(FaweAdapter.applies(other, blocks));
        assertFalse(FaweAdapter.applies(fawe, blocks));
        FaweAdapter.review(fawe, pin);
        assertTrue(FaweAdapter.applies(fawe, blocks));
        assertFalse(FaweAdapter.applies(fawe, blocks.replace("v26_4", "v26_3")));
        assertFalse(FaweAdapter.applies(fawe, blocks.replace("Blocks", "Blocks_Copy")));
    }

    @Test
    void sectionCacheDoesNotShareLiveSections() {
        var live = mock(LevelChunkSection.class);
        var snapshot = mock(LevelChunkSection.class);
        when(live.copy()).thenReturn(snapshot);
        var output = new LevelChunkSection[] {live, live, live, live};
        FaweAdapter.copySections(new LevelChunkSection[] {null, live, null}, 1, output, 1, 2);
        assertArrayEquals(new LevelChunkSection[] {live, snapshot, null, live}, output);
        verify(live).copy();
    }

    @Test
    void callbacksOutsideAnOwnerWriteAreNotExecuted() {
        assertThrows(NoSuchElementException.class, () -> FaweAdapter.local(null, () -> fail()));
        assertThrows(NoSuchElementException.class, () -> FaweAdapter.finish(null, null, () -> fail(), null));
    }
}
