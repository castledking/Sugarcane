package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandles;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class OneBlockAdapterTest {
    private static final String PIN = "8b7d9e43db108b542dbc6cce40a3fb4018096b3b1d6f8a72037f49d30cb86dcb";

    @Test
    void onlyReviewedClassesOfThisBuild() {
        PluginMeta meta = mock(PluginMeta.class);
        PluginMeta other = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("Oneblock");
        when(other.getName()).thenReturn("AnotherBlock");
        String path = "oneblock/CommandHandler.class";
        OneBlockAdapter.review(other, PIN);
        OneBlockAdapter.review(meta, "0".repeat(64));
        assertFalse(OneBlockAdapter.applies(meta, path));
        assertFalse(OneBlockAdapter.applies(other, path));
        OneBlockAdapter.review(meta, PIN);
        for (String name : List.of("OneBlock", "CommandHandler", "tasks/IslandBlockGenTask", "gui/GUI")) {
            assertTrue(OneBlockAdapter.applies(meta, "oneblock/" + name + ".class"));
        }
        assertFalse(OneBlockAdapter.applies(meta, "oneblock/Island.class"));
        assertFalse(OneBlockAdapter.applies(other, path));
    }

    @Test
    void onlyCommandsThatTakeAnIslandAreExclusive() {
        for (String[] args : new String[][] {{}, {"j"}, {"JOIN"}, {"accept"}}) assertTrue(OneBlockAdapter.takesIsland(args));
        for (String[] args : new String[][] {{"visit", "Someone"}, {"top"}, {"idreset"}, {"leave"}}) assertFalse(OneBlockAdapter.takesIsland(args));
    }

    @Test
    void outsideATurnTheGeneratorSeesNobody() {
        assertTrue(OneBlockAdapter.players(new Object()).isEmpty());
    }

    @Test
    void islandEditsNeedThePluginsOwnSession() {
        World world = mock(World.class);
        assertThrows(UnsupportedOperationException.class, () -> OneBlockAdapter.place(world, 0, 64, 0, MethodHandles.empty(
            java.lang.invoke.MethodType.methodType(void.class, World.class, int.class, int.class, int.class))));
        verifyNoInteractions(world);
        // The refused edit above leaves nothing behind for the next teleport to wait on.
        Player player = mock(Player.class);
        Location target = new Location(world, 0, 64, 0);
        when(player.teleport(target)).thenReturn(true);
        assertTrue(OneBlockAdapter.teleport(player, target));
        verify(player).teleport(target);
    }

    @Test
    void aClassWithoutTheExpectedCallsIsRefused() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "oneblock/gui/GUI", null, "java/lang/Object", null);
        writer.visitEnd();
        assertThrows(IllegalStateException.class, () -> OneBlockAdapter.adapt("oneblock/gui/GUI.class", writer.toByteArray()));
        assertThrows(IllegalStateException.class, () -> OneBlockAdapter.adapt("oneblock/OneBlock.class", writer.toByteArray()));
    }
}
