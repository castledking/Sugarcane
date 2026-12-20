package lab;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class VoidProbe extends JavaPlugin {
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(player)) {
            return false;
        }
        var location = player.getLocation();
        var world = player.getWorld();
        if (!Bukkit.isOwnedByCurrentRegion(location) || world.getGenerator() == null
                || !world.getGenerator().getClass().getName().equals("net.aerulion.voidworld.generator.VoidChunkGenerator")) {
            throw new IllegalStateException("Expected an owned VoidWorld chunk");
        }
        var chunk = location.getChunk();
        var snapshot = chunk.getChunkSnapshot(false, true, false, false);
        var marker = chunk.getBlock(8, 98, 8);
        boolean first = args[0].equals("first");
        int count = 0;
        for (int y = world.getMinHeight(); y < world.getMaxHeight(); ++y) {
            for (int x = 0; x < 16; ++x) {
                for (int z = 0; z < 16; ++z) {
                    if (!snapshot.getBlockType(x, y, z).isAir()) ++count;
                    if (snapshot.getBiome(x, y, z) != Biome.THE_VOID) throw new IllegalStateException("Unexpected biome");
                }
            }
        }
        if (count != (first ? 0 : 1) || marker.getType() != (first ? Material.AIR : Material.GOLD_BLOCK)) {
            throw new IllegalStateException("Unexpected terrain or marker count " + count);
        }
        if (first) marker.setType(Material.GOLD_BLOCK, false);
        getLogger().info("VOID " + player.getName() + " chunk=" + chunk.getX() + "," + chunk.getZ()
                + " nonair=" + count + " marker=" + marker.getType());
        return true;
    }
}
