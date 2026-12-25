package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.inventory.CraftInventoryCustom;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * OneBlock 1.6.3. One timer refills every player's block, and joining builds an island in a region nobody stands in.
 * Send each player's turn to that player, and each island edit to the island. Nothing here waits for another region.
 */
public final class OneBlockAdapter {
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final String MAIN = "oneblock/OneBlock";
    private static final String COMMAND = "oneblock/CommandHandler";
    private static final String TASK = "oneblock/tasks/IslandBlockGenTask";
    private static final String MENUS = "oneblock/gui/GUI";
    private static final String CACHE = "oneblock/PlayerCache";
    private static final String ISLAND = "oneblock/Island";
    private static final Set<String> CLASSES = Set.of(MAIN + ".class", COMMAND + ".class", TASK + ".class", MENUS + ".class");

    private static final String SELF = Type.getInternalName(OneBlockAdapter.class);
    private static final String HANDLE = "Ljava/lang/invoke/MethodHandle;";
    private static final String TIMER = "(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;JJ)Lorg/bukkit/scheduler/BukkitTask;";
    private static final String GENERATE = "(IIILorg/bukkit/entity/Player;Lorg/bukkit/block/Block;)V";
    private static final String EXECUTE = "(Lorg/bukkit/command/CommandSender;Lorg/bukkit/command/Command;Ljava/lang/String;[Ljava/lang/String;)Z";
    private static final String PLUGIN_COMMAND = "sugarcane$onCommand";
    private static final String ALONE = "sugarcane$takeIsland";

    private record Turn(Player player, int[] island) {}

    private static final ScopedValue<Turn> TURN = ScopedValue.newInstance();
    /** The island this command is still building elsewhere. Only the teleport that follows it reads this. */
    private static final ThreadLocal<CompletableFuture<Void>> BUILDING = new ThreadLocal<>();

    private OneBlockAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("Oneblock".equals(meta.getName())
                && "8b7d9e43db108b542dbc6cce40a3fb4018096b3b1d6f8a72037f49d30cb86dcb".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return CLASSES.contains(path) && REVIEWED.contains(meta);
    }

