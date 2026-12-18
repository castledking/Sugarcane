package io.papermc.paper.sugarcane;

import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.util.Collections;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Normal
public class PluginClassLoaderGroupTest {
    private static ConfiguredPluginClassLoader open(PaperPluginClassLoaderStorage storage) {
        var loader = mock(ConfiguredPluginClassLoader.class);
        var group = storage.registerOpenGroup(loader);
        when(loader.getGroup()).thenReturn(group);
        return loader;
    }

    private static ConfiguredPluginClassLoader restricted(PaperPluginClassLoaderStorage storage) {
        var loader = mock(ConfiguredPluginClassLoader.class);
        var group = storage.registerAccessBackedGroup(loader, candidate -> candidate != loader);
        when(loader.getGroup()).thenReturn(group);
        return loader;
    }

    @Test
    void disablingADependencyRemovesItFromExistingReaders() throws Exception {
        var storage = new PaperPluginClassLoaderStorage();
        var shared = open(storage);
        var old = restricted(storage);
        var reader = restricted(storage);
        var replacement = restricted(storage);
        when(old.loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenThrow(new IllegalStateException("lookup in closed plugin"));
        storage.unregisterClassloader(old);
        for (var loader : new ConfiguredPluginClassLoader[]{shared, reader}) {
            when(loader.loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean()))
                    .thenThrow(ClassNotFoundException.class);
        }
        doReturn(String.class).when(replacement).loadClass(eq("example.Api"), anyBoolean(), anyBoolean(), anyBoolean());
        assertSame(String.class, reader.getGroup().getClassByName("example.Api", true, reader));
        verify(old, never()).loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean());
    }

    @Test
    void independentOpenLoadersDoNotDuplicateLaterRegistrations() {
        var storage = new PaperPluginClassLoaderStorage();
        var first = open(storage);
        var second = open(storage);
        var target = restricted(storage);
        var live = storage.getGlobalGroup().getClassLoaders();
        assertEquals(1, Collections.frequency(live, target));
        assertEquals(1, Collections.frequency(live, second));
        storage.unregisterClassloader(first);
        storage.unregisterClassloader(second);
        storage.unregisterClassloader(target);
        assertTrue(live.isEmpty());
    }

    @Test
    void openReadersKeepSeparateLocksAndRestrictedReadersKeepTheirAccessRules() throws Exception {
        var storage = new PaperPluginClassLoaderStorage();
        var first = open(storage);
        var second = open(storage);
        assertNotSame(first.getGroup(), second.getGroup());
        var reader = mock(ConfiguredPluginClassLoader.class);
        var group = storage.registerAccessBackedGroup(reader, loader -> loader == second);
        when(reader.getGroup()).thenReturn(group);
        var added = restricted(storage);
        when(reader.loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenThrow(ClassNotFoundException.class);
        when(second.loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenThrow(ClassNotFoundException.class);
        assertNull(group.getClassByName("example.Private", true, reader));
        verify(first, never()).loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean());
        verify(added, never()).loadClass(anyString(), anyBoolean(), anyBoolean(), anyBoolean());
    }
}
