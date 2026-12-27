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
class PackManagerHandoffsTest {
    private static final String ROOT = "com.magmaguy.resourcepackmanager.";

    private static PluginMeta plugin() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("ResourcePackManager");
        when(meta.getVersion()).thenReturn("2.4.6");
        return meta;
    }

    private static PluginMeta reviewed() {
        PluginMeta meta = plugin();
        PackManagerHandoffs.review(meta, PackManagerHandoffs.PIN);
        return meta;
    }

    private static boolean immediate(PluginMeta meta, Object callback) {
        return PackManagerHandoffs.permits(meta, callback, 0, -1);
    }

    @Test
    void onlyTheReviewedBuildMayPublish() throws Exception {
        Object callback = lambdaIn(ROOT + "autohost.AutoHost");
        assertTrue(immediate(reviewed(), callback));
        assertFalse(immediate(plugin(), callback), "unreviewed");

        PluginMeta wrongJar = plugin();
        PackManagerHandoffs.review(wrongJar, "0".repeat(64));
        assertFalse(immediate(wrongJar, callback), "fingerprint");

        PluginMeta otherVersion = plugin();
        when(otherVersion.getVersion()).thenReturn("2.4.16");
        PackManagerHandoffs.review(otherVersion, PackManagerHandoffs.PIN);
        assertFalse(immediate(otherVersion, callback), "version");

        PluginMeta otherName = plugin();
        when(otherName.getName()).thenReturn("EliteMobs");
        PackManagerHandoffs.review(otherName, PackManagerHandoffs.PIN);
        assertFalse(immediate(otherName, callback), "name");

        PluginMeta nativeBuild = plugin();
        when(nativeBuild.isFoliaSupported()).thenReturn(true);
        PackManagerHandoffs.review(nativeBuild, PackManagerHandoffs.PIN);
        assertFalse(immediate(nativeBuild, callback), "native scheduling");
    }

    @Test
    void onlyReviewedSitesQualify() throws Exception {
        PluginMeta meta = reviewed();
        for (String site : new String[] {"autohost.AutoHost", "thirdparty.ThirdPartyResourcePack",
                "magmacore.command.LogifyCommand",
                "magmacore.initialization.PluginInitializationManager",
                "magmacore.initialization.PluginInitializationProgressBar"}) {
            assertTrue(immediate(meta, lambdaIn(ROOT + site)), site);
        }
        for (String site : new String[] {"magmacore.nightbreak.NightbreakPluginHotSwap",
                "magmacore.nightbreak.NightbreakPluginInstaller", "magmacore.nightbreak.NightbreakPluginUpdater",
                "magmacore.nightbreak.NightbreakChangelogManager",
                "ResourcePackManager", "autohost.AutoHostExtra"}) {
            assertFalse(immediate(meta, lambdaIn(ROOT + site)), site);
        }
        assertFalse(immediate(meta, lambdaIn("other.autohost.AutoHost")));
        Runnable local = () -> {};
        assertFalse(immediate(meta, local));
    }

    @Test
    void delayedAndRepeatingWorkStaysRefused() throws Exception {
        PluginMeta meta = reviewed();
        Object callback = lambdaIn(ROOT + "autohost.AutoHost");
        assertFalse(PackManagerHandoffs.permits(meta, callback, 1, -1));
        assertFalse(PackManagerHandoffs.permits(meta, callback, 0, 0));
        assertFalse(PackManagerHandoffs.permits(meta, callback, 0, 20));
    }

    @Test
    void onlyTheReviewedNoticeGetsItsOwnExplanation() throws Exception {
        Object notice = lambdaIn(ROOT + "magmacore.nightbreak.NightbreakChangelogManager");
        String text = PackManagerHandoffs.explain(reviewed(), notice, 0, -1);
        assertTrue(text.startsWith("[SugarcaneLegacy] ResourcePackManager 2.4.6 changelog notices are turned off"), text);
        // Any other build, site or kind of timer keeps the ordinary refusal, so a new problem still looks like one.
        assertNull(PackManagerHandoffs.explain(plugin(), notice, 0, -1));
        assertNull(PackManagerHandoffs.explain(reviewed(), notice, 1, -1));
        assertNull(PackManagerHandoffs.explain(reviewed(), notice, 0, 20));
        assertNull(PackManagerHandoffs.explain(reviewed(), lambdaIn(ROOT + "autohost.AutoHost"), 0, -1));
        assertNull(PackManagerHandoffs.explain(reviewed(), lambdaIn(ROOT + "magmacore.nightbreak.NightbreakPluginUpdater"), 0, -1));
    }

    @Test
    void namedCallbackClassesStayRefused() throws Exception {
        String name = ROOT + "autohost.AutoHost";
        Class<?> type = new Fixtures().define(name, runnable(name));
        assertFalse(immediate(reviewed(), type.getConstructor().newInstance()));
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
            super(PackManagerHandoffsTest.class.getClassLoader());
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
