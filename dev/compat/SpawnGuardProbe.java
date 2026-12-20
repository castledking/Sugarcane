package lab;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;

/** Lab only. No Folia declaration, so all callbacks here exercise the legacy bridge. */
public final class SpawnGuardProbe extends JavaPlugin {
    private void refuse(Location target) {
        String expected = "[SugarcaneLegacy] SpawnGuardProbe spawn target=chunk/" + target.getWorld().getUID()
            + "/" + (target.getBlockX() >> 4) + "/" + (target.getBlockZ() >> 4) + " ";
        try {
            target.getWorld().createEntity(target, TextDisplay.class);
            throw new AssertionError("Created detached display off-owner");
        } catch (UnsupportedOperationException ex) {
            if (!ex.getMessage().startsWith(expected)) throw ex;
        }
        try {
            target.getWorld().spawn(target, TextDisplay.class, entity -> {
                throw new AssertionError("Consumer ran before the ownership check");
            });
            throw new AssertionError("Spawned off-owner");
        } catch (UnsupportedOperationException ex) {
            if (!ex.getMessage().startsWith(expected) || !ex.getMessage().contains("live tick data")) throw ex;
        }
    }

    @Override public void onEnable() {
        Bukkit.getScheduler().runTask(this, () -> {
            if (!Bukkit.isGlobalTickThread()) throw new AssertionError("Missing global task");
            refuse(new Location(Bukkit.getWorlds().getFirst(), -8.5, -60, 8.5));
            getLogger().info("Global spawn refused before consumer");
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || player.isOp() || !Bukkit.isOwnedByCurrentRegion(player)
                || args.length != 1) return false;
        var here = player.getLocation();
        var there = here.clone();
        there.setX(player.getName().equals("FieldTest") ? 12296.5 : 4104.5);
        if (Bukkit.isOwnedByCurrentRegion(there)) throw new AssertionError("Missing second region");
        refuse(there);
        TextDisplay child = here.getWorld().spawn(here, TextDisplay.class, display -> display.setPersistent(false));
        try {
            if (!child.isValid() || child.isPersistent() || !Bukkit.isOwnedByCurrentRegion(child)) {
                throw new AssertionError("Expected live owner-local display");
            }
        } finally {
            child.remove();
        }
        if (child.isValid()) throw new AssertionError("Display survived removal");
        String message = "SCWIRE " + player.getName() + " " + args[0] + " local-only";
        getLogger().info(message);
        player.sendMessage(message);
        return true;
    }
}
