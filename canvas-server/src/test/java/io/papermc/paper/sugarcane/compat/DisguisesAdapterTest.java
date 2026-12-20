package io.papermc.paper.sugarcane.compat;

import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class DisguisesAdapterTest {
    private static final String MANAGER = "(Lme/libraryaddict/disguise/utilities/reflection/NmsVersion;)"
        + "Lme/libraryaddict/disguise/utilities/reflection/ReflectionManagerAbstract;";
    private static final String TRACKER = "(Lorg/bukkit/entity/Entity;)Lnet/minecraft/server/level/ChunkMap$TrackedEntity;";

    private static byte[] baseFixture(String desc) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, DisguisesAdapter.BASE, null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "getReflectionManager", desc, null, null);
        method.visitCode();
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "me/libraryaddict/disguise/utilities/DisguiseUtilities",
            "isRunningFolia", "()Z", false);
        method.visitInsn(Opcodes.POP);
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] trackerFixture(String name) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC, "getEntityTracker", TRACKER, null, null);
        method.visitCode();
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    @Test
    void foliaSuffixIsNeverAppended() {
        var node = new ClassNode();
        new ClassReader(DisguisesAdapter.baseName(baseFixture(MANAGER))).accept(node, 0);
        var method = node.methods.stream().filter(m -> m.name.equals("getReflectionManager")).findFirst().orElseThrow();
        var calls = java.util.Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance).toList();
        assertTrue(calls.isEmpty());
        assertTrue(java.util.Arrays.stream(method.instructions.toArray())
            .anyMatch(i -> i instanceof InsnNode insn && insn.getOpcode() == Opcodes.ICONST_0));
        assertThrows(IllegalStateException.class, () -> DisguisesAdapter.baseName(baseFixture("()V")));
    }

    @Test
    void trackerUsesTheMoonriseLookup() {
        var node = new ClassNode();
        new ClassReader(DisguisesAdapter.tracker(trackerFixture(DisguisesAdapter.R4))).accept(node, 0);
        var method = node.methods.stream().filter(m -> m.name.equals("getEntityTracker")).findFirst().orElseThrow();
        var calls = java.util.Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance)
            .map(MethodInsnNode.class::cast).toList();
        assertEquals(2, calls.size());
        assertEquals("getHandle", calls.get(0).name);
        assertEquals("moonrise$getTrackedEntity", calls.get(1).name);
        assertThrows(IllegalStateException.class, () -> DisguisesAdapter.tracker(trackerFixture("other/ReflectionManager")));
    }
}
