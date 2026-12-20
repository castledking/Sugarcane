package lab;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.EndPortalFrame;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable flat world only. Setup and observation use the guest owner. No synthetic events. */
public final class PortalProbe extends JavaPlugin implements Listener {
    private static final int Y = -60, Z = 8;

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.portal") || getServer().getPort() != 25566 || getServer().getOnlineMode()) {
            throw new IllegalStateException("Requires an isolated test world");
        }
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static void check(Player p, int x) {
        if (!Bukkit.isOwnedByCurrentRegion(p) || !p.getName().equals("RidgeTest") || p.isOp()
                || p.getGameMode() != GameMode.SURVIVAL || !p.getWorld().getName().equals("world")
                || x != 4098 && x != 12290 || p.getLocation().getBlockX() != x-4
                || p.getLocation().getBlockY() != Y || p.getLocation().getBlockZ() != Z) {
            throw new IllegalStateException("Unexpected guest position, owner or mode");
        }
        for (int dx = -2; dx <= 2; dx++) {
            if (!Bukkit.isOwnedByCurrentRegion(p.getWorld(), (x+dx)>>4, Z>>4)) {
                throw new IllegalStateException("Unowned test columns");
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1 || !p.getName().equals("RidgeTest")) return false;
        String trial = args[0];
        int x = trial.equals("wilderness") ? 12290 : 4098;
        check(p,x);
        World world = p.getWorld();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                Block block = world.getBlockAt(x+dx,Y,Z+dz);
                block.setType(Material.AIR,false);
                if (Math.abs(dx)==2 && Math.abs(dz)<2 || Math.abs(dz)==2 && Math.abs(dx)<2) {
                    EndPortalFrame data = (EndPortalFrame) Material.END_PORTAL_FRAME.createBlockData();
                    data.setFacing(dx==-2 ? BlockFace.EAST : dx==2 ? BlockFace.WEST :
                                   dz==-2 ? BlockFace.SOUTH : BlockFace.NORTH);
                    data.setEye(!(dx==-2 && dz==0 || trial.equals("incomplete") && dx==2 && dz==0));
                    block.setBlockData(data,false);
                }
            }
        }
        world.getBlockAt(x+1,Y,Z).setType(Material.STONE,false);
        p.getInventory().clear();
        p.getInventory().setHeldItemSlot(0);
        p.getInventory().setItemInMainHand(new ItemStack(Material.ENDER_EYE,2));
        getLogger().info("PORTAL_READY "+trial);
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void clicked(PlayerInteractEvent event) {
        Block frame = event.getClickedBlock();
        if (event.getAction()!=Action.RIGHT_CLICK_BLOCK || event.getHand()!=EquipmentSlot.HAND
                || event.getMaterial()!=Material.ENDER_EYE || frame==null
                || frame.getType()!=Material.END_PORTAL_FRAME) return;
        Player p = event.getPlayer();
        int x = frame.getX()+2;
        check(p,x);
        boolean cancelled = event.isCancelled();
        p.getScheduler().runDelayed(this, task -> {
            check(p,x);
            World world = p.getWorld();
            int portals = 0, air = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Material type = world.getBlockAt(x+dx,Y,Z+dz).getType();
                    if (type==Material.END_PORTAL) portals++;
                    if (type.isAir()) air++;
                }
            }
            ItemStack held = p.getInventory().getItemInMainHand();
            int count = held.getType()==Material.ENDER_EYE ? held.getAmount() : -1;
            boolean eye = ((EndPortalFrame) frame.getBlockData()).hasEye();
            boolean saved = world.getBlockAt(x+1,Y,Z).getType()==Material.STONE && air==8;
            getLogger().info("PORTAL_RESULT "+cancelled+" "+eye+" "+count+" "+portals+" "+saved);
        }, () -> getLogger().warning("PORTAL_RETIRED"), 4);
    }
}
