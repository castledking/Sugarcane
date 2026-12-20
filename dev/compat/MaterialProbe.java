package lab;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class MaterialProbe extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || !Bukkit.isOwnedByCurrentRegion(p) || args.length != 1) return false;
        var inv = p.getInventory();
        switch (args[0]) {
            case "craft" -> {
                ItemStack[] grid = new ItemStack[9];
                for (int i : new int[]{1, 7}) grid[i] = new ItemStack(Material.ENDER_EYE);
                for (int i : new int[]{3, 5}) grid[i] = new ItemStack(Material.ENDER_PEARL);
                grid[4] = new ItemStack(Material.BOOK);
                grid[0] = new ItemStack(Material.STONE);
                if (Bukkit.getCraftingRecipe(grid, p.getWorld()) != null) throw new AssertionError("Corner must be blank");
                grid[0] = null;
                ItemStack tome = Bukkit.craftItem(grid, p.getWorld(), p);
                if (tome.getType() != Material.BOOK || !inv.getItemInMainHand().isEmpty()) throw new AssertionError();
                inv.setItemInMainHand(tome);
                p.setExperienceLevelAndProgress(p.getName().equals("FieldTest") ? 160 : 315);
            }
            case "read" -> {
                ItemStack item = inv.getItemInMainHand();
                Integer amount = item.getItemMeta().getPersistentDataContainer().get(
                    new NamespacedKey("experiencetome", "tome"), PersistentDataType.INTEGER);
                getLogger().info("TOME " + p.getName() + " amount=" + amount + " xp=" + p.calculateTotalExperiencePoints());
            }
            case "gui" -> {
                var top = p.getOpenInventory().getTopInventory();
                getLogger().info("BARS " + p.getName() + " " + top.getItem(3).getType() + " " + top.getItem(5).getType());
                p.closeInventory();
            }
            case "enchant" -> {
                var top = Bukkit.createInventory(null, 9);
                var pick = new ItemStack(Material.DIAMOND_PICKAXE);
                pick.addEnchantment(Enchantment.MENDING, 1);
                pick.addEnchantment(Enchantment.EFFICIENCY, 2);
                top.setItem(0, pick);
                var book = new ItemStack(Material.ENCHANTED_BOOK);
                var meta = (EnchantmentStorageMeta) book.getItemMeta();
                meta.addStoredEnchant(Enchantment.MENDING, 1, false);
                book.setItemMeta(meta);
                top.setItem(1, book);
                if (p.openInventory(top) == null) throw new AssertionError();
                pick = top.getItem(0);
                meta = (EnchantmentStorageMeta) top.getItem(1).getItemMeta();
                getLogger().info("ENCHANT " + p.getName() + " " + pick.getEnchantmentLevel(Enchantment.MENDING)
                    + " " + pick.getEnchantmentLevel(Enchantment.UNBREAKING) + " " + pick.getEnchantmentLevel(Enchantment.EFFICIENCY)
                    + " " + meta.getStoredEnchantLevel(Enchantment.MENDING) + " " + meta.getStoredEnchantLevel(Enchantment.UNBREAKING));
                p.closeInventory();
            }
            default -> { return false; }
        }
        return true;
    }
}
