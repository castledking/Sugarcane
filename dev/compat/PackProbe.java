package lab;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class PackProbe extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        var attachment = event.getPlayer().addAttachment(this);
        attachment.setPermission("backpack.use", true);
        attachment.setPermission("backpack.size.1", true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(player)) {
            return false;
        }
        if (args[0].equals("seed")) {
            player.getInventory().setItem(0, new ItemStack(player.getName().equals("FieldTest") ? Material.EMERALD : Material.DIAMOND, 3));
            return true;
        }
        var inventory = player.getOpenInventory().getTopInventory();
        if (inventory.getSize() != 9 || inventory.getViewers().size() != 1 || inventory.getViewers().getFirst() != player)
            throw new IllegalStateException("Expected private pack " + inventory.getType() + " " + inventory.getSize());
        var material = player.getName().equals("FieldTest") ? Material.EMERALD : Material.DIAMOND;
        var expected = new ItemStack(material, 3);
        if (player.getInventory().contains(material) || !player.getOpenInventory().getCursor().isEmpty()) {
            throw new IllegalStateException("Expected deposit");
        }
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            var item = inventory.getItem(slot);
            if (slot == 4 ? !expected.equals(item) : item != null && !item.isEmpty()) {
                throw new IllegalStateException("Unexpected pack contents in slot " + slot);
            }
        }
        getLogger().info("PACK " + player.getName() + " " + args[0] + " " + material + " 3");
        player.closeInventory();
        return true;
    }
}
