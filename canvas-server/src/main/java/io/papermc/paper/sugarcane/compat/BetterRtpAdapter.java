package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** BetterRTP 3.4.2-1 uses a synchronous PaperLib fallback and mixes two owners in one callback. */
public final class BetterRtpAdapter {
    private static final String ROOT = "me/SuperRonanCraft/BetterRTP/";
    private static final String SEARCH = ROOT + "player/rtp/RTPPlayer";
    private static final String INFO = ROOT + "player/PlayerInfo";
    private static final String SEND = ROOT + "player/rtp/RTPTeleport";
    private static final String LOCATION = "Lorg/bukkit/Location;";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String SENDER = "Lorg/bukkit/command/CommandSender;";
    private static final String FUTURE = "Ljava/util/concurrent/CompletableFuture;";
    private static final String RESUME = "(" + LOCATION + SENDER + "Lorg/bukkit/Chunk;" + LOCATION + ")V";
    private static final String BRIDGE = Type.getInternalName(BetterRtpAdapter.class);
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private BetterRtpAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("BetterRTP".equals(meta.getName())
                && "8323e439394c4f6d086fd00feeef42d135d2c401ac2c7bb7ddaa0449a981c22a".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return ((SEARCH + ".class").equals(path) || (SEND + ".class").equals(path)
            || (SEND + "$1.class").equals(path) || (INFO + ".class").equals(path)) && REVIEWED.contains(meta);
    }

    // The plugin exposes a concrete HashMap. Preserve its ABI and serialize just the
    // operations used by this build's pending-transfer flag, never the transfer itself.
    public static HashMap<Player, Boolean> pending() {
        return new HashMap<>() {
            @Override public synchronized Boolean put(Player player, Boolean value) { return super.put(player, value); }
            @Override public synchronized Boolean remove(Object key) { return super.remove(key); }
            @Override public synchronized Boolean get(Object key) { return super.get(key); }
            @Override public synchronized Boolean getOrDefault(Object key, Boolean value) { return super.getOrDefault(key, value); }
            @Override public synchronized boolean containsKey(Object key) { return super.containsKey(key); }
            @Override public synchronized void clear() { super.clear(); }
        };
    }

