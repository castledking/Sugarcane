package io.papermc.paper.sugarcane.compat;

import java.util.List;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.help.HelpYamlReader;
import org.bukkit.craftbukkit.help.SimpleHelpMap;
import org.bukkit.help.HelpTopicFactory;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

@Normal
class DisabledHelpTest {
    @Test
    void failedEnableDoesNotInvokeStaleHelpFactoryOrInspectAliases() {
        CraftServer server = mock(CraftServer.class);
        SimpleCommandMap commands = mock(SimpleCommandMap.class);
        when(server.getCommandMap()).thenReturn(commands);
        PluginCommand stale = command(false);
        PluginCommand active = command(true);
        when(commands.getCommands()).thenReturn(List.of(stale, active));

        // No help.yml reads or writes. The server normally builds the map after plugin enable.
        try (var ignored = mockConstruction(HelpYamlReader.class)) {
            SimpleHelpMap help = new SimpleHelpMap(server);
            @SuppressWarnings("unchecked")
            HelpTopicFactory<PluginCommand> factory = mock(HelpTopicFactory.class);
            help.registerHelpTopicFactory(PluginCommand.class, factory);
            help.initializeCommands();
            verify(factory).createTopic(active);
            verify(factory, never()).createTopic(stale);
            verify(stale, never()).getAliases();
            verify(stale, never()).getLabel();
            verify(active).getAliases();
            verify(active).getLabel();
        }
    }

    private static PluginCommand command(boolean enabled) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(enabled);
        when(plugin.getName()).thenReturn(enabled ? "Active" : "Failed");
        PluginCommand command = mock(PluginCommand.class);
        when(command.getPlugin()).thenReturn(plugin);
        when(command.getExecutor()).thenReturn(plugin);
        when(command.getLabel()).thenReturn(enabled ? "active" : "failed");
        return command;
    }
}
