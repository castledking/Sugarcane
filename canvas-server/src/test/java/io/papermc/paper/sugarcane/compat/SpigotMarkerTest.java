package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class SpigotMarkerTest {
    private static final String PATH = SpigotMarker.OWNER + ".class";

    @Test
    void theReplacementExistsAndTheRemovedClassStaysAbsent() throws Exception {
        assertNotNull(Class.forName(SpigotMarker.PRESENT));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(SpigotMarker.REMOVED));
    }

    @Test
    void onlyTheReviewedBuildAndCheckChange() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("Kingdoms");
        byte[] check = check(SpigotMarker.OWNER, SpigotMarker.METHOD, 1);
        SpigotMarker.review(meta, SpigotMarker.PIN);
        assertSame(check, SpigotMarker.adapt(meta, PATH, check));
        when(meta.isFoliaSupported()).thenReturn(true);
        SpigotMarker.review(meta, "0".repeat(64));
        assertSame(check, SpigotMarker.adapt(meta, PATH, check));
        SpigotMarker.review(meta, SpigotMarker.PIN);
        assertSame(check, SpigotMarker.adapt(meta, "other/" + PATH, check));
        assertEquals(SpigotMarker.PRESENT, constant(SpigotMarker.adapt(meta, PATH, check)));
        assertThrows(IllegalStateException.class, () -> SpigotMarker.adapt(meta, PATH, check(SpigotMarker.OWNER, SpigotMarker.METHOD, 2)));
        assertThrows(IllegalStateException.class, () -> SpigotMarker.adapt(meta, PATH, check(SpigotMarker.OWNER, "other", 1)));
        assertThrows(IllegalStateException.class, () -> SpigotMarker.adapt(meta, PATH, check("Other", SpigotMarker.METHOD, 1)));
    }

    private static byte[] check(String owner, String method, int constants) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, 1, owner, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_STATIC, method, "()Z", null, null);
        for (int i = 0; i < constants; i++) {
            code.visitLdcInsn(SpigotMarker.REMOVED);
            code.visitInsn(Opcodes.POP);
        }
        code.visitInsn(Opcodes.ICONST_1);
        code.visitInsn(Opcodes.IRETURN);
        code.visitMaxs(1, 0);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static Object constant(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (var code : node.methods.getFirst().instructions) {
            if (code instanceof LdcInsnNode found) return found.cst;
        }
        return null;
    }
}
