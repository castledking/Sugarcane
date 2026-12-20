package io.papermc.paper.sugarcane.compat;

import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class NightcoreFormatTest {
    // Generate only the reviewed field and call signature. No vendor JAR in the test suite.
    private static byte[] fixture(String owner, String field) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null);
        String descriptor = "Ljava/text/DecimalFormat;";
        writer.visitField(Opcodes.ACC_PUBLIC, field, descriptor, null, null).visitEnd();
        var init = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        var format = writer.visitMethod(Opcodes.ACC_PUBLIC, "format", "(D)Ljava/lang/String;", null, null);
        format.visitCode();
        format.visitVarInsn(Opcodes.ALOAD, 0);
        format.visitFieldInsn(Opcodes.GETFIELD, owner, field, descriptor);
        format.visitVarInsn(Opcodes.DLOAD, 1);
        format.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/text/DecimalFormat", "format", "(D)Ljava/lang/String;", false);
        format.visitInsn(Opcodes.ARETURN);
        format.visitMaxs(0, 0);
        format.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    @Test
    void refusesUnexpectedClassesAndShapes() {
        assertThrows(IllegalStateException.class, () -> NightcoreFormat.isolate(fixture("another/Formatter", "formatter")));
        assertThrows(IllegalStateException.class, () -> NightcoreFormat.isolate(fixture(NightcoreFormat.TARGET, "other")));
    }

    @Test
    void concurrentCallsEachUseAPrivateCopyWithTheConfiguredSymbolsAndRounding() throws Exception {
        byte[] bytes = NightcoreFormat.isolate(fixture(NightcoreFormat.TARGET, "formatter"));
        var type = new ClassLoader() {
            Class<?> loadFixture() { return defineClass(null, bytes, 0, bytes.length); }
        }.loadFixture();
        var instance = type.getConstructor().newInstance();
        var copies = new AtomicInteger();
        var template = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.GERMANY)) {
            @Override public Object clone() {
                copies.incrementAndGet();
                return super.clone();
            }
        };
        template.setRoundingMode(RoundingMode.DOWN);
        type.getField("formatter").set(instance, template);
        var format = type.getMethod("format", double.class);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                for (int i = 0; i < 1000; i++) assertEquals("1.234,56", format.invoke(instance, 1234.569));
                return null;
            });
            var second = pool.submit(() -> {
                for (int i = 0; i < 1000; i++) assertEquals("70,00", format.invoke(instance, 70.009));
                return null;
            });
            first.get();
            second.get();
        }
        assertEquals(2000, copies.get());
        assertSame(template, type.getField("formatter").get(instance));
    }
}
