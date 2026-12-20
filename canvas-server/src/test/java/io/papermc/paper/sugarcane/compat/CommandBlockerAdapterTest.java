package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class CommandBlockerAdapterTest {
    @Test
    void stockKickOnly() {
        String stock = "console_command: kick %player% You can't see the version of the server!";
        assertTrue(CommandBlockerAdapter.stockKick(stock));
        for (String changed : List.of(stock.replace("%player%", "FieldTest"), stock.replace("%player%", "@a"),
                stock + " ", stock + "\nother", stock.replace("kick", "ban"), stock.replace("version", "plugins"))) {
            assertFalse(CommandBlockerAdapter.stockKick(changed));
        }
    }

    @Test
    void staleActionCannotReopenTheCommand() {
        var event = mock(PlayerCommandPreprocessEvent.class);
        assertThrows(UnsupportedOperationException.class,
            () -> CommandBlockerAdapter.blocked(List.of("message: denied"), mock(Player.class), event, null));
        verify(event).setCancelled(true);
    }

    @Test
    void onlyTheReviewedListenerCanBeChanged() {
        String path = CommandBlockerAdapter.LISTENER + ".class";
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("EasyCommandBlocker");
        when(meta.getVersion()).thenReturn("1.20.1");
        byte[] marker = {1};
        CommandBlockerAdapter.review(meta, "f".repeat(64));
        assertSame(marker, CommandBlockerAdapter.adapt(meta, path, marker));
        when(meta.isFoliaSupported()).thenReturn(true);
        CommandBlockerAdapter.review(meta, CommandBlockerAdapter.PIN);
        assertSame(marker, CommandBlockerAdapter.adapt(meta, path, marker));
        when(meta.isFoliaSupported()).thenReturn(false);
        CommandBlockerAdapter.review(meta, CommandBlockerAdapter.PIN);
        assertSame(marker, CommandBlockerAdapter.adapt(meta, "other.class", marker));
    }
}
