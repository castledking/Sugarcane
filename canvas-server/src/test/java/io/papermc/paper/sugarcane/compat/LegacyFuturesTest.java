package io.papermc.paper.sugarcane.compat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class LegacyFuturesTest {
    /** Every callback shape a plugin can pass, with and without its own executor. */
    public static final class Sample implements java.util.function.Supplier<String> {
        @Override
        public String get() {
            Executor direct = Runnable::run;
            StringBuffer seen = new StringBuffer();
            CompletionStage<String> stage = CompletableFuture.supplyAsync(() -> "a").thenApplyAsync(v -> v + "b", direct);
            CompletableFuture<Void> done = CompletableFuture.runAsync(() -> seen.append("r"), direct)
                .thenRun(() -> seen.append("s"))
                .thenCombine(stage, (none, v) -> v + "c")
                .thenCompose(v -> CompletableFuture.completedFuture(v + "d"))
                .handle((v, error) -> error == null ? v + "e" : "bad")
                .whenComplete((v, error) -> seen.append(v))
                .thenAccept(v -> seen.append("!"));
            done.join();
            return seen + CompletableFuture.<String>failedFuture(new IllegalStateException("x")).exceptionally(Throwable::getMessage).join();
        }
    }

    private static final class Plain {
        String text() { return "java/util/concurrent"; }
    }

    private static byte[] bytes(Class<?> type) throws Exception {
        try (InputStream in = type.getResourceAsStream(type.getName().substring(type.getPackageName().length() + 1) + ".class")) {
            return in.readAllBytes();
        }
    }

    @Test
    void everyFutureCallbackIsKept() throws Exception {
        List<String> before = calls(bytes(Sample.class));
        List<String> after = calls(LegacyFutures.adapt(bytes(Sample.class)));
        assertEquals(0, before.stream().filter("keep"::equals).count());
        // Ten callbacks plus the two executors.
        assertEquals(12, after.stream().filter("keep"::equals).count());
        after.removeIf("keep"::equals);
        assertEquals(before, after, "nothing else may change");
    }

    @Test
    void adaptedClassesStillVerifyAndRunWithoutAContext() throws Exception {
        byte[] adapted = LegacyFutures.adapt(bytes(Sample.class));
        Class<?> type = new ClassLoader(LegacyFuturesTest.class.getClassLoader()) {
            Class<?> define() { return defineClass(Sample.class.getName(), adapted, 0, adapted.length); }
        }.define();
        assertNotSame(Sample.class, type);
        Object sample = type.getDeclaredConstructor().newInstance();
        assertEquals("rsabcde!x", ((java.util.function.Supplier<?>) sample).get());
        assertEquals("rsabcde!x", new Sample().get());
    }

    @Test
    void otherClassesAreReturnedUntouched() throws Exception {
        byte[] plain = bytes(Plain.class);
        assertSame(plain, LegacyFutures.adapt(plain));
    }

    @Test
    void callbacksWithoutAPluginContextAreNotWrapped() throws Exception {
        Runnable work = () -> {};
        assertSame(work, LegacyFutures.keep(work));
        assertNull(LegacyFutures.keep((Runnable) null));
        try (var pool = Executors.newSingleThreadExecutor()) {
            assertSame(pool, LegacyFutures.keep((Executor) pool));
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static List<String> calls(byte[] type) {
        List<String> names = new ArrayList<>();
        new ClassReader(type).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        names.add(method);
                    }
                };
            }
        }, 0);
        return names;
    }
}
