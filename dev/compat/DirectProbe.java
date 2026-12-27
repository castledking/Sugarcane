package lab;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/** Disposable. Each copy adds its own Command subclass to the command map, as shaded command frameworks do. */
public final class DirectProbe extends JavaPlugin {
    private final AtomicBoolean blockDispatch = new AtomicBoolean();
    private volatile List<BukkitTask> left = List.of();

    @Override public void onEnable() {
        if (getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires the isolated command fixture");
        }
        getServer().getCommandMap().register("lab", new Direct(this, getName().toLowerCase()));
    }

    public Runnable callback() {
        return () -> { throw new AssertionError("A borrowed callback ran"); };
    }

    private static void refused(Runnable submission, boolean bridged) {
        try {
            submission.run();
        } catch (UnsupportedOperationException ex) {
            if (String.valueOf(ex.getMessage()).contains("[SugarcaneLegacy]") == bridged) return;
            throw ex;
        }
        throw new AssertionError("Unexpected task");
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    /** Builds the sender a working command block would use. Canvas itself never runs one. */
    private static void runCommandBlock(World world, int x, int y, int z, String command) {
        try {
            Object level = world.getClass().getMethod("getHandle").invoke(world);
            Class<?> position = Class.forName("net.minecraft.core.BlockPos");
            Object pos = position.getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
            Object entity = level.getClass().getMethod("getBlockEntity", position).invoke(level, pos);
            Object block = entity.getClass().getMethod("getCommandBlock").invoke(entity);
            Class<?> base = Class.forName("net.minecraft.world.level.BaseCommandBlock");
            Class<?> source = Class.forName("net.minecraft.commands.CommandSource");
            Object output = base.getMethod("createSource", level.getClass()).invoke(block, level);
            Object stack = base.getMethod("createCommandSourceStack", level.getClass(), source).invoke(block, level, output);
            Object server = level.getClass().getMethod("getServer").invoke(level);
            Object commands = Class.forName("net.minecraft.server.MinecraftServer").getMethod("getCommands").invoke(server);
            commands.getClass().getMethod("performPrefixedCommand", stack.getClass(), String.class).invoke(commands, stack, command);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static final class Direct extends Command {
        private final DirectProbe plugin;

        Direct(DirectProbe plugin, String name) {
            super(name, "Lab command", "/" + name, List.of());
            this.plugin = plugin;
        }

        private void log(String text) {
            this.plugin.getLogger().info("DIRECT " + text);
        }

        private Plugin other(String name) {
            return Bukkit.getPluginManager().getPlugin(name);
        }

        /** Another plugin's callback. Its class belongs to that plugin's loader. */
        private Runnable borrow(Plugin target) {
            try {
                return (Runnable) target.getClass().getMethod("callback").invoke(target);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            var scheduler = Bukkit.getScheduler();
            String mode = args.length == 0 ? "" : args[0];
            if (this.plugin.getName().equals("NativeDirect")) {
                refused(() -> scheduler.runTask(this.plugin, () -> {}), false);
                log("native unchanged");
                return true;
            }
            if (this.plugin.getName().equals("BorrowProbe")) {
                Plugin target = other("DirectProbe");
                Runnable borrowed = borrow(target);
                refused(() -> scheduler.runTask(target, borrowed), true);
                refused(() -> scheduler.runTaskAsynchronously(target, borrowed), true);
                log("borrowed refused");
                return true;
            }
            if (sender instanceof BlockCommandSender source) block(source);
            else if (sender instanceof Player player && this.plugin.getName().equals("InnerProbe")) inner(player, mode);
            else if (sender instanceof Player player) player(player, mode);
            else server(sender, mode, args);
            return true;
        }

        private void server(CommandSender sender, String mode, String[] args) {
            var scheduler = Bukkit.getScheduler();
            String kind = sender instanceof RemoteConsoleCommandSender ? "remote"
                : sender instanceof ConsoleCommandSender ? "console" : "forwarded";
            switch (mode) {
                case "" -> {
                    Runnable global = () -> check(Bukkit.isGlobalTickThread(), "Server work left the global tick");
                    global.run();
                    scheduler.runTask(this.plugin, () -> {
                        global.run();
                        log(kind + " global");
                    });
                    scheduler.runTaskLater(this.plugin, () -> {
                        global.run();
                        log(kind + " later");
                    }, 5);
                }
                case "forward" -> check(Bukkit.dispatchCommand(Bukkit.createCommandSender(message -> {}), "directprobe"),
                    "The forwarded command was unknown");
                case "left" -> {
                    check(this.plugin.left.size() == 2, "The departing player never scheduled");
                    for (BukkitTask task : this.plugin.left) {
                        check(task.isCancelled() && !scheduler.isQueued(task.getTaskId())
                            && !scheduler.isCurrentlyRunning(task.getTaskId()), "A task outlived its player");
                    }
                    log("left dropped");
                }
                case "block" -> {
                    int x = Integer.parseInt(args[1]), y = Integer.parseInt(args[2]), z = Integer.parseInt(args[3]);
                    World world = Bukkit.getWorlds().getFirst();
                    Bukkit.getRegionScheduler().execute(this.plugin, world, x >> 4, z >> 4, () -> {
                        this.plugin.blockDispatch.set(true);
                        runCommandBlock(world, x, y, z, "directprobe");
                        this.plugin.blockDispatch.set(false);
                    });
                }
                default -> throw new AssertionError(mode);
            }
        }

        private void block(BlockCommandSender source) {
            check(this.plugin.blockDispatch.get(), "A command block ran by itself");
            var scheduler = Bukkit.getScheduler();
            Block block = source.getBlock();
            Runnable here = () -> check(Bukkit.isOwnedByCurrentRegion(block) && !Bukkit.isGlobalTickThread(),
                "Command block work ran off its block's region");
            here.run();
            scheduler.runTask(this.plugin, () -> {
                here.run();
                log("block now " + block.getX());
            });
            scheduler.runTaskLater(this.plugin, () -> {
                here.run();
                log("block later " + block.getX());
            }, 5);
        }

        private Runnable owned(Player player) {
            return () -> check(Bukkit.isOwnedByCurrentRegion(player) && !Bukkit.isGlobalTickThread(),
                "Command work ran off its sender's region");
        }

        private void inner(Player player, String mode) {
            Runnable owned = owned(player);
            owned.run();
            Plugin outer = other("DirectProbe");
            Runnable borrowed = borrow(outer);
            // The outer command's context must not leak into this plugin's command.
            refused(() -> Bukkit.getScheduler().runTask(outer, borrowed), true);
            Bukkit.getScheduler().runTask(this.plugin, () -> {
                owned.run();
                log("inner " + mode + " " + player.getName());
            });
        }

        private void player(Player player, String mode) {
            var scheduler = Bukkit.getScheduler();
            Runnable owned = owned(player);
            owned.run();
            switch (mode) {
                case "" -> {
                    scheduler.runTask(this.plugin, () -> {
                        owned.run();
                        log("now " + player.getName() + " " + player.getLocation().getBlockX());
                    });
                    scheduler.runTaskLater(this.plugin, () -> {
                        owned.run();
                        log("later " + player.getName());
                    }, 5);
                    scheduler.runTaskAsynchronously(this.plugin, () -> {
                        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "Async work on a tick");
                        // Background work returns to the player whose command started it.
                        scheduler.runTask(this.plugin, () -> {
                            owned.run();
                            log("async " + player.getName());
                        });
                    });
                }
                case "nested" -> {
                    check(player.performCommand("innerprobe direct"), "The inner command was unknown");
                    // Back in this plugin's own context.
                    scheduler.runTask(this.plugin, () -> {
                        owned.run();
                        check(Bukkit.dispatchCommand(player, "innerprobe callback"), "The inner command was unknown");
                        check(Bukkit.dispatchCommand(player, "directprobe again"), "The same command was unknown");
                        scheduler.runTask(this.plugin, () -> {
                            owned.run();
                            log("outer " + player.getName());
                        });
                    });
                }
                case "again" -> scheduler.runTask(this.plugin, () -> {
                    owned.run();
                    log("again " + player.getName());
                });
                case "leave" -> {
                    Runnable late = () -> { throw new AssertionError("Command work ran for a departed player"); };
                    this.plugin.left = List.of(scheduler.runTaskLater(this.plugin, late, 60),
                        scheduler.runTaskTimer(this.plugin, late, 60, 20));
                    log("leave " + player.getName());
                }
                case "move" -> {
                    World world = player.getWorld();
                    int x = player.getLocation().getBlockX(), z = player.getLocation().getBlockZ();
                    scheduler.runTaskLater(this.plugin, () -> {
                        owned.run();
                        check(!Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4), "The work stayed at the old address");
                        log("moved " + player.getName() + " " + player.getLocation().getBlockX());
                    }, 80);
                }
                case "other" -> {
                    Player target = Bukkit.getPlayerExact("RidgeTest");
                    scheduler.runTask(this.plugin, () -> {
                        owned.run();
                        check(!Bukkit.isOwnedByCurrentRegion(target), "The players shared a region");
                        try {
                            target.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 200, 0));
                        } catch (IllegalStateException expected) {
                            // Command work follows its sender, so another player still needs their own scheduler.
                            target.getScheduler().run(this.plugin, task -> {
                                check(Bukkit.isOwnedByCurrentRegion(target), "The target's scheduler lost the target");
                                check(!target.hasPotionEffect(PotionEffectType.SPEED), "The refused change was applied");
                                log("other " + target.getName());
                            }, null);
                            return;
                        }
                        throw new AssertionError("Changed a player from another region");
                    });
                }
                default -> throw new AssertionError(mode);
            }
        }
    }
}