    private static LegacyCompat.Session session() {
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] OneBlock requires its reviewed build");
        }
        return session;
    }

    /** The plugin starts this from an async timer once its world exists, or from a command. Both mean the same timer. */
    public static BukkitTask timer(BukkitScheduler scheduler, Plugin plugin, Runnable generator, long delay, long period,
                                   Object cache, MethodHandle players, MethodHandle coordinates) {
        LegacyCompat.Session session = session();
        return LegacyCompat.submit(session, Owner.Global.INSTANCE, (Runnable) () -> {
            for (Object cached : (Collection<?>) call(players, cache)) {
                Player player = (Player) cached;
                LegacyCompat.submit(session, new Owner.Following(player), (Runnable) () -> {
                    // The cache is rebuilt off thread, so this player may have left it since the timer fired.
                    int[] island = (int[]) call(coordinates, cache, player);
                    if (island != null && player.isOnline()) {
                        ScopedValue.where(TURN, new Turn(player, island)).run(generator);
                    }
                }, 1, -1);
            }
        }, Math.max(1, delay), period);
    }

    public static Collection<Player> players(Object cache) {
        return TURN.isBound() ? List.of(TURN.get().player()) : List.of();
    }

    public static int[] coordinates(Object cache, Player player) {
        return TURN.get().island();
    }

    /** A visitor's own island can be in another region. Say it may be empty, and let that region check in generate. */
    public static Material type(Block block) {
        return Bukkit.isOwnedByCurrentRegion(block) ? block.getType() : Material.AIR;
    }

    public static void generate(JavaPlugin plugin, int x, int z, int island, Player player, Block block, MethodHandle generator) {
        if (Bukkit.isOwnedByCurrentRegion(block)) {
            call(generator, plugin, x, z, island, player, block);
            return;
        }
        // Dropped if the chunk is not loaded. The next turn tries again.
        LegacyCompat.submit(session(), new Owner.At(block.getWorld(), block.getX() >> 4, block.getZ() >> 4), (Runnable) () -> {
            if (block.getType() == Material.AIR) call(generator, plugin, x, z, island, player, block);
        }, 1, -1);
    }

    public static void eachPlayer(List<Player> players, Consumer<Player> action) {
        LegacyCompat.Session session = session();
        for (Player player : players) {
            LegacyCompat.submit(session, new Owner.Following(player), (Runnable) () -> action.accept(player), 1, -1);
        }
    }

    /** Taking a free island is a read and a later write of one shared list, so two regions may not do it at once. */
    public static boolean takesIsland(String[] args) {
        if (args.length == 0) return true;
        String action = args[0];
        return action.equalsIgnoreCase("j") || action.equalsIgnoreCase("join") || action.equalsIgnoreCase("accept");
    }

    public static void place(World world, int x, int y, int z, MethodHandle island) {
        BUILDING.set(edit(world, x, z, 3, () -> call(island, world, x, y, z)));
    }

    public static void clear(World world, int x, int y, int z, int radius, MethodHandle island) {
        edit(world, x, z, Math.abs(radius), () -> call(island, world, x, y, z, radius));
    }

    public static void setType(Block block, Material type) {
        edit(block.getWorld(), block.getX(), block.getZ(), 0, () -> block.setType(type));
    }

    /** Edits of one island are queued on one chunk, so clearing it still happens before building it. */
    private static CompletableFuture<Void> edit(World world, int x, int z, int radius, Runnable work) {
        LegacyCompat.Session session = session();
        if (owned(world, x, z, radius)) {
            work.run();
            return CompletableFuture.completedFuture(null);
        }
        // Not a plugin task: starting the main timer cancels all of those, and that can happen in this same command.
        return CompletableFuture.runAsync(() -> {
            if (!session.live()) throw new IllegalStateException("OneBlock was disabled");
            if (!owned(world, x, z, radius)) {
                throw new IllegalStateException("It reaches " + radius + " blocks each way, into another region. Set a spacing of 1000 or less with /ob set");
            }
            work.run();
        }, run -> Bukkit.getRegionScheduler().execute(session.plugin, world, x >> 4, z >> 4, run)).whenComplete((done, error) -> {
            if (error != null) session.plugin.getLogger().log(Level.SEVERE, "Could not edit the island at " + x + ", " + z, error.getCause());
        });
    }

    private static boolean owned(World world, int x, int z, int radius) {
        return TickThread.isTickThreadFor(((CraftWorld) world).getHandle(),
            x - radius >> 4, z - radius >> 4, x + radius >> 4, z + radius >> 4);
    }

    public static boolean teleport(Player player, Location target) {
        CompletableFuture<Void> building = BUILDING.get();
        BUILDING.remove();
        if (building == null || building.isDone()) return player.teleport(target);
        LegacyCompat.Session session = session();
        building.thenRun(() -> player.getScheduler().execute(session.plugin, () -> {
            if (session.live()) player.teleportAsync(target);
        }, null, 1L));
        return true;
    }

    /** An invitation opens a menu for someone else. The leaderboard is one shared inventory, so give out copies. */
    public static InventoryView open(Player viewer, Inventory menu) {
        LegacyCompat.Session session = session();
        Inventory own = Bukkit.createInventory(menu.getHolder(), menu.getSize(), ((CraftInventoryCustom) menu).title());
        own.setContents(menu.getContents());
        if (Bukkit.isOwnedByCurrentRegion(viewer)) return viewer.openInventory(own);
        LegacyCompat.submit(session, new Owner.Following(viewer), (Runnable) () -> viewer.openInventory(own), 1, -1);
        return null;
    }

    private static Object call(MethodHandle handle, Object... arguments) {
        try {
            return handle.invokeWithArguments(arguments);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        String name = reader.getClassName();
        if (!path.equals(name + ".class")) throw new IllegalStateException("Unexpected OneBlock class " + name);
        int expected = switch (name) {
            case MAIN -> 3; // The main timer, and two passes over everyone's border.
            case COMMAND -> 7; // Two clears, one place, three teleports and the first block.
            case TASK -> 4;
            case MENUS -> 5;
            default -> throw new IllegalStateException("Unexpected OneBlock class " + name);
        };
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;
            private boolean renamed;

            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                if (name.equals(COMMAND) && method.equals("onCommand") && descriptor.equals(EXECUTE)) {
                    renamed = true;
                    method = PLUGIN_COMMAND;
                }
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, method, descriptor, signature, exceptions)) {
                    private void redirect(String target, String type) {
                        mv.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, target, type, false);
                        sites++;
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String type, boolean itf) {
                        String site = owner + "." + called + type;
                        if (name.equals(MAIN) && site.equals("org/bukkit/scheduler/BukkitScheduler.runTaskTimer" + TIMER)) {
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitFieldInsn(Opcodes.GETFIELD, MAIN, "cache", "L" + CACHE + ";");
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, CACHE, "getPlayers", "()Ljava/util/Collection;", false));
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, CACHE, "getIslandCoordinates", "(Lorg/bukkit/entity/Player;)[I", false));
                            redirect("timer", "(Lorg/bukkit/scheduler/BukkitScheduler;Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;JJLjava/lang/Object;"
                                + HANDLE + HANDLE + ")Lorg/bukkit/scheduler/BukkitTask;");
                        } else if (name.equals(MAIN) && site.equals("java/util/List.forEach(Ljava/util/function/Consumer;)V")) {
                            redirect("eachPlayer", "(Ljava/util/List;Ljava/util/function/Consumer;)V");
                        } else if (name.equals(COMMAND) && owner.equals(ISLAND) && (called.equals("place") || called.equals("clear"))) {
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKESTATIC, ISLAND, called, type, false));
                            redirect(called, type.replace(")", HANDLE + ")"));
                        } else if (name.equals(COMMAND) && site.equals("org/bukkit/entity/Player.teleport(Lorg/bukkit/Location;)Z")) {
                            redirect("teleport", "(Lorg/bukkit/entity/Player;Lorg/bukkit/Location;)Z");
                        } else if (name.equals(COMMAND) && site.equals("org/bukkit/block/Block.setType(Lorg/bukkit/Material;)V")) {
                            redirect("setType", "(Lorg/bukkit/block/Block;Lorg/bukkit/Material;)V");
                        } else if (name.equals(TASK) && site.equals(CACHE + ".getPlayers()Ljava/util/Collection;")) {
                            redirect("players", "(Ljava/lang/Object;)Ljava/util/Collection;");
                        } else if (name.equals(TASK) && site.equals(CACHE + ".getIslandCoordinates(Lorg/bukkit/entity/Player;)[I")) {
                            redirect("coordinates", "(Ljava/lang/Object;Lorg/bukkit/entity/Player;)[I");
                        } else if (name.equals(TASK) && site.equals("org/bukkit/block/Block.getType()Lorg/bukkit/Material;")) {
                            redirect("type", "(Lorg/bukkit/block/Block;)Lorg/bukkit/Material;");
                        } else if (name.equals(TASK) && site.equals(MAIN + ".BlockGen" + GENERATE)) {
                            mv.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, MAIN, "BlockGen", GENERATE, false));
                            redirect("generate", "(Lorg/bukkit/plugin/java/JavaPlugin;IIILorg/bukkit/entity/Player;Lorg/bukkit/block/Block;" + HANDLE + ")V");
                        } else if (name.equals(MENUS) && site.equals(
                                "org/bukkit/entity/Player.openInventory(Lorg/bukkit/inventory/Inventory;)Lorg/bukkit/inventory/InventoryView;")) {
                            redirect("open", "(Lorg/bukkit/entity/Player;Lorg/bukkit/inventory/Inventory;)Lorg/bukkit/inventory/InventoryView;");
                        } else {
                            super.visitMethodInsn(opcode, owner, called, type, itf);
                        }
                    }
                };
            }

            private void delegate(MethodVisitor to, String target) {
                for (int argument = 0; argument <= 4; argument++) to.visitVarInsn(Opcodes.ALOAD, argument);
                to.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMMAND, target, EXECUTE, false);
                to.visitInsn(Opcodes.IRETURN);
            }

            @Override
            public void visitEnd() {
                if (sites != expected || renamed != name.equals(COMMAND)) {
                    throw new IllegalStateException("Unexpected OneBlock call count in " + name + ": " + sites);
                }
                if (renamed) {
                    MethodVisitor alone = super.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNCHRONIZED | Opcodes.ACC_SYNTHETIC, ALONE, EXECUTE, null, null);
                    alone.visitCode();
                    delegate(alone, PLUGIN_COMMAND);
                    alone.visitMaxs(0, 0);
                    alone.visitEnd();
                    MethodVisitor command = super.visitMethod(Opcodes.ACC_PUBLIC, "onCommand", EXECUTE, null, null);
                    Label other = new Label();
                    command.visitCode();
                    command.visitVarInsn(Opcodes.ALOAD, 4);
                    command.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "takesIsland", "([Ljava/lang/String;)Z", false);
                    command.visitJumpInsn(Opcodes.IFEQ, other);
                    delegate(command, ALONE);
                    command.visitLabel(other);
                    command.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                    delegate(command, PLUGIN_COMMAND);
                    command.visitMaxs(0, 0);
                    command.visitEnd();
                }
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
