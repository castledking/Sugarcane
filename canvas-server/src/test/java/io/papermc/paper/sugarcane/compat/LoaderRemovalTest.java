package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.entrypoint.classloader.group.GlobalPluginClassLoaderGroup;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class LoaderRemovalTest {
    private static final String NAME = "example.Sample";

    @Test
    void iteratorHoldingRemovedPeerCanContinueToNextProvider() throws Exception {
        var group = new GlobalPluginClassLoaderGroup();
        var requester = mock(ConfiguredPluginClassLoader.class);
        var removed = mock(ConfiguredPluginClassLoader.class);
        var next = mock(ConfiguredPluginClassLoader.class);
        group.add(removed);
        group.add(next);
        doThrow(new ClassNotFoundException()).when(requester).loadClass(NAME, false, false, true);
        doAnswer(call -> {
            // Force the race after the iterator captured the old list, before the archive read.
            group.remove(removed);
            throw new IllegalStateException("peer loader", new IllegalStateException("zip file closed"));
        }).when(removed).loadClass(NAME, false, false, true);
        doReturn(String.class).when(next).loadClass(NAME, false, false, true);
        assertSame(String.class, group.getClassByName(NAME, false, requester));
    }

    @Test
    void activeAndUnrelatedFailuresStayVisible() throws Exception {
        var group = new GlobalPluginClassLoaderGroup();
        var requester = mock(ConfiguredPluginClassLoader.class);
        var peer = mock(ConfiguredPluginClassLoader.class);
        group.add(peer);
        doThrow(new ClassNotFoundException()).when(requester).loadClass(NAME, false, false, true);
        var closed = new IllegalStateException("active", new IllegalStateException("zip file closed"));
        var other = new IllegalStateException("other");
        doThrow(closed).doAnswer(call -> {
            group.remove(peer);
            throw other;
        }).when(peer).loadClass(NAME, false, false, true);
        assertSame(closed, assertThrows(IllegalStateException.class, () -> group.getClassByName(NAME, false, requester)));
        assertSame(other, assertThrows(IllegalStateException.class, () -> group.getClassByName(NAME, false, requester)));
    }
}
