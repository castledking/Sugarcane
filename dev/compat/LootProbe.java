package lab;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class LootProbe extends JavaPlugin {
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1) return false;
        if (!Bukkit.isOwnedByCurrentRegion(p) || p.isOp()) throw new IllegalStateException("Wrong player or owner");
        int other = p.getName().equals("FieldTest") ? 12296 : 4104;
        if (Bukkit.isOwnedByCurrentRegion(p.getWorld(), other >> 4, 0)) throw new IllegalStateException("Same region");
        int dirt = 0, emeralds = 0;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null) continue;
            if (stack.getType() == Material.DIRT) dirt += stack.getAmount();
            if (stack.getType() == Material.EMERALD) emeralds += stack.getAmount();
        }
        getLogger().info("CHECK " + p.getName() + " " + args[0] + " dirt=" + dirt + " emeralds=" + emeralds);
        return true;
    }
}
