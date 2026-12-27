package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandles;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class BanHandoffsTest {
    private static final String PUNISHMENT = "me.leoko.advancedban.utils.Punishment";

    private static PluginMeta plugin(String name, String version, boolean folia, String fingerprint) {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn(name);
        when(meta.getVersion()).thenReturn(version);
        when(meta.isFoliaSupported()).thenReturn(folia);
        BanHandoffs.review(meta, fingerprint);
        return meta;
    }

    private static PluginMeta reviewed() {
        return plugin("AdvancedBan", "2.3.0", false, BanHandoffs.PIN);
    }

    @Test
    void onlyTheReviewedBuildMayHandOver() throws Exception {
        Object callback = lambdaIn(PUNISHMENT);
        assertTrue(BanHandoffs.permits(reviewed(), callback, 0, -1));
        assertFalse(BanHandoffs.permits(mock(PluginMeta.class), callback, 0, -1), "unreviewed");
        assertFalse(BanHandoffs.permits(plugin("AdvancedBan", "2.3.0", false, "0".repeat(64)), callback, 0, -1), "fingerprint");
        assertFalse(BanHandoffs.permits(plugin("AdvancedBan", "2.3.1", false, BanHandoffs.PIN), callback, 0, -1), "version");
        assertFalse(BanHandoffs.permits(plugin("OtherBan", "2.3.0", false, BanHandoffs.PIN), callback, 0, -1), "name");
        assertFalse(BanHandoffs.permits(plugin("AdvancedBan", "2.3.0", true, BanHandoffs.PIN), callback, 0, -1), "native scheduling");
    }

    @Test
    void onlyReviewedCallbacksQualify() throws Exception {
        PluginMeta meta = reviewed();
        assertTrue(BanHandoffs.permits(meta, lambdaIn("me.leoko.advancedban.bukkit.BukkitMethods"), 0, -1));
        assertFalse(BanHandoffs.permits(meta, lambdaIn("me.leoko.advancedban.manager.PunishmentManager"), 0, -1));
        assertFalse(BanHandoffs.permits(meta, lambdaIn(PUNISHMENT + "Extra"), 0, -1));
        assertFalse(BanHandoffs.permits(meta, (Runnable) () -> {}, 0, -1));
        Class<?> named = new Fixtures().define(PUNISHMENT, runnable(PUNISHMENT));
        assertFalse(BanHandoffs.permits(meta, named.getConstructor().newInstance(), 0, -1));
        Object callback = lambdaIn(PUNISHMENT);
        assertFalse(BanHandoffs.permits(meta, callback, 1, -1));
        assertFalse(BanHandoffs.permits(meta, callback, 0, 20));
    }

    /** Matches LambdaMetafactory, which defines each lambda as a hidden nestmate of its declaring class. */
    private static Object lambdaIn(String host) throws Exception {
        Class<?> declared = new Fixtures().define(host, host(host));
        var lookup = (MethodHandles.Lookup) declared.getMethod("lookup").invoke(null);
        return lookup.defineHiddenClass(runnable(host + "$$Lambda"), true, MethodHandles.Lookup.ClassOption.NESTMATE)
            .lookupClass().getConstructor().newInstance();
    }

    private static final class Fixtures extends ClassLoader {
        Fixtures() {
            super(BanHandoffsTest.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static byte[] host(String name) {
        var out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        out.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        String lookup = Type.getDescriptor(MethodHandles.Lookup.class);
        var method = out.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "lookup", "()" + lookup, null, null);
        method.visitCode();
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(MethodHandles.class), "lookup", "()" + lookup, false);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        out.visitEnd();
        return out.toByteArray();
    }

    private static byte[] runnable(String name) {
        var out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        out.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object",
            new String[] {"java/lang/Runnable"});
        var init = out.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        var run = out.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        run.visitCode();
        run.visitInsn(Opcodes.RETURN);
        run.visitMaxs(0, 0);
        run.visitEnd();
        out.visitEnd();
        return out.toByteArray();
    }
}
