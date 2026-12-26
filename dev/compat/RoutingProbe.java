package lab;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable. Loads in the background and publishes with runTask, the way database and web lookups usually do. */
public final class RoutingProbe extends JavaPlugin implements Listener {
    private static final CompletableFuture<String> SHARED = new CompletableFuture<>();

    @Override public void onEnable() {
        if (getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires the isolated command fixture");
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (!getPluginMeta().isFoliaSupported()) refusedFromStart("startup");
    }

    private void log(String text) {
        getLogger().info("ROUTE " + text);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void check(Player player) {
        check(Bukkit.isOwnedByCurrentRegion(player) && !Bukkit.isGlobalTickThread(), "Ran off its player's region");
    }

    private static void detached() {
        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "Background work ran on a tick thread");
    }

    /** An AssertionError inside a future or a worker would otherwise be swallowed. */
    private Runnable loud(Runnable work) {
        return () -> {
            try {
                work.run();
            } catch (Throwable ex) {
                getLogger().severe("ROUTE FAIL " + ex);
                throw ex;
            }
        };
    }

    private void refused(String mark, String reason, Runnable submission) {
        try {
            submission.run();
        } catch (UnsupportedOperationException ex) {
            String text = String.valueOf(ex.getMessage());
            check(text.contains(reason) && text.contains("denied ("), "Unclear refusal: " + text);
            log(mark);
            return;
        }
        throw new AssertionError("Unexpected task for " + mark);
    }

    /** Nothing says which player or block global work is about, so its background results stay refused. */
    private void refusedFromStart(String mark) {
        var scheduler = Bukkit.getScheduler();
        scheduler.runTaskAsynchronously(this, loud(() -> {
            detached();
            refused(mark + " task refused", "started from the global tick", () -> scheduler.runTask(this, () -> {}));
        }));
        // A result that is ready before thenAccept runs its callback right here, on the global tick, where runTask is fine
        var attached = new CompletableFuture<Void>();
        CompletableFuture.supplyAsync(() -> {
            attached.join();
            return mark;
        }).thenAccept(value -> loud(() ->
            refused(value + " future refused", "started from the global tick", () -> scheduler.runTask(this, () -> {}))).run());
        attached.complete(null);
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }

    @EventHandler
    public void broken(BlockBreakEvent event) {
        if (getPluginMeta().isFoliaSupported()) return;
        Block block = event.getBlock();
        var scheduler = Bukkit.getScheduler();
        scheduler.runTaskAsynchronously(this, loud(() -> {
            detached();
            scheduler.runTask(this, loud(() -> {
                check(Bukkit.isOwnedByCurrentRegion(block) && !Bukkit.isGlobalTickThread(), "Ran off its block's region");
                log("block " + block.getX());
            }));
        }));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String mode = args.length == 0 ? "" : args[0];
        if (getPluginMeta().isFoliaSupported()) {
            unchanged((Player) sender);
        } else if (sender instanceof ConsoleCommandSender) {
            console(mode, args);
        } else {
            player((Player) sender, mode);
        }
        return true;
    }

    private void unchanged(Player player) {
        try {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "say never");
            throw new AssertionError("Routed a native plugin's command");
        } catch (IllegalStateException expected) {
            check(!expected.getMessage().contains("SugarcaneLegacy"), "Native plugin received the bridge");
        }
        CompletableFuture.supplyAsync(() -> "x").thenAccept(value -> loud(() -> {
            try {
                Bukkit.getScheduler().runTask(this, () -> {});
            } catch (UnsupportedOperationException expected) {
                check(!String.valueOf(expected.getMessage()).contains("SugarcaneLegacy"), "Native plugin received the bridge");
                log("native unchanged");
                return;
            }
            throw new AssertionError("Bridged a native plugin's future");
        }).run());
    }

    private void console(String mode, String[] args) {
        check(Bukkit.isGlobalTickThread(), "A console command left the global tick");
        switch (mode) {
            case "global" -> refusedFromStart("console");
            // Completing on the global tick must not lend that tick, or the other player, to a waiting callback.
            case "release" -> check(SHARED.complete("news"), "Already released");
            case "landed" -> log("dispatched " + args[1]);
            default -> throw new AssertionError(mode);
        }
    }