    private static LegacyCompat.Session session() {
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Expected the reviewed BetterRTP session");
        }
        return session;
    }

    public static CompletableFuture<Chunk> load(Location location, boolean generate) {
        return location.getWorld().getChunkAtAsync(location.getBlockX() >> 4, location.getBlockZ() >> 4, generate)
            .thenApply(chunk -> {
                if (chunk == null) throw new IllegalStateException("BetterRTP could not load " + location);
                return chunk;
            });
    }

    public static CompletableFuture<Void> inspect(CompletableFuture<Chunk> loaded, Consumer<Chunk> scan, Location candidate,
                                                  Player player, Map<?, ?> pending) {
        LegacyCompat.Session session = session();
        Owner.At at = new Owner.At(candidate.getWorld(), candidate.getBlockX() >> 4, candidate.getBlockZ() >> 4);
        return loaded.thenAccept(chunk -> {
            if (!session.live()) return;
            // thenAccept can run inline on the command thread for warm chunks.
            LegacyCompat.submit(session, at, (Runnable) () -> {
                try {
                    scan.accept(chunk);
                } catch (RuntimeException | Error failure) {
                    follow(session, player, () -> pending.remove(player));
                    throw failure;
                }
            }, 1, -1);
        }).whenComplete((unused, failure) -> onFailure(session, player, pending, failure));
    }

    public static void resume(Location safe, Object request, Location candidate, CommandSender sender, Player player,
                              MethodHandle allowed, MethodHandle finish) throws Throwable {
        LegacyCompat.Session session = session();
        if (safe != null && !Bukkit.isOwnedByCurrentRegion(safe)) {
            throw new IllegalStateException("BetterRTP changed the destination region during terrain selection");
        }
        Location destination = safe != null && (boolean) allowed.invokeExact(safe) ? safe : null;
        follow(session, player, () -> {
            try {
                finish.invoke(request, candidate, sender, (Chunk) null, destination);
            } catch (Throwable failure) {
                throw new IllegalStateException("BetterRTP player continuation failed", failure);
            }
        });
    }

    private static void follow(LegacyCompat.Session session, Player player, Runnable action) {
        if (!session.live()) return;
        Runnable online = () -> {
            if (player.isOnline()) action.run();
        };
        LegacyCompat.submit(session, new Owner.Following(player), online, 1, -1);
    }

    private static void onFailure(LegacyCompat.Session session, Player player, Map<?, ?> pending, Throwable failure) {
        if (failure == null) return;
        report(session, failure);
        follow(session, player, () -> pending.remove(player));
    }

    private static void report(LegacyCompat.Session session, Throwable failure) {
        if (failure != null && session.live()) session.plugin.getLogger().log(Level.WARNING, "BetterRTP operation failed", failure);
    }

    public static CompletableFuture<Void> afterLoad(CompletableFuture<Void> loaded, Runnable send, Player player, Map<?, ?> pending) {
        LegacyCompat.Session session = session();
        return loaded.thenRun(() -> follow(session, player, send))
            .whenComplete((unused, failure) -> onFailure(session, player, pending, failure));
    }

    public static CompletableFuture<Void> afterTeleport(CompletableFuture<Boolean> moved, Runnable success, Player player,
                                                        Map<?, ?> pending) {
        LegacyCompat.Session session = session();
        return moved.handle((ok, failure) -> {
            report(session, failure);
            follow(session, player, () -> {
                if (Boolean.TRUE.equals(ok)) success.run();
                else {
                    pending.remove(player);
                    session.plugin.getLogger().warning("BetterRTP teleport did not complete for " + player.getUniqueId());
                }
            });
            return (Void) null;
        });
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        String type = reader.getClassName();
        if (!(type + ".class").equals(path)) throw new IllegalStateException("Unexpected BetterRTP class");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, next) {
                    private void pendingMap() {
                        mv.visitMethodInsn(Opcodes.INVOKESTATIC, ROOT + "BetterRTP", "getInstance", "()L" + ROOT + "BetterRTP;", false);
                        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ROOT + "BetterRTP", "getpInfo", "()L" + ROOT + "player/PlayerInfo;", false);
                        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ROOT + "player/PlayerInfo", "getRtping", "()Ljava/util/HashMap;", false);
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String descriptor) {
                        if (type.equals(INFO) && name.equals("<init>") && opcode == Opcodes.PUTFIELD && field.equals("rtping")) {
                            mv.visitInsn(Opcodes.POP);
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "pending", "()Ljava/util/HashMap;", false);
                            sites++;
                        }
                        super.visitFieldInsn(opcode, owner, field, descriptor);
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (owner.equals(ROOT + "paperlib/PaperLib") && method.equals("getChunkAtAsync")) {
                            if (name.equals("randomlyTeleport")) mv.visitInsn(Opcodes.ICONST_1);
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "load", "(" + LOCATION + "Z)" + FUTURE, false);
                        } else if (name.equals("randomlyTeleport") && method.equals("thenAccept")) {
                            mv.visitVarInsn(Opcodes.ALOAD, 3);
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitFieldInsn(Opcodes.GETFIELD, SEARCH, "p", PLAYER);
                            pendingMap();
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "inspect",
                                "(" + FUTURE + "Ljava/util/function/Consumer;" + LOCATION + PLAYER + "Ljava/util/Map;)" + FUTURE, false);
                        } else if (name.equals("lambda$randomlyTeleport$0") && method.equals("getSafeLocation")) {
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                            // The first part reads terrain. Move the remaining bytecode to an instance
                            // method with the same locals (unused Chunk at 3, safe Location at 4).
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitVarInsn(Opcodes.ALOAD, 1);
                            mv.visitVarInsn(Opcodes.ALOAD, 2);
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitFieldInsn(Opcodes.GETFIELD, SEARCH, "p", PLAYER);
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKESTATIC, SEARCH, "checkDepends", "(" + LOCATION + ")Z", false));
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKESPECIAL, SEARCH, "sugarcane$finish", RESUME, false));
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "resume", "(" + LOCATION + "Ljava/lang/Object;"
                                + LOCATION + SENDER + PLAYER + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodHandle;)V", false);
                            mv.visitInsn(Opcodes.RETURN);
                            mv.visitMaxs(0, 0);
                            mv.visitEnd();
                            mv = writer.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, "sugarcane$finish", RESUME, null, null);
                            mv.visitCode();
                            mv.visitVarInsn(Opcodes.ALOAD, 4);
                        } else if (name.equals("lambda$randomlyTeleport$0") && method.equals("checkDepends")) {
                            // Already checked on the destination owner. Invalid candidates arrive as null.
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/Objects", "nonNull", "(Ljava/lang/Object;)Z", false);
                        } else if (name.equals("sendPlayer") && method.equals("thenRun")) {
                            mv.visitVarInsn(Opcodes.ALOAD, 2);
                            pendingMap();
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "afterLoad",
                                "(" + FUTURE + "Ljava/lang/Runnable;" + PLAYER + "Ljava/util/Map;)" + FUTURE, false);
                        } else if (name.equals("run") && method.equals("teleportAsync")) {
                            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "org/bukkit/entity/Entity", "teleportAsync",
                                "(" + LOCATION + ")" + FUTURE, true);
                        } else if (name.equals("run") && method.equals("thenRun")) {
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitFieldInsn(Opcodes.GETFIELD, type, "val$p", PLAYER);
                            pendingMap();
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "afterTeleport",
                                "(" + FUTURE + "Ljava/lang/Runnable;" + PLAYER + "Ljava/util/Map;)" + FUTURE, false);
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
                if (sites != (type.equals(SEARCH) ? 4 : type.equals(INFO) ? 1 : 2)) throw new IllegalStateException("Unexpected BetterRTP adapter sites: " + sites);
                super.visitEnd();
            }
        }, ClassReader.EXPAND_FRAMES | ClassReader.SKIP_DEBUG);
        return writer.toByteArray();
    }
}
