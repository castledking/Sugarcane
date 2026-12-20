package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Narrow call-site adapters for exact, admitted builds. Commands still pass through plugin parsing and permissions. */
public final class LegacyTravel {
    private static final Map<PluginMeta, Boolean> ESSENTIALS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<PluginMeta, Boolean> SPAWN = Collections.synchronizedMap(new WeakHashMap<>());
    private static final String JOIN = "com/earth2me/essentials/spawn/EssentialsSpawnPlayerListener";
    private static final String RANDOM = "com/earth2me/essentials/RandomTeleport.class";
    private static final String TPR = "com/earth2me/essentials/commands/Commandtpr.class";
    private static final String ASYNC = "com/earth2me/essentials/AsyncTeleport.class";
    private static final String LOCATION = "com/earth2me/essentials/utils/LocationUtil.class";
    private static final String PAPER_LIB = "com/earth2me/essentials/paperlib/PaperLib";
    private static final String CREATE = "org/mvplugins/multiverse/core/commands/CreateCommand.class";
    private static final String FUTURE = "java/util/concurrent/CompletableFuture";

    private static final ScopedValue<Boolean> TERRAIN_CHECK = ScopedValue.newInstance();

    private LegacyTravel() {}

    static boolean checkingTerrain() {
        return TERRAIN_CHECK.isBound();
    }

    static void review(PluginMeta plugin, String fingerprint) {
        if ("Essentials".equals(plugin.getName()) && "b5ae41f3172db314213bc5ebfece3d1a93aeb9cc8a4693175d76c2cd4f3caefe".equals(fingerprint)) {
            ESSENTIALS.put(plugin, true);
        } else if ("EssentialsSpawn".equals(plugin.getName())
                && "a8a225cfd6576416cc49d22c8a19e308762b9a2a713997c2d3f8d437056ed164".equals(fingerprint)) {
            SPAWN.put(plugin, true);
        }
    }

