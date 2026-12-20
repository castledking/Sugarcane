package lab;

import java.util.ArrayList;
import java.util.Collections;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.plugin.java.JavaPlugin;

public final class PetLab extends JavaPlugin implements org.bukkit.event.Listener {
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @org.bukkit.event.EventHandler
    public void changed(org.bukkit.event.player.PlayerChangedWorldEvent event) {
        Player p = event.getPlayer();
        if (!Bukkit.isOwnedByCurrentRegion(p)) throw new IllegalStateException("Unowned arrival");
        getLogger().info("CHANGE " + p.getName() + " " + event.getFrom().getEnvironment() + " " + p.getWorld().getEnvironment());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player p = (Player) sender;
        if (p.isOp() || !Bukkit.isOwnedByCurrentRegion(p)) throw new IllegalStateException();
        switch (args[0]) {
            case "setup" -> {
                Player owner = Bukkit.getPlayerExact("FieldTest");
                if (owner == null || Bukkit.isOwnedByCurrentRegion(owner) || !p.getName().equals("RidgeTest")) {
                    throw new IllegalStateException("Expected another owner");
                }
                for (String name : new String[]{"walker", "waiter", "other"}) {
                    var pet = p.getWorld().spawn(p.getLocation().add(3, 0, 0), Wolf.class, w -> {
                        w.setOwner(name.equals("other") ? p : owner);
                        w.setSitting(name.equals("waiter"));
                        w.setAI(false);
                        w.setGravity(false);
                        w.setInvulnerable(true);
                        w.setPersistent(true);
                        w.setCollidable(false);
                        w.addScoreboardTag(name);
                    });
                    getLogger().info("SPAWN " + name + " " + pet.getUniqueId());
                }
            }
            case "view" -> {
                var rows = new ArrayList<String>();
                for (var nearby : p.getNearbyEntities(10, 10, 10)) {
                    if (!(nearby instanceof Wolf wolf) || wolf.getScoreboardTags().isEmpty()) continue;
                    if (!Bukkit.isOwnedByCurrentRegion(wolf)) throw new IllegalStateException("Unowned wolf");
                    var pos = wolf.getLocation();
                    rows.add(wolf.getScoreboardTags().iterator().next() + "/" + wolf.getUniqueId() + "/"
                        + wolf.getOwnerUniqueId() + "/" + wolf.isSitting() + "/" + pos.getBlockX());
                }
                Collections.sort(rows);
                getLogger().info("VIEW " + p.getName() + " " + p.getWorld().getEnvironment()
                    + " " + p.getLocation().getBlockX() + " " + rows);
            }
            case "trip", "back" -> {
                boolean trip = args[0].equals("trip");
                World.Environment env = trip ? World.Environment.NETHER : World.Environment.NORMAL;
                World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == env).findFirst().orElseThrow();
                p.setGravity(!trip);
                p.setInvulnerable(trip);
                p.teleportAsync(new Location(world, 4104.5, trip ? 170 : -60, 8.5))
                    .thenAccept(ok -> getLogger().info("ARRIVAL " + env + " " + ok));
            }
            default -> throw new IllegalArgumentException();
        }
        return true;
    }
}
