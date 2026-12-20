package io.papermc.paper.sugarcane.compat;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class TeamsAdapterTest {
    @Test
    void onlyTheExplicitNativeBuildIsEligible() {
        var meta = mock(PluginDescriptionFile.class);
        when(meta.getName()).thenReturn("BetterTeams");
        when(meta.getVersion()).thenReturn("5.1.9");
        assertFalse(TeamsAdapter.requested(meta, "reviewed"));
        when(meta.isFoliaSupported()).thenReturn(true);
        assertTrue(TeamsAdapter.requested(meta, "reviewed"));
        // Drop-in admission requests the same exact build with no local setting.
        assertTrue(TeamsAdapter.requested(meta, ""));
        for (String other : new String[] {"deny", "async-only:" + TeamsAdapter.PIN}) {
            assertFalse(TeamsAdapter.requested(meta, other));
        }
        when(meta.getVersion()).thenReturn("5.1.10");
        assertFalse(TeamsAdapter.requested(meta, "reviewed"));
        when(meta.getVersion()).thenReturn("5.1.9");
        when(meta.getName()).thenReturn("Other");
        assertFalse(TeamsAdapter.requested(meta, "reviewed"));
    }

    @Test
    void scoreboardWritesRequireAnExplicitOptOutBeforeStartup() {
        var meta = mock(PluginDescriptionFile.class);
        when(meta.getName()).thenReturn("BetterTeams");
        when(meta.getVersion()).thenReturn("5.1.9");
        when(meta.isFoliaSupported()).thenReturn(true);
        var plugin = mock(Plugin.class);
        var config = new YamlConfiguration();
        when(plugin.getPluginMeta()).thenReturn(meta);
        when(plugin.getConfig()).thenReturn(config);
        TeamsAdapter.checkScoreboard(plugin);
        TeamsAdapter.review(meta, TeamsAdapter.PIN);
        assertThrows(IllegalStateException.class, () -> TeamsAdapter.checkScoreboard(plugin));
        config.set("useTeams", true);
        assertThrows(IllegalStateException.class, () -> TeamsAdapter.checkScoreboard(plugin));
        config.set("useTeams", false);
        TeamsAdapter.checkScoreboard(plugin);
    }

    @Test
    void unrelatedClassesAndChangedJarsAreUntouched() {
        var meta = mock(PluginDescriptionFile.class);
        when(meta.getName()).thenReturn("BetterTeams");
        when(meta.getVersion()).thenReturn("5.1.9");
        when(meta.isFoliaSupported()).thenReturn(true);
        String team = "com/booksaw/betterTeams/Team.class";
        byte[] invalid = new byte[1];
        TeamsAdapter.review(meta, "0".repeat(64));
        assertSame(invalid, TeamsAdapter.adapt(meta, team, invalid));
        TeamsAdapter.review(meta, TeamsAdapter.PIN);
        assertSame(invalid, TeamsAdapter.adapt(meta, "other/Team.class", invalid));
        assertThrows(RuntimeException.class, () -> TeamsAdapter.adapt(meta, team, invalid));
        assertSame(invalid, TeamsAdapter.adapt(mock(PluginDescriptionFile.class), team, invalid));
    }
}
