package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Local-file joins and menu tracking in two exact builds by Ajneb97. */
public final class AjnebAdapter {
    private static final String KITS = "pk/ajneb97/";
    private static final String CODEX = "cx/ajneb97/";
    private static final String INVENTORIES = "managers/InventoryManager";
    private static final String DATA = "managers/PlayerDataManager";
    private static final String UPDATE = KITS + "tasks/InventoryUpdateTaskManager";
    private static final String ACTIONS = CODEX + "utils/ActionUtils";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String BRIDGE = Type.getInternalName(AjnebAdapter.class);
    private static final Map<PluginMeta, String> REVIEWED = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ScopedValue<Object> UPDATING = ScopedValue.newInstance();

    private AjnebAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("PlayerKits2".equals(meta.getName())
                && "bd8e2dbafa1bcc340bae7b331525ab57d582b5fb6343676d670c29a2e5265a22".equals(fingerprint)) {
            REVIEWED.put(meta, KITS);
        } else if ("Codex".equals(meta.getName())
                && "ebf5dcb73a5af39300f7aa8a31999b822f916174612371793abaa1ac900cf78a".equals(fingerprint)) {
            REVIEWED.put(meta, CODEX);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        if (!path.startsWith(KITS) && !path.startsWith(CODEX)) return false;
        String root = REVIEWED.get(meta);
        return root != null && path.startsWith(root) && (path.equals(root + INVENTORIES + ".class")
            || path.equals(root + DATA + ".class") || path.equals(UPDATE + ".class")
            || (path.equals(ACTIONS + ".class") && LegacyProfiles.codexXp()));
    }

