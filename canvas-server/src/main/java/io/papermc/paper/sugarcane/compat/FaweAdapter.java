package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.bukkit.Bukkit;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Experimental FAWE 947c8c5 queue integration. Only the explicit 26.4
 * fingerprint and bridge flag select these calls. No global NMS tick alias.
 */
public final class FaweAdapter {
    private static final String PREFIX = "com/sk89q/worldedit/bukkit/adapter/impl/fawe/v26_4/";
    private static final String ACCESS = PREFIX + "PaperweightFaweWorldNativeAccess";
    private static final String PLATFORM = PREFIX + "PaperweightPlatformAdapter";
    private static final String LEVEL = "Lnet/minecraft/server/level/ServerLevel;";
    private static final String BLOCKS = PREFIX + "PaperweightGetBlocks";
    private static final String QUEUE = "com/fastasyncworldedit/bukkit/adapter/AbstractBukkitGetBlocks";
    private static final String CORE = "com/fastasyncworldedit/core/";
    private static final String TAG = CORE + "nbt/FaweCompoundTag";
    private static final String LIN = "Lorg/enginehub/linbus/tree/LinCompoundTag;";
    private static final String FUNCTION = "Ljava/util/function/Function;";
    private static final String LIGHT = "com/fastasyncworldedit/bukkit/adapter/StarlightRelighter";
    private static final String PUMP = CORE + "queue/implementation/QueueHandler";
    private static final String CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    private static final String SECTIONS = "[L" + CHUNK + "Section;";
    private static final String HANDLE = "Ljava/lang/invoke/MethodHandle;";
    private static final String BRIDGE = Type.getInternalName(FaweAdapter.class);
    private static final Set<String> PATHS = Set.of(ACCESS + ".class", BLOCKS + ".class", QUEUE + ".class", PUMP + ".class", PLATFORM + ".class", LIGHT + ".class");
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ScopedValue<LevelChunk> APPLYING = ScopedValue.newInstance();

    static final String PIN = "f080c2426a4f45b25a6907483958c4fb90c00e8cc9a17e5d853be06d08c69bae";

