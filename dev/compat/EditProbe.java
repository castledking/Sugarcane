package lab;

import java.util.StringJoiner;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.inventory.ItemStack;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent observation of two local selections in disposable flat worlds. */
public final class EditProbe extends JavaPlugin {
    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.edit") || getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires the isolated edit fixture");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp() || args.length != 1) return false;
        int start = switch (player.getName()) {
            case "FieldTest" -> 4111;
            case "RidgeTest" -> 12303;
            default -> throw new IllegalArgumentException("Unexpected viewer");
        };
        World world = player.getWorld();
        StringJoiner sample = new StringJoiner(",");
        for (int x = start - 1; x <= start + 2; x++) {
            for (int z = 8; z <= 9; z++) {
                if (!Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4) || !world.isChunkLoaded(x >> 4, z >> 4)) {
                    throw new IllegalStateException("Sample is off-owner or unloaded");
                }
                sample.add(world.getBlockAt(x, -59, z).getType().name());
            }
        }
        String barrelMode = System.getProperty("lab.barrels", "off");
        if (!barrelMode.equals("off")) {
            // Install once on the first boot. Never repair a missing control.
            var block = world.getBlockAt(start, -59, 11);
            if (barrelMode.equals("first") && args[0].equals("before") && block.isEmpty()) {
                block.setType(Material.BARREL);
                ((Barrel)block.getState()).getInventory().setItem(0, new ItemStack(Material.EMERALD, 7));
            }
            if (!(block.getState() instanceof Barrel barrel)) throw new IllegalStateException("Missing control barrel");
            var stack = barrel.getInventory().getItem(0);
            if (stack == null || stack.getType() != Material.EMERALD || stack.getAmount() != 7) {
                throw new IllegalStateException("Changed control barrel");
            }
            getLogger().info("BARREL " + player.getName() + " " + args[0] + " EMERALD 7");
        }
        int west = world.getBlockAt(start - 1, -59, 8).getLightFromBlocks();
        int east = world.getBlockAt(start + 2, -59, 9).getLightFromBlocks();
        getLogger().info("LIGHT " + player.getName() + " " + args[0] + " " + west + "," + east);
        getLogger().info("EDIT " + player.getName() + " " + args[0] + " " + sample);
        return true;
    }
}