    private void player(Player player, String mode) {
        check(player);
        var scheduler = Bukkit.getScheduler();
        String name = player.getName();
        switch (mode) {
            case "load" -> {
                scheduler.runTaskAsynchronously(this, loud(() -> {
                    detached();
                    scheduler.runTask(this, loud(() -> {
                        check(player);
                        log("task " + name);
                    }));
                    scheduler.runTaskAsynchronously(this, loud(() -> {
                        detached();
                        scheduler.runTaskLater(this, loud(() -> {
                            check(player);
                            log("nested " + name);
                        }), 3);
                    }));
                }));
                // A result that is ready before thenAccept would run its callback right here, on the player's thread
                var attached = new CompletableFuture<Void>();
                CompletableFuture.supplyAsync(() -> name).thenApplyAsync(value -> {
                    attached.join();
                    return value + "!";
                }).thenAccept(value -> loud(() -> {
                    detached();
                    scheduler.runTask(this, loud(() -> {
                        check(player);
                        log("future " + value);
                    }));
                }).run());
                attached.complete(null);
                Executor sync = work -> scheduler.runTask(this, work);
                Executor async = work -> scheduler.runTaskAsynchronously(this, work);
                CompletableFuture.supplyAsync(() -> {
                    detached();
                    return name;
                }, async).thenAcceptAsync(value -> loud(() -> {
                    check(player);
                    // The step owns its player, so ordinary scheduling continues from here.
                    scheduler.runTask(this, loud(() -> {
                        check(player);
                        log("executor " + value);
                    }));
                }).run(), sync);
                CompletableFuture.supplyAsync(() -> name).thenAcceptAsync(value -> loud(() -> {
                    check(player);
                    log("main executor " + value);
                }).run(), scheduler.getMainThreadExecutor(this));
            }
            case "share" -> SHARED.thenAccept(value -> loud(() -> {
                check(Bukkit.isGlobalTickThread(), "Expected completion on the global tick");
                scheduler.runTask(this, loud(() -> {
                    check(player);
                    log("shared " + value + " " + name);
                }));
            }).run());
            case "move" -> CompletableFuture.runAsync(() -> pause(3500)).thenRun(() -> loud(() -> scheduler.runTask(this, loud(() -> {
                check(player);
                log("moved " + name + " " + player.getLocation().getBlockX());
            }))).run());
            case "leave" -> {
                scheduler.runTaskAsynchronously(this, loud(() -> {
                    pause(2500);
                    scheduler.runTask(this, () -> log("FAIL ran for a departed player"));
                }));
                log("leaving " + name);
            }
            case "limits" -> {
                int[] runs = {0};
                scheduler.runTaskTimerAsynchronously(this, task -> loud(() -> {
                    if (runs[0]++ > 0) return;
                    task.cancel();
                    refused("timer refused " + name, "repeating async timer", () -> scheduler.runTask(this, () -> {}));
                }).run(), 0, 20);
                Thread.ofPlatform().start(loud(() ->
                    refused("thread refused " + name, "missing owner", () -> scheduler.runTask(this, () -> {}))));
                scheduler.runTaskAsynchronously(this, loud(() -> {
                    refused("sync call refused " + name, "callSyncMethod", () -> scheduler.callSyncMethod(this, () -> 1));
                    try {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "routeprobe landed never");
                    } catch (IllegalStateException expected) {
                        log("async dispatch refused " + name);
                        return;
                    }
                    throw new AssertionError("Dispatched a command off the tick threads");
                }));
            }
            case "dispatch" -> {
                var console = Bukkit.getConsoleSender();
                check(Bukkit.dispatchCommand(console, "routeprobe landed " + name + "-1"), "Known command reported missing");
                check(Bukkit.dispatchCommand(console, "routeprobe landed " + name + "-2"), "Known command reported missing");
                check(!Bukkit.dispatchCommand(console, "nosuchcommand x"), "Unknown command reported present");
                Player other = Bukkit.getPlayerExact(name.equals("FieldTest") ? "RidgeTest" : "FieldTest");
                check(!Bukkit.isOwnedByCurrentRegion(other), "The players shared a region");
                check(Bukkit.dispatchCommand(other, "routeprobe as"), "Known command reported missing");
                check(Bukkit.dispatchCommand(player, "routeprobe here"), "Known command reported missing");
                log("dispatch returned " + name);
            }
            case "as", "here" -> log("ran " + mode + " " + name);
            default -> throw new AssertionError(List.of(mode));
        }
    }
}
