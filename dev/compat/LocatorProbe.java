package lab;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Moves and hides players for the locator bar check. Everything runs on the thread that owns the player or entity. */
public final class LocatorProbe extends JavaPlugin {
    private Pig pig;

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args[0]) {
            case "hide", "show" -> {
                Player viewer = Bukkit.getPlayerExact(args[1]), target = Bukkit.getPlayerExact(args[2]);
                viewer.getScheduler().run(this, task -> {
                    if (args[0].equals("hide")) viewer.hidePlayer(this, target);
                    else viewer.showPlayer(this, target);
                }, null);
            }
            case "go" -> {
                Player player = Bukkit.getPlayerExact(args[1]);
                player.getScheduler().run(this, task -> player.teleportAsync(place(args)), null);
            }
            case "bounce" -> { // Into another world and straight out again
                Player player = Bukkit.getPlayerExact(args[1]);
                player.getScheduler().run(this, task ->
                    this.bounce(player, place(args), player.getLocation(), Integer.parseInt(args[6])), null);
            }
            case "pig" -> {
                Location at = place(args);
                Bukkit.getRegionScheduler().run(this, at, task -> this.pig = at.getWorld().spawn(at, Pig.class, spawned -> {
                    spawned.setAI(false);
                    spawned.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE).setBaseValue(1000);
                    System.out.println("LOCATOR pig " + spawned.getUniqueId());
                }));
            }
            case "step" -> this.pig.getScheduler().run(this, task -> this.pig.teleportAsync(this.pig.getLocation().add(1, 0, 0)), null);
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    private static Location place(String[] args) {
        World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment().name().equals(args[2])).findFirst().orElseThrow();
        return new Location(world, Double.parseDouble(args[3]), Double.parseDouble(args[4]), Double.parseDouble(args[5]));
    }

    private void bounce(Player player, Location there, Location back, int times) {
        if (times == 0) { // One step aside tells the client that it was the last time
            player.teleportAsync(back.clone().add(0, 0, 1));
            return;
        }
        // Stay one to three ticks, so that updates from players in other regions are still on their way
        player.teleportAsync(there).thenAccept(in -> player.getScheduler().runDelayed(this, leave ->
            player.teleportAsync(back).thenAccept(out -> player.getScheduler().runDelayed(this, again ->
                this.bounce(player, there, back, times - 1), null, 4)), null, 1 + times % 3));
    }
}