    public static byte[] adapt(PluginMeta plugin, String path, byte[] bytes) {
        if ((JOIN + ".class").equals(path) && SPAWN.containsKey(plugin)) return adaptJoin(bytes);
        boolean create = CREATE.equals(path) && MultiverseSpawn.enabled(plugin);
        if (!create && !((ASYNC.equals(path) || LOCATION.equals(path) || RANDOM.equals(path) || TPR.equals(path)) && ESSENTIALS.containsKey(plugin))) {
            return MultiverseSpawn.adapt(plugin, path, bytes);
        }
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (RANDOM.equals(path) && name.equals("getCenter")) {
                    return new Adapter(next) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                            if (owner.equals("org/bukkit/World") && method.equals("getHighestBlockYAt") && desc.equals("(Lorg/bukkit/Location;)I")) {
                                call("centerHeight", World.class, Location.class);
                            } else {
                                super.visitMethodInsn(opcode, owner, method, desc, itf);
                            }
                        }
                    };
                }
                if (RANDOM.equals(path) && name.equals("calculateRandomLocation")) {
                    return new Adapter(next) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                            if (owner.equals(PAPER_LIB) && method.equals("getChunkAtAsync")) {
                                call("loadDestination", Location.class);
                            } else if (owner.equals(FUTURE) && method.equals("thenAccept")) {
                                mv.visitVarInsn(ALOAD, 0);
                                mv.visitVarInsn(ALOAD, 6); // result of calculateRandomLocation
                                call("randomTerrain", CompletableFuture.class, Consumer.class, Object.class, CompletableFuture.class);
                            } else {
                                super.visitMethodInsn(opcode, owner, method, desc, itf);
                            }
                        }
                    };
                }
                if (TPR.equals(path) && name.equals("run")) {
                    return new Adapter(next) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                            if (owner.equals(FUTURE) && method.equals("thenAccept")) {
                                // Target User in the player and console command overloads respectively.
                                mv.visitVarInsn(ALOAD, descriptor.contains("/essentials/User;") ? 8 : 6);
                                mv.visitMethodInsn(INVOKEINTERFACE, "net/ess3/api/IUser", "getBase", "()Lorg/bukkit/entity/Player;", true);
                                mv.visitVarInsn(ALOAD, 0);
                                call("finishRandom", CompletableFuture.class, Consumer.class, Player.class, Object.class);
                            } else {
                                super.visitMethodInsn(opcode, owner, method, desc, itf);
                            }
                        }
                    };
                }
                if (LOCATION.equals(path) && (name.equals("isBlockUnsafeForUser") || name.equals("getSafeDestination"))) {
                    return new Adapter(next) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                            if (owner.equals("org/bukkit/entity/Player") && method.equals("isOnline") && desc.equals("()Z")) {
                                call("canUseFlightExemption", Player.class);
                            } else {
                                super.visitMethodInsn(opcode, owner, method, desc, itf);
                            }
                        }
                    };
                }
                if (create && name.equals("onCreateCommand")) return new CreateVisitor(next);
                if (!create && ((name.equals("teleport") && descriptor.startsWith("(Lnet/ess3/api/IUser;Lcom/earth2me/essentials/ITarget;"))
                        || name.equals("teleportOther"))) {
                    return new ImmediateVisitor(next, name.equals("teleportOther"));
                }
                if (!create && (name.equals("nowAsync") || name.equals("lambda$nowAsync$3"))) {
                    return new TravelVisitor(next, name.equals("nowAsync"));
                }
                return next;
            }
        }, 0);
        return writer.toByteArray();
    }

    // Backup.startTask() passes the Backup instance itself and the same minute
    // interval for both arguments. Its save commands use the global console.
    static boolean backupTimer(PluginMeta plugin, Object callback, long delay, long period) {
        return delay >= 1200 && delay == period && delay % 1200 == 0
            && callback.getClass().getName().equals("com.earth2me.essentials.Backup")
            && ESSENTIALS.containsKey(plugin);
    }

    static boolean spawnPair(PluginMeta spawn, PluginMeta core) {
        return SPAWN.containsKey(spawn) && ESSENTIALS.containsKey(core);
    }

    // The add-on passes its own lambdas through the core plugin's scheduler.
    // Its first lambda only calls delayedJoin(player), which immediately reads
    // player state. Keep all four submissions with the add-on and player.
    private static byte[] adaptJoin(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        if (!reader.getClassName().equals(JOIN)) throw new IllegalStateException("Unexpected EssentialsSpawn listener");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int joinSites;
            private int delayedSites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
                boolean join = name.equals("onPlayerJoin") && desc.equals("(Lorg/bukkit/event/player/PlayerJoinEvent;)V");
                if (!join && !(name.equals("delayedJoin") && desc.equals("(Lorg/bukkit/entity/Player;)V"))) return next;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEINTERFACE && owner.equals("net/ess3/api/IEssentials")) {
                            if (join && method.equals("runTaskAsynchronously")
                                    && descriptor.equals("(Ljava/lang/Runnable;)Lorg/bukkit/scheduler/BukkitTask;")) {
                                joinSites++;
                                mv.visitInsn(Opcodes.LCONST_1);
                            } else if (!join && method.equals("scheduleSyncDelayedTask")
                                    && (descriptor.equals("(Ljava/lang/Runnable;)I") || descriptor.equals("(Ljava/lang/Runnable;J)I"))) {
                                delayedSites++;
                                if (descriptor.endsWith(";)I")) mv.visitInsn(Opcodes.LCONST_1);
                            } else {
                                super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                                return;
                            }
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(LegacyCompat.class), "spawnJoin",
                                "(Ljava/lang/Object;Ljava/lang/Runnable;J)Lorg/bukkit/scheduler/BukkitTask;", false);
                            if (!join) mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "org/bukkit/scheduler/BukkitTask", "getTaskId", "()I", true);
                            return;
                        }
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (joinSites != 1 || delayedSites != 3) throw new IllegalStateException("Unexpected EssentialsSpawn scheduling sites");
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }

    private abstract static class Adapter extends MethodVisitor implements Opcodes {
        Adapter(MethodVisitor next) { super(ASM9, next); }

        void call(String name, Class<?>... args) {
            try {
                mv.visitMethodInsn(INVOKESTATIC, Type.getInternalName(LegacyTravel.class), name,
                    Type.getMethodDescriptor(LegacyTravel.class.getMethod(name, args)), false);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        }
    }

    // Keep the prepared world options and both original callbacks on the stack until onFailure.
    private static final class CreateVisitor extends Adapter {
        private Handle create;
        private Handle success;

        CreateVisitor(MethodVisitor next) { super(next); }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
            if (owner.endsWith("/world/WorldManager") && name.equals("createWorld")) {
                create = new Handle(H_INVOKEVIRTUAL, owner, name, desc, false);
            } else if (create != null && name.equals("onSuccess")) {
                success = new Handle(H_INVOKEINTERFACE, owner, name, desc, true);
            } else if (success != null && name.equals("onFailure")) {
                mv.visitVarInsn(ALOAD, 1);
                mv.visitMethodInsn(INVOKEVIRTUAL, "org/mvplugins/multiverse/core/command/MVCommandIssuer",
                    "getIssuer", "()Lorg/bukkit/command/CommandSender;", false);
                mv.visitLdcInsn(create);
                mv.visitLdcInsn(success);
                mv.visitLdcInsn(new Handle(H_INVOKEINTERFACE, owner, name, desc, true));
                call("createWorld", Object.class, Object.class, Consumer.class, Consumer.class,
                    CommandSender.class, MethodHandle.class, MethodHandle.class, MethodHandle.class);
                mv.visitInsn(ACONST_NULL); // original expression result is discarded
            } else {
                super.visitMethodInsn(opcode, owner, name, desc, itf);
            }
        }
    }

    public static void createWorld(Object manager, Object options, Consumer<?> success, Consumer<?> failure,
                                   CommandSender sender, MethodHandle create, MethodHandle onSuccess, MethodHandle onFailure) {
        JavaPlugin plugin = JavaPlugin.getProvidingPlugin(manager.getClass());
        Runnable submit = () -> {
            if (!plugin.isEnabled()) return;
            try {
                Object result = create.invoke(manager, options);
                Runnable respond = () -> {
                    try {
                        onSuccess.invoke(result, success);
                        onFailure.invoke(result, failure);
                    } catch (Throwable error) {
                        throw new IllegalStateException("Multiverse create callback failed", error);
                    }
                };
                if (sender instanceof Player player) player.getScheduler().run(plugin, ignored -> respond.run(), null);
                else respond.run();
            } catch (Throwable error) {
                throw new IllegalStateException("Multiverse create failed", error);
            }
        };
        if (Bukkit.isGlobalTickThread()) submit.run();
        else Bukkit.getGlobalRegionScheduler().execute(plugin, submit);
    }

    // The zero-delay path pays and completes true immediately after nowAsync returns.
    // Bind the original trade to actual arrival instead, preserving the early cancellation branches.
    private static final class ImmediateVisitor extends Adapter {
        private final boolean other;
        private boolean submitted;

        ImmediateVisitor(MethodVisitor next, boolean other) { super(next); this.other = other; }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
            if (name.equals("nowAsync")) {
                int trade = other ? 10 : 9;
                if (other) {
                    mv.visitVarInsn(ALOAD, 1);
                } else {
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, owner, "teleportOwner", "Lnet/ess3/api/IUser;");
                }
                mv.visitVarInsn(ALOAD, trade);
                mv.visitLdcInsn(new Handle(H_INVOKEINTERFACE, "net/ess3/api/IUser", "getBase", "()Lorg/bukkit/entity/Player;", true));
                mv.visitLdcInsn(new Handle(H_INVOKEVIRTUAL, "com/earth2me/essentials/Trade", "charge",
                    "(Lnet/ess3/api/IUser;Ljava/util/concurrent/CompletableFuture;)V", false));
                mv.visitLdcInsn(new Handle(H_INVOKEVIRTUAL, owner, name, desc, false));
                mv.visitLdcInsn(new Handle(H_NEWINVOKESPECIAL, "com/earth2me/essentials/LocationTarget",
                    "<init>", "(Lorg/bukkit/Location;)V", false));
                call("start", Object.class, Object.class, Object.class, TeleportCause.class, CompletableFuture.class,
                    Object.class, Object.class, MethodHandle.class, MethodHandle.class, MethodHandle.class, MethodHandle.class);
                mv.visitInsn(ACONST_NULL);
                mv.visitVarInsn(ASTORE, trade); // original null guard skips the inline charge
                submitted = true;
            } else if (submitted && owner.equals(FUTURE) && name.equals("complete")) {
                mv.visitInsn(POP2);
                mv.visitInsn(ICONST_0);
                submitted = false;
            } else {
                super.visitMethodInsn(opcode, owner, name, desc, itf);
            }
        }
    }

    public static void start(Object service, Object user, Object target, TeleportCause cause, CompletableFuture<Boolean> result,
                             Object payer, Object trade, MethodHandle player, MethodHandle charge, MethodHandle now,
                             MethodHandle locationTarget) throws Throwable {
        JavaPlugin plugin = JavaPlugin.getProvidingPlugin(service.getClass());
        Player mover = (Player) player.invoke(user);
        Player actor = payer == null ? mover : (Player) player.invoke(payer);
        CompletableFuture<Boolean> arrival = new CompletableFuture<>();
        arrival.whenComplete((ok, failure) -> owned(plugin, actor, result, () -> {
            if (failure != null) {
                result.completeExceptionally(failure);
            } else {
                if (Boolean.TRUE.equals(ok) && trade != null && payer != null) charge.invoke(trade, payer, result);
                result.complete(Boolean.TRUE.equals(ok));
            }
        }));
        // PlayerTarget stores a UUID and otherwise reads the destination player on the mover's thread.
        // Snapshot that position on its owner before starting the mover's pre-teleport checks.
        if (target.getClass().getName().equals("com.earth2me.essentials.PlayerTarget")) {
            var lookup = MethodHandles.privateLookupIn(target.getClass(), MethodHandles.lookup());
            UUID id = (UUID) lookup.findGetter(target.getClass(), "uuid", UUID.class).invoke(target);
            Player destination = Bukkit.getPlayer(id);
            if (destination == null) {
                arrival.complete(false);
                return;
            }
            owned(plugin, destination, arrival, () -> {
                Object fixed = locationTarget.invoke(destination.getLocation());
                owned(plugin, mover, arrival, () -> now.invoke(service, user, fixed, cause, arrival));
            });
        } else {
            owned(plugin, mover, arrival, () -> now.invoke(service, user, target, cause, arrival));
        }
    }

    @FunctionalInterface
    private interface Action { void run() throws Throwable; }

    private static void owned(JavaPlugin plugin, Player player, CompletableFuture<Boolean> result, Action action) {
        Runnable run = () -> {
            try {
                if (player.isOnline() && plugin.isEnabled()) action.run();
                else result.complete(false);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
                if (failure instanceof Error error) throw error;
            }
        };
        if (Bukkit.isOwnedByCurrentRegion(player)) run.run();
        else if (!player.getScheduler().execute(plugin, run, () -> result.complete(false), 1L)) result.complete(false);
    }

    private static final class TravelVisitor extends Adapter {
        private final boolean prepare;

        TravelVisitor(MethodVisitor next, boolean prepare) { super(next); this.prepare = prepare; }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
            if (prepare && owner.equals(PAPER_LIB) && name.equals("getChunkAtAsync")) {
                mv.visitMethodInsn(INVOKEINTERFACE, "org/bukkit/World", name, "(IIZZ)Ljava/util/concurrent/CompletableFuture;", true);
            } else if (prepare && owner.equals(FUTURE) && name.equals("thenAccept")) {
                mv.visitVarInsn(ALOAD, 0);
                call("checkTerrain", CompletableFuture.class, Consumer.class, Object.class);
            } else if (!prepare && ((owner.equals(PAPER_LIB) && name.equals("teleportAsync"))
                    || (owner.equals("org/bukkit/entity/Player") && name.equals("teleport")))) {
                mv.visitVarInsn(ALOAD, 4); // original Essentials result future
                call("transfer", Entity.class, Location.class, TeleportCause.class, CompletableFuture.class);
                mv.visitInsn(ACONST_NULL); // original expression result is discarded
            } else if (!prepare && owner.equals(FUTURE) && name.equals("complete")) {
                // The stock callback unconditionally completes true after queuing. Only transfer may complete it.
                mv.visitInsn(POP2);
                mv.visitInsn(ICONST_0);
            } else {
                super.visitMethodInsn(opcode, owner, name, desc, itf);
            }
        }
    }

    // LocationUtil's optional flight shortcut reads game mode and may call setFlying.
    // On a remote destination fall through to its ordinary safe-ground search instead.
    public static boolean canUseFlightExemption(Player player) {
        return (!checkingTerrain() || Bukkit.isOwnedByCurrentRegion(player)) && player.isOnline();
    }

    private record Center(World world, int x, int z, int height) {}
    private static final ScopedValue<Center> CENTER = ScopedValue.newInstance();

    // On a fresh install Essentials initializes the missing center from the first world's
    // border. Capture that one height on its region, then run all command logic on the
    // sender. The snapshot cannot answer another coordinate or escape this invocation.
    static boolean prepareRandom(JavaPlugin plugin, CommandSender sender, Runnable command) {
        if (!ESSENTIALS.containsKey(plugin.getPluginMeta()) || !(sender instanceof Player player)
                || !player.hasPermission("essentials.tpr")) return false;
        World world = Bukkit.getWorlds().getFirst();
        Location center = world.getWorldBorder().getCenter();
        if (Bukkit.isOwnedByCurrentRegion(center)) return false;
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        done.whenComplete((ignored, error) -> {
            if (error != null) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "[SugarcaneLegacy] Could not prepare /tpr", error);
            }
        });
        checkTerrain(loadDestination(center), chunk -> {
            Center snapshot = new Center(world, center.getBlockX(), center.getBlockZ(), world.getHighestBlockYAt(center));
            owned(plugin, player, done, () -> {
                ScopedValue.where(CENTER, snapshot).run(command);
                done.complete(true);
            });
        }, plugin).exceptionally(error -> {
            done.completeExceptionally(error);
            return null;
        });
        return true;
    }

    public static int centerHeight(World world, Location center) {
        Center snapshot = CENTER.isBound() ? CENTER.get() : null;
        if (snapshot != null && snapshot.world == world && snapshot.x == center.getBlockX() && snapshot.z == center.getBlockZ()) {
            return snapshot.height;
        }
        return world.getHighestBlockYAt(center);
    }

    public static CompletableFuture<Chunk> loadDestination(Location destination) {
        return destination.getWorld().getChunkAtAsync(destination);
    }

    public static CompletableFuture<Void> randomTerrain(CompletableFuture<Chunk> loading, Consumer<Chunk> check,
                                                         Object source, CompletableFuture<Location> result) {
        return checkTerrain(loading, check, source).whenComplete((ignored, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
                JavaPlugin.getProvidingPlugin(source.getClass()).getLogger().log(java.util.logging.Level.WARNING,
                    "[SugarcaneLegacy] Random destination lookup failed", error);
            }
        });
    }

    public static CompletableFuture<Void> finishRandom(CompletableFuture<Location> location, Consumer<Location> callback,
                                                        Player target, Object command) {
        JavaPlugin plugin = JavaPlugin.getProvidingPlugin(command.getClass());
        return location.thenCompose(destination -> {
            CompletableFuture<Boolean> done = new CompletableFuture<>();
            owned(plugin, target, done, () -> {
                callback.accept(destination);
                done.complete(true);
            });
            return done.<Void>thenApply(ignored -> null);
        });
    }

    public static CompletableFuture<Void> checkTerrain(CompletableFuture<Chunk> loading, Consumer<Chunk> check, Object source) {
        JavaPlugin plugin = JavaPlugin.getProvidingPlugin(source.getClass());
        return loading.thenCompose(chunk -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            Bukkit.getRegionScheduler().execute(plugin, chunk.getWorld(), chunk.getX(), chunk.getZ(), () -> {
                try {
                    ScopedValue.where(TERRAIN_CHECK, true).run(() -> check.accept(chunk));
                    done.complete(null);
                } catch (RuntimeException ex) {
                    done.completeExceptionally(ex);
                }
            });
            return done;
        });
    }

    public static void transfer(Entity entity, Location target, TeleportCause cause, CompletableFuture<Boolean> result) {
        if (result.isDone()) return;
        if (entity instanceof Player player && !player.isOnline()) {
            result.complete(false);
            return;
        }
        entity.teleportAsync(target, cause).whenComplete((arrived, error) -> {
            if (error != null) result.completeExceptionally(error);
            else result.complete(Boolean.TRUE.equals(arrived));
        });
    }
}
