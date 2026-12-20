package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.sql.Connection;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class LifeStealStorageTest {
    private static final String POOL = LifeStealStorage.POOL;
    private static final String PATH = POOL + ".class";

    private static PluginMeta plugin() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("LifeStealZ");
        when(meta.getVersion()).thenReturn("2.21.1");
        return meta;
    }

    @Test
    void onlyReviewedSQLitePoolIsModified() {
        var meta = plugin();
        byte[] sentinel = {1};
        LifeStealStorage.review(meta, "0".repeat(64));
        assertSame(sentinel, LifeStealStorage.adapt(meta, PATH, sentinel));
        when(meta.isFoliaSupported()).thenReturn(true);
        LifeStealStorage.review(meta, LifeStealStorage.PIN);
        assertSame(sentinel, LifeStealStorage.adapt(meta, PATH, sentinel));
        when(meta.isFoliaSupported()).thenReturn(false);
        when(meta.getVersion()).thenReturn("2.21.2");
        LifeStealStorage.review(meta, LifeStealStorage.PIN);
        assertSame(sentinel, LifeStealStorage.adapt(meta, PATH, sentinel));
        var exact = plugin();
        LifeStealStorage.review(exact, LifeStealStorage.PIN);
        assertSame(sentinel, LifeStealStorage.adapt(plugin(), PATH, sentinel));
        assertSame(sentinel, LifeStealStorage.adapt(exact, PATH.replace("SQLite", "MySQL"), sentinel));
        assertThrows(IllegalStateException.class, () -> LifeStealStorage.adapt(exact, PATH, fixture(false)));
    }

    @Test
    void oneCallerClosingItsConnectionCannotCloseAnotherCallersStatement() throws Exception {
        var meta = plugin();
        LifeStealStorage.review(meta, LifeStealStorage.PIN);
        byte[] transformed = LifeStealStorage.adapt(meta, PATH, fixture(true));
        Class<?> type = new ClassLoader(getClass().getClassLoader()) {
            Class<?> loadFixture() {
                return defineClass(null, transformed, 0, transformed.length);
            }
        }.loadFixture();
        var pool = type.getConstructor().newInstance();
        var checkout = type.getMethod("getConnection");
        try (Connection first = (Connection) checkout.invoke(pool);
             Connection second = (Connection) checkout.invoke(pool);
             var query = second.prepareStatement("SELECT 42")) {
            assertNotSame(first, second);
            first.close();
            try (var row = query.executeQuery()) {
                assertTrue(row.next());
                assertEquals(42, row.getInt(1));
            }
        }
    }

    private static byte[] fixture(boolean getter) {
        var out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        out.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, POOL, null, "java/lang/Object", null);
        out.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "connectionUrl", "Ljava/lang/String;", null, null).visitEnd();
        var init = out.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitLdcInsn("jdbc:sqlite::memory:");
        init.visitFieldInsn(Opcodes.PUTFIELD, POOL, "connectionUrl", "Ljava/lang/String;");
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        if (getter) {
            var method = out.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNCHRONIZED, "getConnection",
                "()Ljava/sql/Connection;", null, new String[]{"java/sql/SQLException"});
            method.visitCode();
            method.visitInsn(Opcodes.ACONST_NULL);
            method.visitInsn(Opcodes.ARETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        out.visitEnd();
        return out.toByteArray();
    }
}
