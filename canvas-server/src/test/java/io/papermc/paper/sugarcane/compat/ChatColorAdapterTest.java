package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class ChatColorAdapterTest {
    @Test
    void onlyTheReviewedLegacyBuildGetsAPlayerDirectory(@TempDir Path root) throws Exception {
        var plugin = mock(Plugin.class);
        var meta = mock(PluginMeta.class);
        when(plugin.getPluginMeta()).thenReturn(meta);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(meta.getName()).thenReturn("ChatColor2");
        when(meta.getVersion()).thenReturn("1.14.2");
        String pin = "249db8eff268d41072608412e4e190a3a362596b8d1978815f1a6f0171c69c10";
        ChatColorAdapter.review(meta, "f".repeat(64));
        ChatColorAdapter.prepareData(plugin);
        assertFalse(Files.exists(root.resolve("players")));
        when(meta.isFoliaSupported()).thenReturn(true);
        ChatColorAdapter.review(meta, pin);
        ChatColorAdapter.prepareData(plugin);
        assertFalse(Files.exists(root.resolve("players")));
        when(meta.isFoliaSupported()).thenReturn(false);
        ChatColorAdapter.review(meta, pin);
        ChatColorAdapter.prepareData(plugin);
        Path file = Files.writeString(root.resolve("players/test.yml"), "saved");
        ChatColorAdapter.prepareData(plugin);
        assertEquals("saved", Files.readString(file));
    }
}
