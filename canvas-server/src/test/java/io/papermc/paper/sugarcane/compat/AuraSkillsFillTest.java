package io.papermc.paper.sugarcane.compat;

import java.util.Arrays;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class AuraSkillsFillTest {
    private static final String STACK = "org/bukkit/inventory/ItemStack";
    private static final String GET = "()L" + STACK + ";";

    // Keep the vendor binary out of the suite. The second method is a deliberate near miss.
    private static byte[] fixture(String name, int reads) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        for (String desc : new String[]{AuraSkillsFill.PLACE, "()V"}) {
            var method = writer.visitMethod(Opcodes.ACC_PUBLIC, "placeInMenu", desc, null, null);
            method.visitCode();
            for (int i = 0; i < reads; i++) {
                method.visitInsn(Opcodes.ACONST_NULL);
                method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, AuraSkillsFill.ITEM, "getBaseItem", GET, false);
                method.visitInsn(Opcodes.POP);
            }
            method.visitInsn(Opcodes.RETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    @Test
    void isolateBothReadsOnlyInTheReviewedMethod() {
        var node = new ClassNode();
        new ClassReader(AuraSkillsFill.isolate(fixture(AuraSkillsFill.TARGET, 2))).accept(node, 0);
        for (var method : node.methods) {
            var calls = Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance)
                .map(MethodInsnNode.class::cast).toList();
            boolean target = method.desc.equals(AuraSkillsFill.PLACE);
            assertEquals(target ? 4 : 2, calls.size());
            for (int i = 0; i < calls.size(); i++) {
                var call = calls.get(i);
                boolean copy = target && i % 2 == 1;
                assertEquals(Opcodes.INVOKEVIRTUAL, call.getOpcode());
                assertEquals(copy ? STACK : AuraSkillsFill.ITEM, call.owner);
                assertEquals(copy ? "clone" : "getBaseItem", call.name);
                assertEquals(GET, call.desc);
            }
        }
    }

    @Test
    void refuseUnrecognizedClassOrCallCount() {
        assertThrows(IllegalStateException.class, () -> AuraSkillsFill.isolate(fixture("other/Filler", 2)));
        for (int count : new int[]{0, 1, 3}) {
            assertThrows(IllegalStateException.class, () -> AuraSkillsFill.isolate(fixture(AuraSkillsFill.TARGET, count)));
        }
    }

    @Test
    void nativeSupportAloneDoesNotOptIn() {
        var meta = Mockito.mock(PluginDescriptionFile.class);
        Mockito.when(meta.getName()).thenReturn("AuraSkills");
        Mockito.when(meta.getVersion()).thenReturn("2.4.2");
        Mockito.when(meta.isFoliaSupported()).thenReturn(true);
        var file = Mockito.mock(JarFile.class);
        byte[] bytes = fixture(AuraSkillsFill.TARGET, 2);
        for (String setting : new String[]{"", "reviewed", "0".repeat(64)}) {
            AuraSkillsFill.inspect(file, meta, setting);
            assertSame(bytes, AuraSkillsFill.adapt(meta, AuraSkillsFill.TARGET + ".class", bytes));
        }
        Mockito.verifyNoInteractions(file);
    }
}
