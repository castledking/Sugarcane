package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Many plugins load data with a CompletableFuture and publish it with runTask. A future runs its callbacks on
 * whichever thread completes it, so the player or block that asked is lost there. Each callback instead keeps the
 * context it was registered from. Capturing at registration also keeps a shared future's callers apart.
 * Plain threads and executors are left alone, because one long-lived worker can serve many players.
 */
public final class LegacyFutures {
    private static final String FUTURE = "java/util/concurrent/CompletableFuture";
    private static final String STAGE = "java/util/concurrent/CompletionStage";
    private static final String EXECUTOR = "java/util/concurrent/Executor";
    private static final byte[] MARKER = "java/util/concurrent/Comple".getBytes(StandardCharsets.US_ASCII);
    private static final String SELF = Type.getInternalName(LegacyFutures.class);
    private static final Map<String, String> KEEP = Map.of(
        "java/util/function/Supplier", "(Ljava/util/function/Supplier;)Ljava/util/function/Supplier;",
        "java/util/function/Function", "(Ljava/util/function/Function;)Ljava/util/function/Function;",
        "java/util/function/Consumer", "(Ljava/util/function/Consumer;)Ljava/util/function/Consumer;",
        "java/util/function/BiFunction", "(Ljava/util/function/BiFunction;)Ljava/util/function/BiFunction;",
        "java/util/function/BiConsumer", "(Ljava/util/function/BiConsumer;)Ljava/util/function/BiConsumer;",
        "java/lang/Runnable", "(Ljava/lang/Runnable;)Ljava/lang/Runnable;",
        EXECUTOR, "(L" + EXECUTOR + ";)L" + EXECUTOR + ";");

    private LegacyFutures() {}

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        LegacyProfiles.Profile profile = LegacyProfiles.profile(meta);
        return profile != null && profile.ownerAndAsync() && path.endsWith(".class") ? adapt(bytes) : bytes;
    }

    static byte[] adapt(byte[] bytes) {
        if (!mentionsFutures(bytes)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        // Every inserted call replaces one reference with another, so frames and stack sizes stay valid.
        ClassWriter writer = new ClassWriter(reader, 0);
        boolean[] changed = {false};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, signature, exceptions)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if ((owner.equals(FUTURE) || owner.equals(STAGE)) && keep(descriptor)) changed[0] = true;
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }

                    private boolean keep(String descriptor) {
                        Type[] args = Type.getArgumentTypes(descriptor);
                        if (args.length == 0) return false;
                        Type last = args[args.length - 1];
                        if (last.getSort() != Type.OBJECT || !KEEP.containsKey(last.getInternalName())) return false;
                        boolean executor = last.getInternalName().equals(EXECUTOR);
                        String before = executor && args.length > 1 && args[args.length - 2].getSort() == Type.OBJECT
                            ? args[args.length - 2].getInternalName() : null;
                        call(last.getInternalName());
                        if (before != null && KEEP.containsKey(before)) {
                            super.visitInsn(Opcodes.SWAP);
                            call(before);
                            super.visitInsn(Opcodes.SWAP);
                        }
                        return true;
                    }

                    private void call(String type) {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "keep", KEEP.get(type), false);
                    }
                };
            }
        }, 0);
        return changed[0] ? writer.toByteArray() : bytes;
    }

    private static boolean mentionsFutures(byte[] bytes) {
        search:
        for (int i = 0; i <= bytes.length - MARKER.length; i++) {
            for (int j = 0; j < MARKER.length; j++) {
                if (bytes[i + j] != MARKER[j]) continue search;
            }
            return true;
        }
        return false;
    }

    /** One step of the plugin's own future, on its way through the plugin's own executor. */
    record Step(LegacyCompat.Session session, Runnable work) implements Runnable {
        @Override public void run() { this.work.run(); }
    }

    // Null stays null so that the future reports the mistake itself.
    private static LegacyCompat.Frame context(Object callback) {
        return callback == null ? null : LegacyCompat.context(callback);
    }

    public static <T> Supplier<T> keep(Supplier<T> work) {
        var from = context(work);
        return from == null ? work : () -> LegacyCompat.resume(from, work::get);
    }

    public static <T, R> Function<T, R> keep(Function<T, R> work) {
        var from = context(work);
        return from == null ? work : value -> LegacyCompat.resume(from, () -> work.apply(value));
    }

    public static <T> Consumer<T> keep(Consumer<T> work) {
        var from = context(work);
        return from == null ? work : value -> LegacyCompat.resume(from, () -> {
            work.accept(value);
            return null;
        });
    }

    public static <T, U, R> BiFunction<T, U, R> keep(BiFunction<T, U, R> work) {
        var from = context(work);
        return from == null ? work : (left, right) -> LegacyCompat.resume(from, () -> work.apply(left, right));
    }

    public static <T, U> BiConsumer<T, U> keep(BiConsumer<T, U> work) {
        var from = context(work);
        return from == null ? work : (left, right) -> LegacyCompat.resume(from, () -> {
            work.accept(left, right);
            return null;
        });
    }

    public static Runnable keep(Runnable work) {
        var from = context(work);
        return from == null ? work : () -> LegacyCompat.resume(from, () -> {
            work.run();
            return null;
        });
    }

    /** The plugin's own executor, or getMainThreadExecutor, calls the scheduler with the future's internal step. */
    public static Executor keep(Executor executor) {
        var from = executor != null && executor.getClass().getNestHost() == CraftScheduler.class
            ? LegacyCompat.context() : context(executor);
        return from == null ? executor : step -> LegacyCompat.resume(from, () -> {
            executor.execute(new Step(from.session(), step));
            return null;
        });
    }
}