    private static LegacyCompat.Session session() {
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.containsKey(session.plugin.getPluginMeta())) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Expected a reviewed PlayerKits2 or Codex session");
        }
        return session;
    }

    // The async YAML load retains its original callback and Player instance, even on reconnect.
    public static void join(Object manager, Player player, Object data, MethodHandle callback) {
        LegacyCompat.Session session = session();
        Runnable apply = () -> {
            if (!player.isOnline()) return;
            try {
                callback.invoke(manager, player, data);
            } catch (Throwable failure) {
                throw new IllegalStateException("Could not apply player data", failure);
            }
        };
        LegacyCompat.submit(session, new Owner.Following(player), apply, 1, -1);
    }

    // Lookup and removal lock this same manager. Never hold it across inventory events.
    public static <T> boolean add(ArrayList<T> viewers, T entry, Object manager) {
        synchronized (manager) {
            return viewers.add(entry);
        }
    }

    // The global 20-tick task only takes a snapshot. Run the plugin's original loop
    // for one viewer on their owner, skipping windows closed or replaced in transit.
    public static ArrayList<?> refresh(Object manager, ArrayList<?> viewers, Object updater, MethodHandle playerOf, MethodHandle execute)
            throws Throwable {
        if (UPDATING.isBound()) {
            Object active = UPDATING.get();
            ArrayList<Object> current = new ArrayList<>(1);
            synchronized (manager) {
                for (Object entry : viewers) {
                    if (entry == active) {
                        current.add(entry);
                        break;
                    }
                }
            }
            return current;
        }
        LegacyCompat.Session session = session();
        Object[] snapshot;
        synchronized (manager) {
            snapshot = viewers.toArray();
        }
        for (Object entry : snapshot) {
            Player player = (Player) playerOf.invoke(entry);
            Runnable refresh = () -> {
                if (!player.isOnline()) return;
                ScopedValue.where(UPDATING, entry).run(() -> {
                    try {
                        execute.invoke(updater);
                    } catch (Throwable failure) {
                        throw new IllegalStateException("Could not refresh PlayerKits2 menu", failure);
                    }
                });
            };
            LegacyCompat.submit(session, new Owner.Following(player), refresh, 1, -1);
        }
        return new ArrayList<>();
    }

    static boolean stockReward(String template, String expanded, String player) {
        return "console_command: xp give %player% 50".equals(template) && ("xp give " + player + " 50").equals(expanded);
    }

    // Codex ships an Essentials-style /xp give, which vanilla 26.4 cannot parse.
    // Explicit opt-in maps that one literal action to points. Keep all other commands unchanged.
    public static void reward(String expanded, Player player, String template, MethodHandle original) throws Throwable {
        if (!stockReward(template, expanded, player.getName())) {
            original.invokeExact(expanded);
            return;
        }
        LegacyCompat.Session session = session();
        if (!Bukkit.isOwnedByCurrentRegion(player) || !player.isOnline()) {
            throw LegacyCompat.denied(session, "Codex XP reward", new Owner.Following(player), "requires the online recipient's owner");
        }
        player.giveExp(50);
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        String type = reader.getClassName();
        if (!(type + ".class").equals(path)) throw new IllegalStateException("Unexpected Ajneb class");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        boolean menus = type.endsWith(INVENTORIES);
        boolean data = type.endsWith(DATA);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                if (menus && (name.equals("getInventoryPlayer") || name.equals("removeInventoryPlayer"))) {
                    access |= Opcodes.ACC_SYNCHRONIZED;
                    sites++;
                }
                if (data && name.equals(type.startsWith(KITS) ? "lambda$manageJoin$2" : "lambda$manageJoin$1")) {
                    MethodVisitor bridge = super.visitMethod(access, name, desc, signature, exceptions);
                    bridge.visitCode();
                    for (int i = 0; i < 3; i++) bridge.visitVarInsn(Opcodes.ALOAD, i);
                    name = "sugarcane$applyData";
                    bridge.visitLdcInsn(new Handle(Opcodes.H_INVOKESPECIAL, type, name, desc, false));
                    bridge.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "join",
                        "(Ljava/lang/Object;" + PLAYER + "Ljava/lang/Object;Ljava/lang/invoke/MethodHandle;)V", false);
                    bridge.visitInsn(Opcodes.RETURN);
                    bridge.visitMaxs(0, 0);
                    bridge.visitEnd();
                    sites++;
                    return super.visitMethod(access, name, desc, signature, exceptions);
                }
                return visitor(super.visitMethod(access, name, desc, signature, exceptions), name);
            }

            private MethodVisitor visitor(MethodVisitor next, String name) {
                boolean maps = data && name.equals("<init>");
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitTypeInsn(int opcode, String target) {
                        if (maps && opcode == Opcodes.NEW && target.equals("java/util/HashMap")) {
                            target = "java/util/concurrent/ConcurrentHashMap";
                            sites++;
                        }
                        super.visitTypeInsn(opcode, target);
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (maps && owner.equals("java/util/HashMap") && method.equals("<init>")) {
                            super.visitMethodInsn(opcode, "java/util/concurrent/ConcurrentHashMap", method, descriptor, itf);
                        } else if (menus && name.equals("openInventory") && owner.equals("java/util/ArrayList") && method.equals("add")) {
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "add",
                                "(Ljava/util/ArrayList;Ljava/lang/Object;Ljava/lang/Object;)Z", false);
                        } else if (type.equals(UPDATE) && name.equals("execute") && owner.equals(KITS + INVENTORIES)
                                && method.equals("getPlayers")) {
                            mv.visitInsn(Opcodes.DUP); // keep the inventory manager for snapshot locking
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, KITS + "model/inventory/InventoryPlayer",
                                "getPlayer", "()" + PLAYER, false));
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, UPDATE, "execute", "()V", false));
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "refresh",
                                "(Ljava/lang/Object;Ljava/util/ArrayList;Ljava/lang/Object;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodHandle;)Ljava/util/ArrayList;", false);
                        } else if (type.equals(ACTIONS) && name.equals("executeAction") && owner.equals(ACTIONS)
                                && method.equals("consoleCommand") && descriptor.equals("(Ljava/lang/String;)V")) {
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitVarInsn(Opcodes.ALOAD, 1);
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKESTATIC, owner, method, descriptor, false));
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "reward",
                                "(Ljava/lang/String;" + PLAYER + "Ljava/lang/String;Ljava/lang/invoke/MethodHandle;)V", false);
                        } else {
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                            return;
                        }
                        sites++;
                    }
                };
            }

            @Override
            public void visitEnd() {
                int expected = menus ? 3 : data ? 5 : 1;
                if (sites != expected) throw new IllegalStateException("Unexpected Ajneb sites for " + type + ": " + sites);
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
