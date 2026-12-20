package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** TradePro 2.4 loads its configuration on a private TaskChain worker during enable. */
public final class TradeProAdapter {
    private static final String PACKAGE = "com/jaketheman/tradepro/shaded/taskchain/";
    private static final String CHAIN = PACKAGE + "TaskChain";
    private static final String TRADE = "com/jaketheman/tradepro/trade/Trade";
    private static final String PLAYERS = "(Lorg/bukkit/entity/Player;Lorg/bukkit/entity/Player;)V";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ScopedValue<LegacyCompat.Session> ENABLING = ScopedValue.newInstance();

    private TradeProAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("TradePro".equals(meta.getName())
                && "9b27a4f63b6a9f686d4ccd5f9019e7de8fa7e97864ca76499b141df55dfbff03".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static void enable(LegacyCompat.Session session) {
        if (REVIEWED.contains(session.plugin.getPluginMeta())) {
            ScopedValue.where(ENABLING, session).run(() -> session.plugin.setEnabled(true));
        } else {
            session.plugin.setEnabled(true);
        }
    }

    // Preserve the plugin's private queue, error handling and callback order. Only the
    // configuration chain posted directly during enable can carry the original session.
    public static Runnable capture(Runnable work) {
        if (!ENABLING.isBound()) return work;
        LegacyCompat.Session session = ENABLING.get();
        if (work.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()) return work;
        return () -> LegacyCompat.runStartupWorker(session, work);
    }

    static boolean applies(PluginMeta meta, String path) {
        return ((CHAIN + ".class").equals(path) || (TRADE + ".class").equals(path)) && REVIEWED.contains(meta);
    }

    public static void requireSharedOwner(Player first, Player second) {
        if (!Bukkit.isOwnedByCurrentRegion(first) || !Bukkit.isOwnedByCurrentRegion(second)
                || !first.isOnline() || !second.isOnline()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] TradePro needs both players online on the same region to begin a trade");
        }
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        boolean trade = (TRADE + ".class").equals(path);
        if (!(trade ? TRADE : CHAIN).equals(reader.getClassName())) throw new IllegalStateException("Unexpected TradePro class");
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
                if (trade) {
                    if (!name.equals("<init>") || !desc.equals(PLAYERS)) return next;
                    return new MethodVisitor(Opcodes.ASM9, next) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            mv.visitVarInsn(Opcodes.ALOAD, 1);
                            mv.visitVarInsn(Opcodes.ALOAD, 2);
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(TradeProAdapter.class),
                                "requireSharedOwner", PLAYERS, false);
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                            // Between creating the inventories and opening them, the plugin reads
                            // permissions and configures its extras. No blocking I/O in this step.
                            if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals(CHAIN) && method.equals("async")
                                    && descriptor.equals("(L" + CHAIN + "Tasks$GenericTask;)L" + CHAIN + ";")) {
                                method = "sync";
                                sites++;
                            }
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                        }
                    };
                }
                if (!name.equals("nextTask") || !desc.equals("()V")) return next;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEINTERFACE && owner.equals(PACKAGE + "GameInterface")
                                && method.equals("postAsync") && descriptor.equals("(Ljava/lang/Runnable;)V")) {
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(TradeProAdapter.class), "capture",
                                "(Ljava/lang/Runnable;)Ljava/lang/Runnable;", false);
                            sites++;
                        }
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (sites != 1) throw new IllegalStateException("Unexpected TradePro adapter site count: " + sites);
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
