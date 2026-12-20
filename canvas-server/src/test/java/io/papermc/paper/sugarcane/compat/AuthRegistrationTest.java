package io.papermc.paper.sugarcane.compat;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Optional;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class AuthRegistrationTest {
    private static final String TARGET = "fr/xephi/authme/datasource/CacheDataSource";
    private static final String PATH = TARGET + ".class";
    private static final String AUTH = "fr/xephi/authme/data/auth/PlayerAuth";
    private static final String PIN = "728d009a4eefaf22b1fdf4bbbdb0fd2df5504480e5003eb4a61900ac923682e1";

    private static PluginMeta reviewed() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("AuthMe");
        when(meta.isFoliaSupported()).thenReturn(true);
        SpigotProxyConfig.review(meta, PIN);
        return meta;
    }

    @Test
    void requireReviewedJarAndOneExactCall() {
        byte[] input = fixture(TARGET, 1);
        PluginMeta unknown = mock(PluginMeta.class);
        when(unknown.getName()).thenReturn("AuthMe");
        when(unknown.isFoliaSupported()).thenReturn(true);
        SpigotProxyConfig.review(unknown, "0".repeat(64));
        assertSame(input, AuthRegistration.adapt(unknown, PATH, input));
        PluginMeta meta = reviewed();
        assertSame(input, AuthRegistration.adapt(meta, "other/" + PATH, input));
        assertThrows(IllegalStateException.class, () -> AuthRegistration.adapt(meta, PATH, fixture("Other", 1)));
        for (int count : new int[] {0, 2}) {
            assertThrows(IllegalStateException.class, () -> AuthRegistration.adapt(meta, PATH, fixture(TARGET, count)));
        }
    }

    @Test
    void freshLoginSeesCommittedRowBeforeAnyAsyncReloadCompletes() throws Exception {
        byte[] original = fixture(TARGET, 1);
        byte[] adapted = AuthRegistration.adapt(reviewed(), PATH, original);
        check(original, "saveAuth", true, false);
        check(adapted, "saveAuth", true, true);
        check(adapted, "saveAuth", false, false);
        check(adapted, "updateSession", true, false);
    }

    private static void check(byte[] bytes, String method, boolean inserted, boolean visible) throws Exception {
        var loader = new ClassLoader(AuthRegistrationTest.class.getClassLoader()) {
            Class<?> loadFixture(byte[] data) {
                return defineClass(null, data, 0, data.length);
            }
        };
        var row = new ClassWriter(0);
        row.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, AUTH, null, "java/lang/Object", null);
        row.visitEnd();
        var auth = loader.loadFixture(row.toByteArray());
        var source = loader.loadFixture(bytes);
        var data = new CacheLoader<String, Optional<String>>() {
            Optional<String> stored = Optional.empty();
            final SettableFuture<Optional<String>> delayed = SettableFuture.create();

            @Override public Optional<String> load(String key) {
                return stored;
            }

            @Override public ListenableFuture<Optional<String>> reload(String key, Optional<String> previous) {
                return delayed;
            }
        };
        LoadingCache<String, Optional<String>> cache = CacheBuilder.newBuilder().build(data);
        assertTrue(cache.getUnchecked("sample").isEmpty());
        source.getField("cache").set(null, cache);
        source.getField("inserted").setBoolean(null, inserted);
        if (inserted) data.stored = Optional.of("saved");
        assertEquals(inserted, source.getMethod(method, auth).invoke(null, (Object) null));
        if (!inserted) assertEquals(Optional.empty(), cache.getIfPresent("sample"));
        assertEquals(visible, cache.getUnchecked("sample").isPresent());
        data.delayed.set(data.stored);
        assertEquals(data.stored, cache.getUnchecked("sample"));
    }

    // Synthetic persistence result, a decoy refresh and a delayed loader make the race deterministic.
    private static byte[] fixture(String owner, int count) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null);
        var cache = "com/google/common/cache/LoadingCache";
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        writer.visitField(access, "cache", "L" + cache + ";", null, null).visitEnd();
        writer.visitField(access, "inserted", "Z", null, null).visitEnd();
        for (String name : new String[] {"saveAuth", "updateSession"}) {
            var mv = writer.visitMethod(access, name, "(L" + AUTH + ";)Z", null, null);
            mv.visitCode();
            Label done = new Label();
            mv.visitFieldInsn(Opcodes.GETSTATIC, owner, "inserted", "Z");
            mv.visitJumpInsn(Opcodes.IFEQ, done);
            for (int i = 0; i < (name.equals("saveAuth") ? count : 1); i++) {
                mv.visitFieldInsn(Opcodes.GETSTATIC, owner, "cache", "L" + cache + ";");
                mv.visitLdcInsn("sample");
                mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, cache, "refresh", "(Ljava/lang/Object;)V", true);
            }
            mv.visitLabel(done);
            mv.visitFieldInsn(Opcodes.GETSTATIC, owner, "inserted", "Z");
            mv.visitInsn(Opcodes.IRETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }
}
