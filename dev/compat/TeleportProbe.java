package lab;

import io.canvasmc.canvas.event.EntityTeleportAsyncEvent;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable, whitelisted flat-world test. One copy receives a read pin, the other does not. */
public final class TeleportProbe extends JavaPlugin implements Listener {
    private static final int X = Boolean.getBoolean("lab.restart") ? 16384 : 8192;
    private static final int Z = 0;
    private static final String[] STEPS = {"local", "native", "redirect", "veto", "rewrite", "fault", "changed", "move", "retire"};
    private final AtomicInteger canvas = new AtomicInteger();
    private final AtomicInteger bukkit = new AtomicInteger();
    private String step;
    private Location start;
    private Block nested;

    @Override public void onEnable() {
        if (!Boolean.getBoolean("lab.teleport") || !Bukkit.hasWhitelist() || Bukkit.getOnlineMode()) {
            throw new IllegalStateException("Use only the disconnected fixture");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String failure) {
        if (!ok) throw new AssertionError("PROBE_FAILURE " + failure);
    }

    private void denied(Runnable action, String what) {
        try {
            action.run();
        } catch (IllegalStateException blocked) {
            check(blocked.getMessage().contains("Thread failed main thread check"), "unrelated denial " + what);
            getLogger().info("PROBE denied " + what);
            return;
        }
        throw new AssertionError("PROBE_FAILURE unexpectedly allowed " + what);
    }

    @EventHandler public void login(PlayerJoinEvent event) {
        if (!getName().equals("PinnedProbe")) return;
        Player p = event.getPlayer();
        check(p.getName().equals("FieldTest"), "unexpected guest");
        p.getScheduler().runDelayed(this, t -> {
            start = p.getLocation().clone();
            travel(p, 0);
        }, null, 10);
    }

    private void travel(Player p, int index) {
        step = STEPS[index];
        World world = p.getWorld();
        if (step.equals("changed")) {
            // The preceding vetoes loaded the real destination, including the neighboring negative Z chunk.
            Bukkit.getRegionScheduler().execute(this, world, (X - 1) >> 4, -1, () -> {
                world.getBlockAt(X - 1, -61, Z - 1).setType(Material.GOLD_BLOCK, false);
                p.getScheduler().run(this, t -> request(p, index), null);
            });
        } else {
            request(p, index);
        }
    }

    private void request(Player p, int index) {
        check(Bukkit.isOwnedByCurrentRegion(p), "request owner");
        int a = canvas.get(), b = bukkit.get();
        Location dest = step.equals("retire") ? start.clone() : step.equals("local") ? p.getLocation()
            : new Location(p.getWorld(), X + .5, -60, Z + .5);
        var result = p.teleportAsync(dest);
        if (step.equals("veto")) {
            var second = p.teleportAsync(start);
            check(second.isDone() && Boolean.FALSE.equals(second.getNow(null)), "competing request");
        }
        if (step.equals("retire")) {
            p.kick(net.kyori.adventure.text.Component.text("test complete"));
            result.whenComplete((ok, ex) -> {
                check(ex == null && Boolean.FALSE.equals(ok) && canvas.get() == a && bukkit.get() == b, "retirement");
                getLogger().info("PROBE retired false");
            });
            return;
        }
        result.whenComplete((ok, ex) -> p.getScheduler().runDelayed(this, t -> {
            check(ex == null && ok != null && ok == (step.equals("move") || step.equals("local")), "result " + step);
            check(canvas.get() == a + 1 && bukkit.get() == b + (step.equals("native") || step.equals("redirect") ? 0 : 1),
                "event count " + step);
            check(p.getLocation().distanceSquared(step.equals("move") ? dest : start) < 1, "position " + step);
            getLogger().info("PROBE completed " + step + " " + ok);
            travel(p, index + 1);
        }, null, 2));
    }

    @EventHandler public void canvas(EntityTeleportAsyncEvent event) {
        if (step == null || !(event.getEntity() instanceof Player player)) return;
        check(Bukkit.isOwnedByCurrentRegion(player), "native source owner");
        canvas.incrementAndGet();
        if (step.equals("native")) event.setCancelled(true);
        if (step.equals("redirect")) event.setTo(event.getTo().clone().add(64, 0, 0));
    }

    @EventHandler public void nested(PlayerLevelChangeEvent event) {
        if (nested != null) denied(nested::getType, "nested");
    }

    @EventHandler public void teleport(PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getTo().getBlockX() != X && step == null) return;
        World w = event.getTo().getWorld();
        Block test = w.getBlockAt(X - 1, -61, Z - 1);
        if (getName().equals("OtherProbe")) {
            denied(test::getType, "unregistered");
            return;
        }
        bukkit.incrementAndGet();
        Player p = event.getPlayer();
        check(Bukkit.isOwnedByCurrentRegion(p), "Bukkit source owner");
        if (step.equals("local")) return;
        check(!Bukkit.isOwnedByCurrentRegion(test.getLocation()), "remote owner expected");
        Material expected = step.equals("changed") || step.equals("move") ? Material.GOLD_BLOCK : Material.GRASS_BLOCK;
        check(test.getType() == expected, "wrong material " + step);
        if (step.equals("veto")) {
            nested = test;
            new PlayerLevelChangeEvent(p, 0, 1).callEvent();
            nested = null;
            denied(() -> test.setType(Material.IRON_BLOCK, false), "write");
            denied(test::getBlockData, "blockdata");
            denied(() -> w.getBlockAt(X + 2, -61, Z).getType(), "outside");
            check(test.getType() == Material.GRASS_BLOCK, "outer scope not restored");
            event.setCancelled(true);
        }
        if (step.equals("rewrite")) event.setTo(event.getTo().clone().add(2, 0, 0));
        if (step.equals("fault")) throw new IllegalStateException("deliberate pinned listener failure");
        if (step.equals("changed")) event.setCancelled(true);
    }
}
