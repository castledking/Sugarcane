package sf;

import org.bukkit.*;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import me.ryanhamshire.GriefPrevention.GriefPrevention;

/** Only for a freshly generated offline world with a synthetic player. */
public final class Lab extends JavaPlugin implements Listener {
    private int canvasEvents;
    private int bukkitEvents;

    private void log(String s) { getLogger().info("LAB " + s); }

    private void check(boolean ok, String why) {
        if (!ok) {
            log("FAIL " + why);
            throw new AssertionError(why);
        }
    }

    @Override public void onEnable() {
        check(Boolean.getBoolean("sf.disposable") && Bukkit.getIp().equals("127.0.0.1")
            && !Bukkit.getOnlineMode() && Bukkit.getMinecraftVersion().equals("26.4.1"), "not in the lab");
        Bukkit.getPluginManager().registerEvents(this, this);
        log("ENABLED");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        check("Probe".equals(player.getName()), "wrong fixture");
        log("JOIN Probe");
        player.getScheduler().runDelayed(this, task -> {
            check(Bukkit.isOwnedByCurrentRegion(player), "wrong owner");
            player.getInventory().clear();
            verifyClaimBlocks(player);
            verifyMace(player);
            if (Boolean.getBoolean("sf.testVeto")) {
                transfer(player, 1);
            } else {
                log("FINISHED");
            }
        }, () -> log("FAIL player retired"), 10L);
    }

    @EventHandler public void canvas(io.canvasmc.canvas.event.EntityTeleportAsyncEvent event) {
        if (!Boolean.getBoolean("sf.testVeto") || !(event.getEntity() instanceof Player player)) return;
        check(Bukkit.isOwnedByCurrentRegion(player), "Canvas teleport owner");
        ++canvasEvents;
        if (event.getTo().getBlockX() == 2048) event.setCancelled(true);
    }

    @EventHandler public void bukkit(PlayerTeleportEvent event) {
        if (!Boolean.getBoolean("sf.testVeto")) return;
        check(Bukkit.isOwnedByCurrentRegion(event.getPlayer()), "Bukkit teleport owner");
        ++bukkitEvents;
        switch (event.getTo().getBlockX()) {
            case 1024 -> event.setCancelled(true);
            case 2048 -> check(false, "native cancellation reached Bukkit");
            case 3072 -> event.setTo(event.getTo().clone().add(4096, 0, 0));
        }
    }

    private void transfer(Player player, int step) {
        Location original = player.getLocation();
        Location target = new Location(player.getWorld(), step * 1024 + 0.5, -60.0, 0.5);
        player.teleportAsync(target).whenComplete((moved, error) ->
            player.getScheduler().run(this, task -> {
                check(error == null && Boolean.valueOf(step == 4).equals(moved), "unexpected transfer result " + step);
                check(player.getLocation().distanceSquared(step == 4 ? target : original) < 0.25, "incorrect arrival " + step);
                if (step < 4) {
                    transfer(player, step + 1);
                    return;
                }
                check(canvasEvents == 4 && bukkitEvents == 3, "duplicate or missing veto");
                log("TRANSFER native=4 bukkit=3 denied=3 arrived=4096");
                log("FINISHED");
            }, () -> log("FAIL retired during transfer")));
    }

    private void verifyClaimBlocks(Player player) {
        var data = GriefPrevention.instance.dataStore.getPlayerData(player.getUniqueId());
        data.setAccruedClaimBlocks(300);
        check(data.getAccruedClaimBlocks() == 300, "initial claim balance");
        check(player.performCommand("tradableclaimblocks:withdrawclaimblocks 10"), "withdraw command");
        check(data.getAccruedClaimBlocks() == 290, "withdraw balance");
        var note = player.getInventory().getItemInMainHand();
        check(note.getType() == Material.PAPER && note.getAmount() == 1, "withdraw note");
        Bukkit.getPluginManager().callEvent(new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR,
            note, null, BlockFace.SELF));
        check(data.getAccruedClaimBlocks() == 300 && !player.getInventory().contains(Material.PAPER), "redeem");
        log("CLAIMS 300 -> 290 -> 300, no remaining note");
    }

    private void verifyMace(Player player) {
        var original = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
        var state = original.getBlockData();
        original.setType(Material.STONE);
        Pig pig = player.getWorld().spawn(player.getLocation().add(1, 0, 0), Pig.class);
        try {
            player.getInventory().setItemInMainHand(new ItemStack(Material.MACE));
            for (int fall : new int[]{0, 9}) {
                player.setFallDistance(fall);
                var hit = new EntityDamageByEntityEvent(player, pig, DamageCause.ENTITY_ATTACK,
                    org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.PLAYER_ATTACK)
                        .withCausingEntity(player).withDirectEntity(player).build(), 1D);
                Bukkit.getPluginManager().callEvent(hit);
                check(hit.isCancelled() == (fall == 9), "mace fall=" + fall);
            }
            log("MACE ordinary allowed, glitched cancelled");
        } finally {
            player.setFallDistance(0);
            pig.remove();
            original.setBlockData(state);
        }
    }
}
