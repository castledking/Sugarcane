package lab;

import java.util.UUID;
import org.bukkit.*;
import org.bukkit.block.Furnace;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Arrow;
import org.bukkit.util.Vector;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import io.canvasmc.canvas.threadedregions.world.entities.EnderPearls;

/** Test fixture for the disposable loopback worlds only. Never install in production. */
public final class Lab extends JavaPlugin implements Listener {
    private volatile World machineWorld;

    @Override public void onEnable() {
        check("26.4.1".equals(Bukkit.getMinecraftVersion()), "wrong Minecraft");
        Bukkit.getPluginManager().registerEvents(this, this);
        log("ENABLED");
    }

    private void log(String s) { getLogger().info("LAB " + s); }
    private void check(boolean ok, String why) {
        if (!ok) {
            log("FAIL " + why);
            throw new AssertionError(why);
        }
    }

    private void later(Player p, long delay, Runnable body) {
        check(p.getScheduler().runDelayed(this, t -> {
            check(Bukkit.isOwnedByCurrentRegion(p) && p.isOnline(), "player owner");
            body.run();
        }, () -> log("RETIRED " + p.getName()), delay) != null, "retired before submission");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        String name = p.getName();
        log("JOIN " + name);
        if (name.equals("Machine")) later(p, 25, () -> mechanics(p));
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        String name = event.getPlayer().getName();
        log("QUIT " + name);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, t ->
                log("ABSENT " + name + " " + (Bukkit.getPlayerExact(name) == null)), 6);
    }

    private void mechanics(Player p) {
        World world = p.getWorld();
        // Exercise the inside-block check, independent of the separate arrow collision handler.
        Location inBlock = p.getLocation().add(3, 4, 0).toBlockLocation().add(.5, .5, .5);
        inBlock.getBlock().setType(Material.STONE);
        Arrow arrow = world.spawn(inBlock, Arrow.class, a -> {
            a.setGravity(false);
            a.setVelocity(new Vector(.7, 0, 0));
        });
        Location village = p.getLocation().add(-4, 0, 3);
        village.clone().add(1, 0, 0).getBlock().setType(Material.COMPOSTER);
        Villager adult = world.spawn(village, Villager.class, Villager::setAdult);
        Villager child = world.spawn(village.clone().add(0, 0, -1), Villager.class, Villager::setBaby);
        later(p, 5, () -> {
            check(Bukkit.isOwnedByCurrentRegion(arrow) && arrow.isInBlock(), "arrow did not embed");
            check(arrow.getVelocity().getX() > .6, "embedded velocity was zeroed");
            arrow.remove();
            inBlock.getBlock().setType(Material.AIR);
            log("ARROW retained");
        });
        later(p, 65, () -> {
            for (Villager v : new Villager[]{adult, child}) {
                check(Bukkit.isOwnedByCurrentRegion(v) && v.isValid() && v.hasAI() && v.getTicksLived() >= 45,
                        "villager did not tick");
                v.remove();
            }
            log("VILLAGERS ticked");
            pearls(p);
        });
    }

    // Keep a pearl in a different region, restore its saved UUID twice and verify identity on the player owner.
    private void pearls(Player p) {
        World world = p.getWorld();
        UUID playerId = p.getUniqueId();
        var player = ((org.bukkit.craftbukkit.entity.CraftPlayer) p).getHandle();
        var level = ((org.bukkit.craftbukkit.CraftWorld) world).getHandle();
        Location target = new Location(world, 8200.5, 70, 8.5);
        world.getChunkAtAsync(target).thenAccept(chunk ->
            Bukkit.getRegionScheduler().run(this, target, t -> {
                check(!Bukkit.isOwnedByCurrentRegion(p), "expected a remote player");
                chunk.addPluginChunkTicket(this);
                var pearl = new ThrownEnderpearl(EntityTypes.ENDER_PEARL, level);
                pearl.setPos(target.getX(), target.getY(), target.getZ());
                pearl.setNoGravity(true);
                pearl.owner = EntityReference.of(playerId);
                check(level.addFreshEntity(pearl), "failed to add pearl");
                pearl.getBukkitEntity().getScheduler().runDelayed(this, task -> {
                    var snapshot = EnderPearls.Pearl.of(pearl);
                    later(p, 3, () -> {
                        player.deregisterEnderPearl(pearl);
                        check(player.getEnderPearls().isEmpty(), "expected to start without pearls");
                        snapshot.spawn(player);
                        snapshot.spawn(player);
                        later(p, 10, () -> {
                            check(player.getEnderPearls().size() == 1 && player.getEnderPearls().contains(pearl),
                                    "expected exactly the original pearl");
                            check(level.getEntity(snapshot.uuid()) == pearl, "UUID was replaced");
                            log("PEARL recovered");
                            pearl.getBukkitEntity().getScheduler().run(this, cleanup -> {
                                pearl.discard();
                                chunk.removePluginChunkTicket(this);
                                later(p, 4, () -> machine(p));
                            }, () -> log("FAIL pearl retired before cleanup"));
                        });
                    });
                }, () -> log("FAIL pearl retired before recovery"), 6);
            }));
    }

    private void move(Player p, Location to, Runnable onArrival) {
        p.teleportAsync(to).whenComplete((ok, failure) -> {
            check(failure == null && Boolean.TRUE.equals(ok), "move " + failure);
            later(p, 25, () -> {
                check(p.getLocation().distanceSquared(to) < .01, "machine player position");
                onArrival.run();
            });
        });
    }

    @EventHandler public void unloaded(org.bukkit.event.world.ChunkUnloadEvent event) {
        if (event.getWorld() == machineWorld && event.getChunk().getX() == 256 && event.getChunk().getZ() == 0) {
            log("FAIL machine unloaded during observation");
        }
    }

    private void machine(Player p) {
        Location near = new Location(p.getWorld(), 4104.5, -60, 8.5);
        Location far = near.clone().add(112, 0, 0);
        Location at = near.clone().add(1, 0, 0);
        move(p, near, () -> {
            machineWorld = at.getWorld();
            at.getBlock().setType(Material.FURNACE);
            var inv = ((Furnace) at.getBlock().getState()).getInventory();
            inv.setSmelting(new ItemStack(Material.SAND, 64));
            inv.setFuel(new ItemStack(Material.COAL, 8));
            later(p, 12, () -> {
                int a = burn(at, "near");
                later(p, 15, () -> {
                    int b = burn(at, "near");
                    check(a > b && b > 0, "never ticking");
                    p.teleportAsync(far).whenComplete((ok, err) -> {
                        check(err == null && Boolean.TRUE.equals(ok), "outward move " + err);
                        observe(p, at, near, far, 1);
                    });
                });
            });
        });
    }

    // Sample on the player's owner without scheduling on, loading or force-ticketing the furnace.
    private void observe(Player p, Location at, Location near, Location far, int tick) {
        int delay = tick == 1 ? 1 : tick == 5 ? 4 : 10;
        later(p, delay, () -> {
            check(p.getLocation().distanceSquared(far) < .01, "not outside simulation");
            int fuel = burn(at, "far" + tick);
            if (tick < 275) observe(p, at, near, far, tick == 1 ? 5 : tick + 10);
            else move(p, near, () -> {
                int a = burn(at, "back");
                later(p, 15, () -> {
                    check(burn(at, "back") < a && a < fuel, "failed to resume");
                    machineWorld = null;
                    log("RESUMED");
                });
            });
        });
    }

    private int burn(Location l, String stage) {
        World w = l.getWorld();
        int x = l.getBlockX() >> 4, z = l.getBlockZ() >> 4;
        check(Bukkit.isOwnedByCurrentRegion(l), "machine owned elsewhere");
        check(w.isChunkLoaded(x, z), "machine unloaded");
        var level = w.getChunkAt(x, z).getLoadLevel();
        int fuel = ((Furnace) l.getBlock().getState()).getBurnTime();
        log("BURN " + stage + " loaded=true level=" + level + " fuel=" + fuel);
        return fuel;
    }

}