    private FaweAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("FastAsyncWorldEdit".equals(meta.getName()) && PIN.equals(fingerprint)) REVIEWED.add(meta);
    }

    static boolean applies(PluginMeta meta, String path) {
        return PATHS.contains(path) && REVIEWED.contains(meta);
    }

    private static LegacyCompat.Session session() {
        var session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())) {
            throw new IllegalStateException("FastAsyncWorldEdit requires its exact reviewed session");
        }
        return session;
    }

    private static void requireOwner(LevelChunk chunk) {
        if (Bukkit.isStopping() || !Bukkit.isOwnedByCurrentRegion(chunk.getLevel().getWorld(), chunk.getPos().x(), chunk.getPos().z())
                || chunk.getLevel().getChunkIfLoadedImmediately(chunk.getPos().x(), chunk.getPos().z()) != chunk) {
            throw new IllegalStateException("[SugarcaneLegacy] FAWE requires the original loaded chunk on its owner");
        }
    }

    private static <T> CompletableFuture<T> onChunk(LevelChunk chunk, Supplier<T> work) {
        var session = session();
        var world = chunk.getLevel().getWorld();
        int x = chunk.getPos().x(), z = chunk.getPos().z();
        // Expiry wins only before the owner starts. A late callback cannot
        // apply an expired write, or report a timeout halfway through one.
        CompletableFuture<Void> start = new CompletableFuture<>();
        CompletableFuture<T> result = start.thenApply(ignored -> {
            if (!session.live()) throw new IllegalStateException("FAWE disabled");
            requireOwner(chunk);
            return work.get();
        });
        if (Bukkit.isOwnedByCurrentRegion(world, x, z)) start.complete(null);
        else {
            start.orTimeout(5, TimeUnit.SECONDS);
            Bukkit.getRegionScheduler().execute(session.plugin, world, x, z, () -> start.complete(null));
        }
        return result;
    }

    // Only return already loaded chunks. Completing the future inline avoids
    // waiting on a region under FAWE's call lock or its chunk cache monitor.
    public static CompletableFuture<LevelChunk> loaded(ServerLevel level, int x, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkAtIfLoadedImmediately(x, z);
        if (chunk == null || Bukkit.isStopping()) {
            throw new IllegalStateException("[SugarcaneLegacy] FAWE requires a loaded chunk at " + x + "," + z);
        }
        return CompletableFuture.completedFuture(chunk);
    }

    public static LevelChunk direct(Level level, int x, int z) {
        return owned(loaded((ServerLevel)level, x, z).resultNow());
    }

    public static LevelChunk owned(LevelChunk chunk) {
        requireOwner(chunk);
        return chunk;
    }

    public static LevelChunkSection copy(LevelChunkSection section) {
        return section == null ? null : section.copy();
    }

    public static void copySections(Object source, int offset, Object dest, int start, int length) {
        var from = (LevelChunkSection[])source;
        var to = (LevelChunkSection[])dest;
        for (int i = 0; i < length; i++) to[start + i] = copy(from[offset + i]);
    }

    // Never request an owner callback under the plugin's section write lock.
    // updateGet also takes this lock from the owner when publishing edits.
    public static LevelChunkSection[] sections(Object receiver, boolean force, ReadWriteLock lock,
            MethodHandle get, MethodHandle put, MethodHandle load) throws Throwable {
        // FAWE fills and replaces slots under the write lock. Publish only
        // complete arrays to readers, without waiting for an owner under it.
        LevelChunkSection[] previous;
        lock.readLock().lock();
        try {
            previous = (LevelChunkSection[])get.invoke(receiver);
            if (!force && previous != null) return previous.clone();
        } finally {
            lock.readLock().unlock();
        }
        LevelChunk chunk = (LevelChunk)load.invoke(receiver);
        if (TickThread.isTickThread()) requireOwner(chunk);
        LevelChunkSection[] snapshot = onChunk(chunk, () -> {
            var source = chunk.getSections();
            var output = new LevelChunkSection[source.length];
            copySections(source, 0, output, 0, output.length);
            return output;
        }).join();
        lock.writeLock().lock();
        try {
            LevelChunkSection[] current = (LevelChunkSection[])get.invoke(receiver);
            if (current != null && current != previous) return current.clone();
            put.invoke(receiver, snapshot.clone());
            return snapshot;
        } finally {
            lock.writeLock().unlock();
        }
    }

    // FAWE normally returns a lazy view of the live block entity map. Resolve
    // both the keys and the lazy tag suppliers before leaving this owner.
    public static Map<?, ?> tiles(LevelChunk chunk, Function<Object, ?> position, Function<Object, ?> tag,
            MethodHandle resolve, MethodHandle wrap) {
        if (TickThread.isTickThread()) requireOwner(chunk);
        return onChunk(chunk, () -> {
            Map<Object, Object> snapshot = new HashMap<>();
            chunk.getBlockEntities().forEach((pos, entity) -> {
                try {
                    Object compound = resolve.invoke(tag.apply(entity));
                    snapshot.put(position.apply(pos), wrap.invoke(compound));
                } catch (Throwable failure) {
                    throw new IllegalStateException("FAWE block entity snapshot failed at " + pos, failure);
                }
            });
            return Map.copyOf(snapshot);
        }).join();
    }

    public static Future<?> write(Object receiver, Object set, Runnable finish, int key, Object value, Object level, MethodHandle call) {
        if (!(value instanceof LevelChunk chunk) || chunk.getLevel() != level) throw new IllegalStateException("Unexpected FAWE chunk");
        return onChunk(chunk, () -> {
            try {
                return ScopedValue.where(APPLYING, chunk).call(() -> {
                    try {
                        return (Future<?>)call.invoke(receiver, set, finish, key, value, level);
                    } catch (Throwable failure) {
                        throw new IllegalStateException(failure);
                    }
                });
            } catch (Exception failure) {
                throw new IllegalStateException("FAWE write failed", failure);
            }
        });
    }

    private static void region(ServerLevel level, int x, int z, Runnable action) {
        var session = session();
        var world = level.getWorld();
        Runnable guarded = () -> {
            if (!session.live() || Bukkit.isStopping()) return;
            direct(level, x, z);
            action.run();
        };
        if (Bukkit.isOwnedByCurrentRegion(world, x, z)) guarded.run();
        else Bukkit.getRegionScheduler().execute(session.plugin, world, x, z, guarded);
    }

    public static void ticket(Object executor, Runnable add, ServerLevel level, int x, int z) {
        region(level, x, z, add);
    }

    public static void refresh(ServerLevel level, int x, int z) {
        region(level, x, z, () -> level.getWorld().refreshChunk(x, z));
    }

    // Starlight takes and releases its own relight ticket. Finish the batch
    // after every owner has refreshed its visible chunk or reported failure.
    public static void relight(Set<ChunkPos> positions, Object world, Runnable next) {
        var session = session();
        ServerLevel level = (ServerLevel)world;
        var remaining = new AtomicInteger(positions.size());
        Runnable done = () -> {
            if (remaining.decrementAndGet() == 0 && session.live()) {
                LegacyCompat.submit(session, Owner.Async.INSTANCE, next, 0, -1);
            }
        };
        if (positions.isEmpty()) {
            LegacyCompat.submit(session, Owner.Async.INSTANCE, next, 0, -1);
            return;
        }
        for (ChunkPos pos : positions) {
            var scheduler = Bukkit.getRegionScheduler();
            scheduler.execute(session.plugin, level.getWorld(), pos.x(), pos.z(), () -> {
                if (!session.live()) return;
                var chunk = level.getChunkSource().getChunkAtIfLoadedImmediately(pos.x(), pos.z());
                if (chunk == null || !chunk.isLightCorrect()) {
                    session.plugin.getLogger().warning("Skipped FAWE relight for unavailable chunk " + pos);
                    done.run();
                    return;
                }
                level.getChunkSource().getLightEngine().starlight$serverRelightChunks(List.of(pos), null, count -> {
                    if (!session.live()) return;
                    // Never propagate a shutdown race into the engine's ticket cleanup.
                    try {
                        scheduler.execute(session.plugin, level.getWorld(), pos.x(), pos.z(), () -> {
                            if (!session.live()) return;
                            try {
                                requireOwner(chunk);
                                if (count != 1) throw new IllegalStateException("Incomplete FAWE relight at " + pos);
                                level.getWorld().refreshChunk(pos.x(), pos.z());
                            } finally {
                                done.run();
                            }
                        });
                    } catch (RuntimeException failure) {
                        session.plugin.getLogger().warning("Skipped FAWE relight refresh at " + pos + ": " + failure);
                    }
                });
            });
        }
    }

    public static int schedule(Object manager, Runnable pump, int period) {
        var session = session();
        if (period != 1 || pump.getClass().getClassLoader() != session.plugin.getClass().getClassLoader()) {
            throw new IllegalArgumentException("Unexpected FAWE queue task");
        }
        return LegacyCompat.submit(session, Owner.Global.INSTANCE, pump, 1, 1).getTaskId();
    }

    public static Object local(Object manager, Supplier<?> supplier) {
        requireOwner(APPLYING.get());
        return supplier.get();
    }

    public static Future<?> finish(Object receiver, List<Runnable> tasks, Runnable send, Runnable finish) {
        requireOwner(APPLYING.get());
        for (Runnable task : tasks) if (task != null) task.run();
        if (send != null) send.run();
        else if (finish != null) finish.run();
        return null;
    }

    private static MethodInsnNode bridge(String name, String descriptor) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, name, descriptor, false);
    }

    private static void clear(MethodNode method) {
        method.instructions.clear();
        method.tryCatchBlocks.clear();
        if (method.localVariables != null) method.localVariables.clear();
    }

    private static void snapshot(MethodNode method) {
        clear(method);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, BLOCKS, "forceLoadSections", "Z");
        method.visitInsn(Opcodes.IAND);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, BLOCKS, "sectionLock", "Ljava/util/concurrent/locks/ReadWriteLock;");
        method.visitLdcInsn(new Handle(Opcodes.H_GETFIELD, BLOCKS, "sections", SECTIONS, false));
        method.visitLdcInsn(new Handle(Opcodes.H_PUTFIELD, BLOCKS, "sections", SECTIONS, false));
        method.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, BLOCKS, "getChunk", "()L" + CHUNK + ";", false));
        method.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "sections",
            "(Ljava/lang/Object;ZLjava/util/concurrent/locks/ReadWriteLock;" + HANDLE.repeat(3) + ")" + SECTIONS, false);
        method.visitInsn(Opcodes.ARETURN);
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        if (!PATHS.contains(path) || !(node.name + ".class").equals(path)) throw new IllegalStateException("Unexpected FAWE class");
        int sites = 0;
        if (node.name.equals(BLOCKS)) {
            node.fields.stream().filter(f -> f.name.equals("sections")).findFirst().orElseThrow().access |= Opcodes.ACC_VOLATILE;
        }
        for (MethodNode method : node.methods) {
            if (node.name.equals(ACCESS) && method.desc.startsWith("(L" + CHUNK + ";")) {
                var guard = new InsnList();
                guard.add(new VarInsnNode(Opcodes.ALOAD, 1));
                guard.add(bridge("owned", "(L" + CHUNK + ";)L" + CHUNK + ";"));
                guard.add(new InsnNode(Opcodes.POP));
                method.instructions.insert(guard);
                sites++;
            }
            if (node.name.equals(PLATFORM) && method.name.equals("ensureLoaded")
                    && method.desc.equals("(" + LEVEL + "II)Ljava/util/concurrent/CompletableFuture;")) {
                clear(method);
                method.visitVarInsn(Opcodes.ALOAD, 0);
                method.visitVarInsn(Opcodes.ILOAD, 1);
                method.visitVarInsn(Opcodes.ILOAD, 2);
                method.instructions.add(bridge("loaded", method.desc));
                method.visitInsn(Opcodes.ARETURN);
                sites++;
                continue;
            }
            if (node.name.equals(BLOCKS) && method.name.equals("tiles") && method.desc.equals("()Ljava/util/Map;")) {
                clear(method);
                method.visitVarInsn(Opcodes.ALOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, BLOCKS, "getChunk", "()L" + CHUNK + ";", false);
                method.visitFieldInsn(Opcodes.GETSTATIC, BLOCKS, "posNms2We", FUNCTION);
                method.visitFieldInsn(Opcodes.GETSTATIC, BLOCKS, "NMS_TO_TILE", FUNCTION);
                method.visitLdcInsn(new Handle(Opcodes.H_INVOKEINTERFACE, TAG, "linTag", "()" + LIN, true));
                method.visitLdcInsn(new Handle(Opcodes.H_INVOKESTATIC, TAG, "of", "(" + LIN + ")L" + TAG + ";", true));
                method.instructions.add(bridge("tiles", "(L" + CHUNK + ";" + FUNCTION.repeat(2) + HANDLE.repeat(2) + ")Ljava/util/Map;"));
                method.visitInsn(Opcodes.ARETURN);
                sites++;
                continue;
            }
            if (node.name.equals(BLOCKS) && method.name.equals("getSections") && method.desc.equals("(Z)" + SECTIONS)) {
                snapshot(method);
                sites++;
                continue;
            }
            if (node.name.equals(BLOCKS) && method.name.equals("updateGet")) {
                // Do not retain an edited live section in the worker cache.
                var prepare = new InsnList();
                prepare.add(new VarInsnNode(Opcodes.ALOAD, 3));
                prepare.add(bridge("copy", "(L" + CHUNK + "Section;)L" + CHUNK + "Section;"));
                prepare.add(new VarInsnNode(Opcodes.ASTORE, 3));
                method.instructions.insert(prepare);
            }
            if (node.name.equals(LIGHT) && method.name.equals("fixLighting")) {
                clear(method);
                method.visitVarInsn(Opcodes.ALOAD, 0);
                method.visitVarInsn(Opcodes.ALOAD, 1);
                method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LIGHT, "convertChunkKeysToChunkPos", "(Lit/unimi/dsi/fastutil/longs/LongSet;)Ljava/util/Set;", false);
                method.visitVarInsn(Opcodes.ALOAD, 0);
                method.visitFieldInsn(Opcodes.GETFIELD, LIGHT, "serverLevel", "Ljava/lang/Object;");
                method.visitVarInsn(Opcodes.ALOAD, 2);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "relight", "(Ljava/util/Set;Ljava/lang/Object;Ljava/lang/Runnable;)V", false);
                method.visitInsn(Opcodes.RETURN);
                sites++;
                continue;
            }
            if (node.name.equals(PLATFORM) && method.name.equals("sendChunk") && method.desc.equals("(L" + CORE + "math/IntPair;" + LEVEL + "II)V")) {
                clear(method);
                method.visitVarInsn(Opcodes.ALOAD, 1);
                method.visitVarInsn(Opcodes.ILOAD, 2);
                method.visitVarInsn(Opcodes.ILOAD, 3);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "refresh", "(" + LEVEL + "II)V", false);
                method.visitInsn(Opcodes.RETURN);
                sites++;
                continue;
            }
            for (var field : method.instructions.toArray()) {
                if (node.name.equals(BLOCKS) && method.name.equals("internalCall") && field.getOpcode() == Opcodes.AASTORE
                        && field.getPrevious() instanceof VarInsnNode source && source.getOpcode() == Opcodes.ALOAD && source.var == 19
                        && source.getPrevious().getPrevious() instanceof FieldInsnNode cache && cache.name.equals("sections")) {
                    // Conflict resolution also writes directly into the section cache.
                    method.instructions.insertBefore(field, bridge("copy", "(L" + CHUNK + "Section;)L" + CHUNK + "Section;"));
                    sites++;
                } else if (node.name.equals(ACCESS) && field instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETSTATIC
                        && read.owner.equals("net/minecraft/server/MinecraftServer") && read.name.equals("currentTick") && read.desc.equals("I")) {
                    InsnList tick = new InsnList();
                    tick.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CORE + "Fawe", "instance", "()L" + CORE + "Fawe;", false));
                    tick.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, CORE + "Fawe", "getTimer", "()L" + CORE + "util/FaweTimer;", false));
                    tick.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, CORE + "util/FaweTimer", "getTick", "()J", false));
                    tick.add(new InsnNode(Opcodes.L2I));
                    method.instructions.insertBefore(read, tick);
                    method.instructions.remove(read);
                    sites++;
                } else if (field instanceof MethodInsnNode call) {
                    if (node.name.equals(ACCESS) && call.owner.equals("net/minecraft/world/level/Level")
                            && call.name.equals("getChunk") && call.desc.equals("(II)L" + CHUNK + ";")) {
                        method.instructions.set(call, bridge("direct", "(Lnet/minecraft/world/level/Level;II)L" + CHUNK + ";"));
                        sites++;
                    } else if (node.name.equals(PLATFORM) && method.name.equals("addTicket") && call.owner.equals("java/util/concurrent/Executor")
                            && call.name.equals("execute")) {
                        method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                        method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ILOAD, 1));
                        method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ILOAD, 2));
                        method.instructions.set(call, bridge("ticket", "(Ljava/lang/Object;Ljava/lang/Runnable;" + LEVEL + "II)V"));
                        sites++;
                    } else if (node.name.equals(PUMP) && method.name.equals("<init>") && call.owner.equals(CORE + "util/TaskManager")
                            && call.name.equals("repeat") && call.desc.equals("(Ljava/lang/Runnable;I)I")) {
                        method.instructions.set(call, bridge("schedule", "(Ljava/lang/Object;Ljava/lang/Runnable;I)I"));
                        sites++;
                    } else if (node.name.equals(PUMP) && method.name.equals("run") && call.owner.equals(CORE + "Fawe")
                            && call.name.equals("isMainThread") && call.desc.equals("()Z")) {
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, "org/bukkit/Bukkit", "isGlobalTickThread", "()Z", false));
                        sites++;
                    } else if (node.name.equals(QUEUE) && call.owner.equals(QUEUE) && call.name.equals("tryInternalCall")) {
                        method.instructions.insertBefore(call, new LdcInsnNode(new Handle(Opcodes.H_INVOKESPECIAL, node.name, call.name, call.desc, false)));
                        method.instructions.set(call, bridge("write", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Runnable;ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/invoke/MethodHandle;)Ljava/util/concurrent/Future;"));
                        sites++;
                    } else if (node.name.equals(BLOCKS)) {
                        if (call.name.equals("getChunk") && call.owner.equals(BLOCKS) && call.desc.equals("()L" + CHUNK + ";")) {
                            method.instructions.insert(call, bridge("owned", "(L" + CHUNK + ";)L" + CHUNK + ";"));
                            sites++;
                        } else if (method.name.equals("updateGet") && call.owner.equals("java/lang/System") && call.name.equals("arraycopy")) {
                            method.instructions.set(call, bridge("copySections", call.desc));
                            sites++;
                        } else if (method.name.equals("internalCall") && call.owner.equals(CORE + "util/TaskManager") && call.name.equals("sync")) {
                            method.instructions.set(call, bridge("local", "(Ljava/lang/Object;Ljava/util/function/Supplier;)Ljava/lang/Object;"));
                            sites++;
                        } else if (method.name.equals("internalCall") && call.name.equals("handleCallFinalizer")) {
                            method.instructions.set(call, bridge("finish", "(Ljava/lang/Object;Ljava/util/List;Ljava/lang/Runnable;Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"));
                            sites++;
                        }
                    }
                }
            }
        }
        int expected = switch (node.name) {
            case BLOCKS -> 21;
            case LIGHT -> 1;
            case PLATFORM -> 3;
            case ACCESS -> 8;
            case QUEUE, PUMP -> 2;
            default -> throw new IllegalStateException(node.name);
        };
        if (sites != expected) throw new IllegalStateException("Unexpected FAWE call sites in " + node.name);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
