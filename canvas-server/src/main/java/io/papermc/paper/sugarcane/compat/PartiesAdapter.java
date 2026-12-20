package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Parties 3.2.9 waits on its own command pool for a cancellable pre-event. */
public final class PartiesAdapter {
    private static final String DISPATCHER = "com/alessiodp/parties/core/bukkit/events/BukkitEventDispatcher";
    private static final String EVENTS = "com.alessiodp.parties.api.events.bukkit.";
    private static final Set<String> GLOBAL = Set.of(
        EVENTS + "party.BukkitPartiesPartyPreCreateEvent",
        EVENTS + "player.BukkitPartiesPlayerPreInviteEvent",
        EVENTS + "player.BukkitPartiesPlayerPreJoinEvent",
        EVENTS + "player.BukkitPartiesPlayerPreChatEvent"
    );
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private PartiesAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("Parties".equals(meta.getName())
                && "c03014ba4e289e45891212f33b1385a616ad13611116e9b3ba2eb37445158926".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return (DISPATCHER + ".class").equals(path) && REVIEWED.contains(meta);
    }

    // Only reached from the dispatcher's off-thread, synchronous event branch.
    // The four events concern party state. No player, chunk or world ownership is implied.
    public static boolean dispatch(Object value) {
        if (!(value instanceof Event event) || event.isAsynchronous() || !GLOBAL.contains(event.getClass().getName())) {
            return false;
        }
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !session.profile.ownerAndAsync()
                || !REVIEWED.contains(session.plugin.getPluginMeta())
                || event.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()
                || !Thread.currentThread().getName().startsWith("parties-pool-")
                || TickThread.isTickThread() || Bukkit.isGlobalTickThread() || Bukkit.isStopping() || !TickRegions.hasStarted()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Parties requires a live command worker for " + event.getEventName());
        }
        CompletableFuture<Void> delivered = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().run(session.plugin, task -> {
            if (delivered.isDone()) return;
            try {
                if (!session.live() || Bukkit.isStopping()) throw new IllegalStateException("Parties disabled during dispatch");
                Bukkit.getPluginManager().callEvent(event);
                delivered.complete(null);
            } catch (Throwable failure) {
                delivered.completeExceptionally(failure);
            }
        });
        // Never let a cancelled scheduler task strand the worker at the original latch.
        // A failed delivery must throw, not return to the plugin as an accepted command.
        delivered.orTimeout(5, TimeUnit.SECONDS).join();
        return true;
    }

    static byte[] adapt(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        if (!DISPATCHER.equals(reader.getClassName())) throw new IllegalStateException("Unexpected Parties dispatcher");
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!"callEvent".equals(name) || !"(Ljava/lang/Object;)V".equals(descriptor)) return method;
                return new MethodVisitor(Opcodes.ASM9, method) {
                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.NEW && "java/util/concurrent/CountDownLatch".equals(type)) {
                            ++sites;
                            Label original = new Label();
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(PartiesAdapter.class),
                                "dispatch", "(Ljava/lang/Object;)Z", false);
                            super.visitJumpInsn(Opcodes.IFEQ, original);
                            super.visitInsn(Opcodes.RETURN);
                            super.visitLabel(original);
                            super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                        }
                        super.visitTypeInsn(opcode, type);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (sites != 1) throw new IllegalStateException("Unexpected Parties latch count: " + sites);
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
