package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@Normal
class HeadMenusTest {
    private static final String PATH = HeadMenus.OWNER + ".class";

    @Test
    void onlyTheReviewedHelperRunsOnThePlayersScheduler() throws Exception {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("HeadDatabase");
        byte[] helper = helper(HeadMenus.OWNER, HeadMenus.METHOD);
        HeadMenus.review(meta, HeadMenus.PIN);
        assertSame(helper, HeadMenus.adapt(meta, PATH, helper));
        when(meta.isFoliaSupported()).thenReturn(true);
        HeadMenus.review(meta, "0".repeat(64));
        assertSame(helper, HeadMenus.adapt(meta, PATH, helper));
        HeadMenus.review(meta, HeadMenus.PIN);
        assertSame(helper, HeadMenus.adapt(meta, "other/" + PATH, helper));
        assertThrows(IllegalStateException.class, () -> HeadMenus.adapt(meta, PATH, helper(HeadMenus.OWNER, "other")));
        assertThrows(IllegalStateException.class, () -> HeadMenus.adapt(meta, PATH, helper("Other", HeadMenus.METHOD)));

        byte[] adapted = HeadMenus.adapt(meta, PATH, helper);
        Class<?> type = new ClassLoader(HeadMenusTest.class.getClassLoader()) {
            Class<?> load() {
                return defineClass(null, adapted, 0, adapted.length);
            }
        }.load();
        Plugin plugin = mock(Plugin.class);
        Player player = mock(Player.class);
        EntityScheduler scheduler = mock(EntityScheduler.class);
        when(player.getScheduler()).thenReturn(scheduler);
        int[] runs = {0};
        type.getMethod(HeadMenus.METHOD, Plugin.class, Player.class, Runnable.class).invoke(null, plugin, player, (Runnable) () -> runs[0]++);
        assertEquals(0, runs[0]);
        verify(scheduler).run(eq(plugin), any(Consumer.class), isNull());
    }

    /** The real helper catches its failed lookup and uses the Bukkit scheduler. */
    private static byte[] helper(String owner, String method) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, method, HeadMenus.DESC, null, null);
        Label start = new Label(), end = new Label(), handler = new Label();
        code.visitTryCatchBlock(start, end, handler, "java/lang/Throwable");
        code.visitLabel(start);
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitInsn(Opcodes.POP);
        code.visitLabel(end);
        code.visitInsn(Opcodes.RETURN);
        code.visitLabel(handler);
        code.visitVarInsn(Opcodes.ASTORE, 3);
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(0, 0);
        writer.visitEnd();
        return writer.toByteArray();
    }
}
